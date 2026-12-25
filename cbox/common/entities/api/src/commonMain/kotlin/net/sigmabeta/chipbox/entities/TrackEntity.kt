package net.sigmabeta.chipbox.entities

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "track",
    foreignKeys = [
        ForeignKey(
            entity = GameEntity::class,
            parentColumns = arrayOf("id"),
            childColumns = arrayOf("game_id"),
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        // A track's identity is (path, trackNumber): multi-track files (NSF/GBS/...) emit several
        // tracks sharing one path, distinguished by trackNumber. Unique so rescans reconcile by
        // this key and never duplicate.
        Index(value = ["path", "trackNumber"], unique = true),
        // FK target; also speeds the per-game reconciliation lookups.
        Index(value = ["game_id"]),
    ]
)
data class TrackEntity(
    val title: String,
    val path: String,
    val source: String,
    val trackLengthMs: Long,
    val trackNumber: Int,
    val fadeLengthMs: Long,
    @ColumnInfo(name = "game_id") val gameId: Long,
    val chainFiles: String = "",
    val extension: String = "",
    // Stored as Platform.name; the model enum lives in a module this one doesn't depend on.
    val platform: String = "OTHER",
    // Optional descriptive metadata, null when the source file carried none.
    val comment: String? = null,
    val dumper: String? = null,
    @ColumnInfo(name = "dump_date") val dumpDate: String? = null,
    @ColumnInfo(name = "title_jp") val titleJp: String? = null,
    @ColumnInfo(name = "artist_jp") val artistJp: String? = null,
    // Versions of the scanner + reader logic that produced this row, stamped by the scanner. The
    // scanner re-reads a folder when any stored track's versions don't match the current code, even
    // if the source files are unchanged. `defaultValue = "0"` matches the v11->v12 migration's
    // ALTER TABLE default so Room's schema validation passes; 0 never matches current, so
    // pre-migration rows are re-read.
    @ColumnInfo(name = "scanner_version", defaultValue = "0") val scannerVersion: Int = 0,
    @ColumnInfo(name = "reader_version", defaultValue = "0") val readerVersion: Int = 0,
    // Where trackLengthMs came from, stored as TrackLengthSource.name (like [platform]), and the loop
    // detector version that last searched the track (0 = never). The defaults match the v13->v14
    // migration.
    @ColumnInfo(name = "length_source", defaultValue = "UNKNOWN") val lengthSource: String = "UNKNOWN",
    @ColumnInfo(name = "loop_detector_version", defaultValue = "0") val loopDetectorVersion: Int = 0,
    // Size and modified time of the track's own file and its chain files. A rescan keeps a loop
    // search's result only while this is unchanged; empty means "not recorded".
    @ColumnInfo(name = "file_stamp", defaultValue = "") val fileStamp: String = "",
    // Wall-clock millis (epoch). date_added is set once when the row is first inserted and never
    // changed; date_last_updated is bumped whenever a rescan rewrites the row's content.
    @ColumnInfo(name = "date_added") val dateAdded: Long = 0,
    @ColumnInfo(name = "date_last_updated") val dateLastUpdated: Long = 0,
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
)
