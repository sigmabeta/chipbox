package net.sigmabeta.chipbox.scanner.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import net.sigmabeta.chipbox.contentsource.LibraryFileInfo
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.FADE_LENGTH_MS
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.perf.trace
import net.sigmabeta.chipbox.perf.traceAsync
import net.sigmabeta.chipbox.readers.EXTENSION_M3U
import net.sigmabeta.chipbox.readers.LENGTH_UNKNOWN_MS
import net.sigmabeta.chipbox.readers.PsfTagInfo
import net.sigmabeta.chipbox.readers.Readers
import net.sigmabeta.chipbox.readers.deriveMetaFromFilename
import net.sigmabeta.chipbox.readers.isKnownStreamedExtension
import net.sigmabeta.chipbox.readers.isPsfFamily
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.FolderSnapshot
import net.sigmabeta.chipbox.repository.GameWriteResult
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.scanner.DuplicateRsnContentException
import net.sigmabeta.chipbox.scanner.RsnExtractor
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.chipbox.telemetry.recordRescanFinished
import net.sigmabeta.chipbox.utils.RSN_EXTENSION
import net.sigmabeta.chipbox.utils.RSN_MEMBER_EXTENSION
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.Telemetry
import okio.ByteString.Companion.toByteString
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/**
 * The production scanner — drives [readers] over every file [librarySource] exposes,
 * applies PSF `_lib` chain resolution and m3u overlays, and persists one `RawGame` per
 * source folder to [repository]. Talks to the library through the platform-neutral
 * [LibrarySource] / [LibraryFileInfo] interfaces, so this same code drives any backing
 * store — in production an okio-backed filesystem walker shared across every target.
 */
@OptIn(ExperimentalAtomicApi::class)
class RealScanner(
    private val repository: Repository,
    private val librarySource: LibrarySource,
    private val readers: Readers,
    private val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher,
    // Server-only: rewrites RSN archive tracks to standalone extracted .spc files. Null on
    // desktop/Android/CLI, where playback stages the member out of the archive itself.
    private val rsnExtractor: RsnExtractor? = null,
    // Null only where the caller has no Telemetry to report to at all — the CLI, the server and
    // host-bench. That is not the same as a build with no endpoint: those get an inert telemetry
    // that reports nothing. Either way the scan runs exactly the same.
    private val telemetry: Telemetry? = null,
) : Scanner(dispatcher) {

    /**
     * Version 2: the native vgmstream probe was deleted and every streamed format the Kotlin readers
     * cover now stamps a real `reader_version` instead of the no-reader sentinel (0). Bumping the
     * scanner version forces one re-read of every existing library, including folders whose streamed
     * files still have no reader — otherwise those folders would keep `0 == 0`, be skipped, and never
     * report the newly surfaced skipped-file count.
     *
     * Version 3: every track records where its length came from ([RawTrack.lengthSource]) and a stamp
     * of its own files ([RawTrack.fileStamp]). The re-read fills both in for existing libraries.
     *
     * Version 4: a blank or zero m3u length and a blank m3u fade no longer overwrite the length or
     * fade the file itself supplied; the re-read restores those tracks.
     */
    override val version: Int = SCANNER_VERSION

    // Scan work spans coroutine suspension points, so a trace section's begin and end can land on
    // different IO threads — that rules out the thread-bound synchronous `trace` for those spans.
    // We use `traceAsync` instead, which needs a cookie that's unique across any same-named
    // sections open at once; this monotonic counter supplies one. The purely in-memory parse calls
    // (no suspension) stay on `trace`.
    private val traceCookies = AtomicInt(0)

    private fun nextCookie() = traceCookies.fetchAndAdd(1)

    // Thread-safe add to the shared seen-folders set (folders scan in parallel). CAS loop over an
    // immutable Set — the multiplatform stand-in for ConcurrentHashMap.newKeySet().
    private fun AtomicReference<Set<String>>.addKey(key: String) {
        while (true) {
            val current = load()
            if (key in current) return
            if (compareAndSet(current, current + key)) return
        }
    }

    // How many folders to scan concurrently. Concurrency is a big win — the work is dominated by
    // SAF binder-IPC latency — but it's bounded above by the externalstorage provider's binder pool
    // (IO) and by core count (parsing). A little headroom over the core count covers the latency-
    // bound reads; the clamp keeps weak devices from thrashing and many-core devices from
    // oversubscribing the SAF provider, which is the real ceiling regardless of cores. Tracing on a
    // 6-core device put the sweet spot at 8 (= 6 + 2); 16 oversubscribed both and ran ~11% slower.
    private val scanParallelism = (availableProcessors() + CORE_HEADROOM)
        .coerceIn(MIN_PARALLELISM, MAX_PARALLELISM)

    @OptIn(ExperimentalTime::class)
    override suspend fun CoroutineScope.scan() = traceAsync(TRACE_SCAN, nextCookie()) {
        hatchet.i("Starting library scan.")
        val scanStart = TimeSource.Monotonic.markNow()
        emitState(ScannerState.Scanning())

        val locations = librarySource.locations.value
        if (locations.isEmpty()) {
            hatchet.w("No library locations configured — aborting scan.")
            emitState(ScannerState.Complete(0, 0, 0, 0))
            emitEvent(ScannerEvent.Unknown)
            return@traceAsync
        }

        hatchet.d(
            "Scanning ${locations.size} library location(s): " +
                locations.joinToString { it.identifier }
        )

        // Refuse an overlapping configuration before the walk, any write, or the prune: nested or
        // duplicate roots emit their shared folders twice in one scan, and the concurrent readers
        // race on the unique `game.folder_key` index (one insert loses and the whole scan aborts).
        // The stored library is left exactly as it was — this is admin-fixable configuration.
        librarySource.findOverlappingLocations()?.let { overlap ->
            hatchet.e(
                "Refusing library scan: library locations overlap — ${overlap.first} and " +
                    "${overlap.second}. Each folder may be added only once, and no location may " +
                    "contain another. Remove one of the overlapping folders and rescan."
            )
            // The health body is public: state names the configuration problem, never a host path.
            // The kind tells consumers this is not a failing file (health clears failedFile).
            emitState(ScannerState.Failed(OVERLAP_FAILURE, ScanFailureKind.CONFIGURATION))
            emitEvent(ScannerEvent.Unknown)
            return@traceAsync
        }

        // Every abort above (an empty location list, an overlapping configuration) stops before
        // anything is walked, so neither the started nor the finished Event is reported for it: a
        // rescan Event pair describes a scan that actually ran. From here on the walk is real. A
        // scan that throws mid-walk leaves `started` unpaired: the Scanner logs the exception at
        // ERROR, which makes an `error` Event; a cancelled walk sends no Event.
        telemetry?.recordAction(ChipboxAction.RESCAN_STARTED)

        // Pre-scan snapshot of stored folder signatures, so a folder whose files are unchanged
        // (same paths, sizes, mtimes) is skipped without any reads or parsing.
        val snapshot = repository.folderSnapshots()
        // Folder ids that produced a game this scan — the "kept" set for the prune sweep below.
        val seenFolderKeys = AtomicReference<Set<String>>(emptySet())
        // Running totals, so we emit live Scanning progress as each folder completes.
        val gamesFound = AtomicInt(0)
        val tracksFound = AtomicInt(0)
        val tracksFailed = AtomicInt(0)
        val filesSkipped = AtomicInt(0)
        val foldersFound = AtomicInt(0)
        // Folders are independent (each scanGroup has its own metadata + tag caches), and most of a
        // scan is spent blocked on file-read IO. Discovery (the directory walk, one stat per file)
        // runs *concurrently* with reading: as each folder is discovered it's dispatched to a reader,
        // so the walk's latency overlaps the reads instead of gating them behind a separate up-front
        // discovery pass. The semaphore bounds how many folders read at once — without it the walk,
        // which is far faster than reading, would launch every folder's reader before the first
        // finished and swamp the disk / hold too many file buffers at once.
        val semaphore = Semaphore(scanParallelism)
        val total = coroutineScope {
            val readers = mutableListOf<Deferred<Progress>>()
            traceAsync(TRACE_SCAN_FILES, nextCookie()) {
                librarySource.scanFolders().collect { folder ->
                    val _ = foldersFound.fetchAndAdd(1)
                    readers += async {
                        semaphore.withPermit {
                            scanFolder(folder.folderId, folder.files, snapshot, seenFolderKeys)
                        }.also { progress ->
                            emitState(
                                ScannerState.Scanning(
                                    scanStart.elapsedNow().inWholeSeconds.toInt(),
                                    gamesFound.addAndFetch(progress.gamesFound),
                                    tracksFound.addAndFetch(progress.tracksFound),
                                    tracksFailed.addAndFetch(progress.tracksFailed),
                                    filesSkipped.addAndFetch(progress.filesSkipped),
                                )
                            )
                        }
                    }
                }
            }
            readers.awaitAll().fold(Progress.EMPTY, Progress::plus)
        }
        hatchet.d("Scanned ${foldersFound.load()} folder(s).")
        // Reconcile deletions: drop games whose folder yielded nothing this scan (cascading
        // their tracks/joins) and any artists left without tracks. Each removed game becomes an event.
        val removed = traceAsync(TRACE_PRUNE, nextCookie()) { repository.pruneGames(seenFolderKeys.load()) }
        removed.forEach { emitEvent(ScannerEvent.GameRemoved(it)) }

        // Extraction output is pruned only after the folder sweep has completed and nothing failed.
        // `pruneGames` runs first so removed folders' extracted members are already unreferenced; a
        // failed/partial scan (tracksFailed > 0) or a thrown scan never reaches this point, so it can
        // never delete output a retry might still use.
        if (total.tracksFailed == 0) {
            traceAsync(TRACE_PRUNE_RSN, nextCookie()) { pruneOrphanedRsnOutput() }
        } else {
            hatchet.w("Scan had ${total.tracksFailed} failure(s) — keeping all RSN extraction output.")
        }

        val duration = scanStart.elapsedNow()
        hatchet.i(
            "Scan complete in ${duration.inWholeSeconds}s — " +
                "${total.gamesFound} game(s), ${total.tracksFound} track(s), " +
                "${total.tracksFailed} failure(s), ${total.filesSkipped} skipped file(s)."
        )
        if (total.filesSkipped > 0) {
            hatchet.w(
                "${total.filesSkipped} file(s) skipped: streamed-audio formats this build cannot " +
                    "read (no Kotlin reader, or no supported stream). See the per-file warnings above.",
            )
        }
        // Record before announcing completion so a Complete observer sees the finished scan.
        telemetry?.recordRescanFinished(
            games = total.gamesFound,
            tracks = total.tracksFound,
            failures = total.tracksFailed,
            skipped = total.filesSkipped,
        )
        emitState(
            ScannerState.Complete(
                duration.inWholeSeconds.toInt(),
                total.gamesFound,
                total.tracksFound,
                total.tracksFailed,
                total.filesSkipped,
            )
        )
        emitEvent(ScannerEvent.Unknown)
    }

    // Scans one folder — unless its file signature matches the stored one, in which case it's
    // skipped entirely (no reads, parsing, or DB writes) and just recorded as kept. Either way a
    // folder that has/keeps a game is added to [seenFolderKeys] for the prune sweep.
    private suspend fun scanFolder(
        folderId: String,
        group: List<LibraryFileInfo>,
        snapshot: Map<String, FolderSnapshot>,
        seenFolderKeys: AtomicReference<Set<String>>,
    ): Progress {
        // Per-folder progress heartbeat for the scan-status UIs. Fires once as we begin each folder
        // — including the unchanged ones we skip below — so the displays show the coarse "now in
        // folder X" context above the faster per-file heartbeat. Never a "Changes" entry.
        emitEvent(ScannerEvent.FolderScanned(folderDisplayName(folderId)))
        val sorted = group.sortedBy { it.name }
        val signature = folderSignature(sorted)
        val known = snapshot[folderId]
        // Skip only when the files are unchanged *and* the stored tracks came from the current
        // scanner/reader logic — a reader fix (e.g. VGM length) must re-read unchanged folders.
        if (known != null &&
            known.signature == signature &&
            known.isUpToDate(version) { readers.readerVersionFor(it) }
        ) {
            hatchet.d("Folder $folderId unchanged — skipping ${group.size} file(s).")
            seenFolderKeys.addKey(folderId)
            return Progress(1, known.trackCount, 0)
        }
        hatchet.d("Scanning folder $folderId (${group.size} file(s)).")
        return traceAsync(TRACE_SCAN_GROUP, nextCookie()) {
            scanGroup(folderId, sorted, signature)
        }.also { if (it.gamesFound > 0) seenFolderKeys.addKey(folderId) }
    }

    // [signature] is the folder's precomputed hash (see [folderSignature]); the caller already
    // decided this folder changed, and it gets persisted on the game for the next scan's skip check.
    private suspend fun scanGroup(
        folderKey: String,
        files: List<LibraryFileInfo>,
        signature: String,
    ): Progress {
        var imagePath: String? = null
        val tracksByFilename = LinkedHashMap<String, MutableList<RawTrack>>()
        // Archive bytes already read by the RSN reader, handed to the server extractor so the file
        // is opened once and extraction uses the same bytes / `rsnSpcMembers` member order.
        val rsnArchiveBytes = LinkedHashMap<String, ByteArray>()
        val m3uFiles = mutableListOf<LibraryFileInfo>()
        var failed = 0
        var skipped = 0

        val byFilename: Map<String, LibraryFileInfo> = files.associateBy { it.name.lowercase() }
        // plain HashMap: scanGroup is sequential suspend, no concurrent access
        val tagInfoCache = HashMap<String, PsfTagInfo?>()

        for (file in files) {
            // Per-file progress heartbeat for the Rescan Status UI. Fires far more often than the
            // game-level change events, so the screen shows motion even when no game changes.
            emitEvent(ScannerEvent.FileScanned(file.name))

            val ext = file.extension
            if (ext.isEmpty()) continue

            if (EXTENSIONS_IMAGES.contains(ext)) {
                if (imagePath == null) imagePath = file.identifier
                continue
            }

            if (ext == EXTENSION_M3U) {
                m3uFiles += file
                continue
            }

            if (isPsfFamily(ext)) {
//                hatchet.d("Reading ${file.name} (PSF family).")
                val track = readWithErrorHandling(file) {
                    val bytes = traceAsync(TRACE_OPEN_BYTES, nextCookie()) {
                        librarySource.openBytes(file.identifier)
                    }
                    if (bytes == null) {
                        hatchet.w("Failed to read ${file.name}: could not open ${file.identifier}.")
                        return@readWithErrorHandling null
                    }
                    val tagInfo = trace(TRACE_READ_PSF) { readers.psf.readTagInfo(bytes) }
                        ?: return@readWithErrorHandling null
                    tagInfoCache[file.name.lowercase()] = tagInfo
                    val chain = mutableListOf<ChainFile>()
                    val chainTags = traceAsync(TRACE_RESOLVE_CHAIN, nextCookie()) {
                        resolvePsfChain(
                            tagInfo,
                            byFilename,
                            tagInfoCache,
                            mutableSetOf(file.name.lowercase()),
                            0,
                            chain,
                        )
                    }
                    val mergedTags = chainTags + tagInfo.tags
                    readers.psf.buildRawTrack(mergedTags, file.identifier, tagInfo.platform)
                        .copy(source = librarySource.sourceId, chainFiles = chain, extension = ext)
                }
                when (track) {
                    null -> failed++

                    else -> {
//                        hatchet.d("${file.name} yielded 1 track.")
                        tracksByFilename[file.name] = mutableListOf(track)
                    }
                }
                continue
            }

            val reader = readers.forExtension(ext)
            if (reader == null) {
                // No reader for this extension. A *known streamed* format (the vendored vgmstream
                // build can open it) is a real coverage gap: count it and warn, so the user sees a
                // format disappear instead of finding silence. Anything else (.txt, .gif, …) is
                // just noise in the folder and stays a debug-level skip.
                if (isKnownStreamedExtension(ext)) {
                    hatchet.w(
                        "No Kotlin reader for streamed extension '$ext' — skipping ${file.name}.",
                    )
                    skipped++
                } else {
                    hatchet.v("No reader for extension '$ext' — skipping ${file.name}.")
                }
                continue
            }

//            hatchet.d("Reading ${file.name}.")
            val tracks = readWithErrorHandling(file) {
                val bytes = traceAsync(TRACE_OPEN_BYTES, nextCookie()) {
                    librarySource.openBytes(file.identifier)
                } ?: return@readWithErrorHandling null
                if (rsnExtractor != null && ext == RSN_EXTENSION) {
                    rsnArchiveBytes[file.name] = bytes
                }
                trace("$TRACE_READ_PREFIX$ext") { reader.readTracksFromFile(bytes, file.identifier) }
                    ?.map { it.copy(source = librarySource.sourceId, extension = ext) }
            }

            when {
                tracks == null -> {
                    hatchet.w("Failed to read ${file.name}.")
                    failed++
                }

                tracks.isEmpty() -> {
                    // A registered reader that returns emptyList() recognised the file but has no
                    // supported stream in it (e.g. an FSB5 bank using Vorbis). That is the same
                    // coverage gap as a known streamed extension with no Kotlin reader: count and
                    // warn. `null` stays a failure and never reaches this branch.
                    if (isKnownStreamedExtension(ext)) {
                        hatchet.w(
                            "Streamed reader found no supported stream in ${file.name} — skipping.",
                        )
                        skipped++
                    } else {
                        hatchet.d("${file.name} yielded no tracks.")
                    }
                }

                else -> {
//                    hatchet.d("${file.name} yielded ${tracks.size} track(s).")
                    tracksByFilename[file.name] = tracks.toMutableList()
                }
            }
        }

        for (m3uFile in m3uFiles) {
            hatchet.d("Applying m3u overlay from ${m3uFile.name}.")
            val bytes = traceAsync(TRACE_OPEN_BYTES, nextCookie()) {
                librarySource.openBytes(m3uFile.identifier)
            }
            if (bytes == null) {
                hatchet.w("Failed to open ${m3uFile.name}.")
                continue
            }
            for (entry in trace(TRACE_PARSE_M3U) { readers.m3u.parse(bytes) }) {
                val siblings = tracksByFilename[entry.filename] ?: run {
                    hatchet.v("m3u references '${entry.filename}' which was not scanned — skipping.")
                    continue
                }
                val index = siblings.indexOfFirst { it.trackNumber == entry.trackNumber }
                if (index < 0) {
                    hatchet.v(
                        "m3u references track ${entry.trackNumber} in " +
                            "'${entry.filename}' which doesn't exist — skipping."
                    )
                    continue
                }
                siblings[index] = siblings[index].copy(
                    title = entry.title,
                    artist = entry.artist ?: siblings[index].artist,
                    game = entry.game ?: siblings[index].game,
                    length = if (entry.lengthMs != LENGTH_UNKNOWN_MS) entry.lengthMs else siblings[index].length,
                    fadeLengthMs = if (entry.fadeLengthMs != LENGTH_UNKNOWN_MS) {
                        entry.fadeLengthMs
                    } else {
                        siblings[index].fadeLengthMs
                    },
                    copyright = entry.copyright ?: siblings[index].copyright,
                )
            }
        }

        // Files with no embedded title (e.g. NCSF/PSF rips) but exactly one track: pull the title
        // and any leading track number from the filename. Multi-track files (NSF subtunes) can't be
        // named this way, so they keep the "Track N" fallback below.
        for ((filename, tracks) in tracksByFilename) {
            if (tracks.size == 1 && tracks[0].title == TAG_UNKNOWN) {
                val meta = deriveMetaFromFilename(filename)
                tracks[0] = tracks[0].copy(
                    title = meta.title,
                    trackNumber = if (tracks[0].trackNumber < 0) {
                        meta.trackNumber ?: tracks[0].trackNumber
                    } else {
                        tracks[0].trackNumber
                    },
                )
            }
        }

        // RSN extraction must run here: the m3u overlay above matches on the original archive
        // basename + member index, and the filename fallback derives titles from archive names.
        // Rewriting tracks to extracted paths before either would break those matches.
        failed += extractRsnMembers(tracksByFilename, rsnArchiveBytes, folderKey)

        val filesByName = files.associateBy { it.name }
        val filesByIdentifier = files.associateBy { it.identifier }
        val rawTracks = tracksByFilename.flatMap { (filename, tracks) ->
            tracks.map {
                // Stamp the versions that produced this track so the next scan can skip the folder
                // when both match, or re-read it when either the scanner or the format's reader has
                // changed. The file stamp goes by scanned filename, not by the track's path, so an
                // extracted RSN member gets its archive's.
                it.copy(
                    scannerVersion = version,
                    readerVersion = readers.readerVersionFor(it.extension),
                    fileStamp = fileStamp(
                        listOfNotNull(filesByName[filename]) +
                            it.chainFiles.mapNotNull { chainFile -> filesByIdentifier[chainFile.uri] }
                    ),
                )
            }
        }

        if (rawTracks.isEmpty()) {
            return if (failed > 0 || skipped > 0) {
                Progress(0, 0, failed, skipped)
            } else {
                Progress.EMPTY
            }
        }

        val folderName = folderDisplayName(folderKey)

        var unknown = 0
        val checked = rawTracks.map {
            val titled = if (it.title == TAG_UNKNOWN) {
                unknown++
                it.copy(title = "Track $unknown")
            } else {
                it
            }
            // No game tag (and none from an m3u overlay) — fall back to the folder name, which for
            // single-album rips is the game/album the files belong to.
            val gamed = if (titled.game == TAG_UNKNOWN) titled.copy(game = folderName) else titled
            // Reader (or m3u overlay) couldn't determine a length — fall back to a sensible
            // default so the track is still seekable and the now-playing UI can render a
            // progress bar. Accept any non-positive value to absorb reader bugs that emit 0.
            val lengthed = if (gamed.length <= 0L) {
                // No real length means no real fade window either, so also give the track the
                // default fade-out — otherwise it ends abruptly at DEFAULT_LENGTH_MS. Keep any
                // fade the reader/m3u already supplied.
                gamed.copy(
                    length = DEFAULT_LENGTH_MS,
                    fadeLengthMs = if (gamed.fadeLengthMs > 0L) gamed.fadeLengthMs else FADE_LENGTH_MS,
                    lengthSource = TrackLengthSource.DEFAULT,
                )
            } else {
                gamed.copy(lengthSource = TrackLengthSource.FILE)
            }
            // A zero fade usually means the length came from a floor(seconds) tag, which clips up
            // to a second of real audio off the end. Pad by two seconds to cover that; trailing-
            // silence trimming reclaims any padding that runs past the actual end, so it's inaudible
            // when the track really had stopped.
            if (lengthed.fadeLengthMs == 0L) {
                lengthed.copy(length = lengthed.length + ZERO_FADE_PADDING_MS)
            } else {
                lengthed
            }
        }

        val gameName = checked.first().game

        // Release-level metadata is read per-track by the format readers; collapse it to one value
        // per folder by taking the first track that carried each field.
        fun firstMeta(selector: (RawTrack) -> String?): String? =
            checked.firstNotNullOfOrNull { selector(it)?.takeIf { value -> value.isNotBlank() } }
        hatchet.i("Adding game \"$gameName\" with ${checked.size} track(s).")
        val outcome = traceAsync(TRACE_UPSERT_GAME, nextCookie()) {
            repository.upsertGame(
                RawGame(
                    gameName,
                    imagePath,
                    folderKey,
                    signature,
                    checked,
                    copyright = firstMeta { it.copyright },
                    releaseDate = firstMeta { it.releaseDate },
                    genre = firstMeta { it.genre },
                    titleJp = firstMeta { it.gameTitleJp },
                )
            )
        }
        when (outcome.result) {
            GameWriteResult.ADDED ->
                emitEvent(ScannerEvent.GameFoundEvent(outcome.gameId, gameName, rawTracks.size, imagePath))

            GameWriteResult.UPDATED ->
                emitEvent(ScannerEvent.GameUpdated(outcome.gameId, gameName, rawTracks.size, imagePath))

            // Re-scanned but byte-identical (e.g. a touched mtime): no user-visible change.
            GameWriteResult.UNCHANGED -> Unit
        }
        return Progress(1, rawTracks.size, failed, skipped)
    }

    // A content-free fingerprint of a folder: every file's identifier, size and mtime, sorted and
    // hashed. Two scans yield the same value iff the folder's files are unchanged, which lets the
    // scan skip re-reading it. Computed from discovery metadata alone — no file is opened.
    // A human-readable folder name from a folder identifier — the last path segment of a JVM
    // absolute path or of a SAF tree document id (e.g. "primary:Music/.../PWAA 3"). Used as the
    // game-name fallback for files with no game tag.
    private fun folderDisplayName(folderKey: String): String =
        folderKey.substringAfterLast('/').substringAfterLast(':').trim().ifEmpty { folderKey }

    private fun folderSignature(files: List<LibraryFileInfo>): String {
        val joined = files
            .sortedBy { it.identifier }
            .joinToString("\n") { "${it.identifier}|${it.sizeBytes}|${it.lastModifiedMs}" }
        return joined.encodeToByteArray().toByteString().sha256().hex()
    }

    // Size and mtime of just the files one track plays from, in chain order. Size and time only: a
    // file swapped for another with the same two looks unchanged. Empty ("not recorded") when any
    // file's modified time is unknown, since size alone can't show a file is unchanged.
    private fun fileStamp(files: List<LibraryFileInfo>): String =
        if (files.any { it.lastModifiedMs <= 0L }) {
            ""
        } else {
            files.joinToString(";") { "${it.sizeBytes}-${it.lastModifiedMs}" }
        }

    /**
     * Rewrites every RSN archive's tracks into standalone extracted `.spc` tracks. [trackNumber]
     * is the member index produced by `RsnReader` (same order as `rsnSpcMembers`), so it maps
     * directly onto the extractor's returned member list. Returns the number of archive-level
     * failures; a failed archive contributes no tracks, which keeps the scan from persisting
     * unplayable archive rows and forces the prune gate closed.
     *
     * A duplicate archive (same bytes as one already extracted this scan) is refused by the
     * extractor and reported as a clear per-file failure; [folderKey] identifies the archive in
     * that message.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun extractRsnMembers(
        tracksByFilename: MutableMap<String, MutableList<RawTrack>>,
        archiveBytesByFilename: Map<String, ByteArray>,
        folderKey: String,
    ): Int {
        val extractor = rsnExtractor ?: return 0
        var failures = 0
        for ((filename, tracks) in tracksByFilename) {
            val archiveBytes = archiveBytesByFilename[filename] ?: continue
            var refusedAsDuplicate = false
            val members = try {
                extractor.extract(archiveBytes, source = "$folderKey/$filename")
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (duplicate: DuplicateRsnContentException) {
                // Two library folders carry the same archive bytes. Content-addressed extraction
                // can only give those paths to one archive, so the second is refused instead of
                // colliding with the owner's track rows. This is admin-fixable library
                // maintenance: remove one copy and rescan.
                hatchet.e(
                    "Refusing RSN archive ${duplicate.source}: byte-identical to " +
                        "${duplicate.owner}. Remove one of the two archives and rescan."
                )
                refusedAsDuplicate = true
                null
            } catch (error: Exception) {
                // Disk full, permissions, a foreign extractor bug: this archive fails (closing the
                // prune gate) while the rest of the scan can still complete.
                hatchet.e("RSN extraction failed for $filename: ${error.stackTraceToString()}")
                null
            }
            if (members == null) {
                if (!refusedAsDuplicate) {
                    hatchet.w("RSN extraction failed for $filename — dropping its tracks.")
                }
                failures++
                tracks.clear()
                continue
            }
            var dropped = 0
            val rewritten = tracks.mapNotNull { track ->
                val member = members.getOrNull(track.trackNumber)
                if (member == null) {
                    hatchet.w("RSN member ${track.trackNumber} missing from $filename.")
                    dropped++
                    null
                } else {
                    track.copy(
                        path = member.path,
                        extension = RSN_MEMBER_EXTENSION,
                        trackNumber = 0,
                    )
                }
            }
            if (dropped > 0) failures++
            tracks.clear()
            tracks.addAll(rewritten)
        }
        return failures
    }

    /**
     * Delete extracted-member directories no surviving track references. Called only after a fully
     * successful scan, and after [Repository.pruneGames], so the kept set reflects the post-prune
     * library. Skipped/unchanged folders never run the extractor, so this must consult the library
     * rather than "what this scan extracted" — otherwise their output would be wrongly deleted.
     */
    private suspend fun pruneOrphanedRsnOutput() {
        val extractor = rsnExtractor ?: return
        val tracks = when (val data = repository.getAllTracks().first { it !is Data.Loading }) {
            is Data.Succeeded -> data.data

            is Data.Empty -> emptyList()

            is Data.Failed -> {
                // Unsure what survives → deleting could destroy usable output. Keep everything.
                hatchet.w("Skipping RSN extraction prune — could not list tracks: ${data.message}")
                return
            }

            Data.Loading -> return
        }
        extractor.prune(tracks.mapTo(mutableSetOf()) { it.path })
    }

    private suspend fun resolvePsfChain(
        tagInfo: PsfTagInfo,
        byFilename: Map<String, LibraryFileInfo>,
        tagInfoCache: HashMap<String, PsfTagInfo?>,
        visited: MutableSet<String>,
        depth: Int,
        chainOut: MutableList<ChainFile>,
    ): Map<String, String> {
        val merged = mutableMapOf<String, String>()
        for (libRef in tagInfo.libReferences) {
            val refLower = libRef.lowercase()
            if (refLower in visited) {
                hatchet.w("PSF _lib cycle at '$libRef' — skipping.")
                continue
            }
            if (depth >= MAX_LIB_DEPTH) {
                hatchet.w("PSF _lib chain depth limit exceeded at '$libRef' — skipping.")
                continue
            }
            val libFile = byFilename[refLower] ?: run {
                hatchet.v("PSF _lib '$libRef' not found in folder — skipping.")
                continue
            }
            val libTagInfo = if (tagInfoCache.containsKey(refLower)) {
                tagInfoCache[refLower]
            } else {
                val parsed = librarySource.openBytes(libFile.identifier)
                    ?.let { readers.psf.readTagInfo(it) }
                tagInfoCache[refLower] = parsed
                parsed
            }
            if (chainOut.none { it.filename.equals(libFile.name, ignoreCase = true) }) {
                chainOut += ChainFile(libFile.name, libFile.identifier)
            }
            if (libTagInfo != null) {
                visited.add(refLower)
                val libChain = resolvePsfChain(libTagInfo, byFilename, tagInfoCache, visited, depth + 1, chainOut)
                visited.remove(refLower)
                merged.putAll(libChain)
                merged.putAll(libTagInfo.tags)
            }
        }
        return merged
    }

    private suspend inline fun <T> readWithErrorHandling(
        file: LibraryFileInfo,
        op: () -> T?,
    ): T? = try {
        op()
    } catch (ex: Exception) {
        if (!isFailedAlready()) {
            hatchet.e("Error reading ${file.name}: ${ex.stackTraceToString()}")
            emitEvent(ScannerEvent.Unknown)
            emitState(ScannerState.Failed(file.name))
        }
        null
    }

    data class Progress(
        val gamesFound: Int,
        val tracksFound: Int,
        val tracksFailed: Int,
        // Files in a known streamed-audio format that produced no tracks: either no Kotlin reader
        // for the extension, or a registered reader that recognised the file but found no supported
        // stream (e.g. an external-codec FSB5 bank). Counted separately from failures: nothing was
        // broken, the format is just not readable by this build.
        val filesSkipped: Int = 0,
    ) {
        operator fun plus(other: Progress) = Progress(
            gamesFound + other.gamesFound,
            tracksFound + other.tracksFound,
            tracksFailed + other.tracksFailed,
            filesSkipped + other.filesSkipped,
        )

        companion object {
            val EMPTY = Progress(0, 0, 0, 0)
        }
    }

    companion object {
        val EXTENSIONS_IMAGES = setOf("jpg", "png")

        // What each version changed is on [version].
        private const val SCANNER_VERSION = 4
        private const val TAG_UNKNOWN = "Unknown"

        // The refusal has to survive into the public /api/health body, which exposes the failed
        // state as a basename — so this message deliberately names the problem and carries no path.
        private const val OVERLAP_FAILURE = "Overlapping library locations"
        private const val MAX_LIB_DEPTH = 8
        private const val ZERO_FADE_PADDING_MS = 2L * 1000

        // Bounds for [scanParallelism]; see the comment there. MAX is the traced ceiling (going
        // past it oversubscribes the SAF provider); MIN keeps low-core devices usefully concurrent
        // since the work is IO-latency-bound, not compute-bound.
        private const val CORE_HEADROOM = 2
        private const val MIN_PARALLELISM = 4
        private const val MAX_PARALLELISM = 8

        // Perfetto trace section labels. Spans crossing suspension (IO, DB, flow collection) use
        // `traceAsync`; the in-memory parse spans use the thread-bound `trace`. `TRACE_READ_PREFIX`
        // is completed with the file extension, e.g. "Scanner:readTracks:nsf".
        private const val TRACE_SCAN = "Scanner:scan"
        private const val TRACE_SCAN_FILES = "Scanner:scanFiles"
        private const val TRACE_SCAN_GROUP = "Scanner:scanGroup"
        private const val TRACE_OPEN_BYTES = "Scanner:openBytes"
        private const val TRACE_READ_PSF = "Scanner:readTags:psf"
        private const val TRACE_READ_PREFIX = "Scanner:readTracks:"
        private const val TRACE_RESOLVE_CHAIN = "Scanner:resolvePsfChain"
        private const val TRACE_PARSE_M3U = "Scanner:parseM3u"
        private const val TRACE_UPSERT_GAME = "Scanner:upsertGame"
        private const val TRACE_PRUNE = "Scanner:pruneGames"
        private const val TRACE_PRUNE_RSN = "Scanner:pruneRsnExtraction"
    }
}
