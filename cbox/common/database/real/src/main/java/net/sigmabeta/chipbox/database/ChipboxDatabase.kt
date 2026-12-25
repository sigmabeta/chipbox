package net.sigmabeta.chipbox.database

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import net.sigmabeta.chipbox.database.dao.ArtistDao
import net.sigmabeta.chipbox.database.dao.GameArtistDao
import net.sigmabeta.chipbox.database.dao.GameDao
import net.sigmabeta.chipbox.database.dao.SearchHistoryDao
import net.sigmabeta.chipbox.database.dao.TrackArtistDao
import net.sigmabeta.chipbox.database.dao.TrackDao
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity
import net.sigmabeta.chipbox.entities.SearchHistoryEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.entities.joins.GameArtistJoin
import net.sigmabeta.chipbox.entities.joins.TrackArtistJoin

/**
 * Room KMP database. The `@ConstructedBy(ChipboxDatabaseConstructor::class)`
 * lets Room generate a per-target `actual` for the `expect object` below, so
 * the same `@Database` definition serves both Android (framework SQLite) and
 * JVM (bundled SQLite driver) without per-target source duplication.
 */
@Database(
    entities = [
        ArtistEntity::class,
        GameEntity::class,
        TrackEntity::class,
        GameArtistJoin::class,
        TrackArtistJoin::class,
        SearchHistoryEntity::class
    ],
    // v8: games gain a unique folder_key; track (path, trackNumber) and artist name become unique.
    // v9: games gain folder_signature for skip-unchanged-folder rescans.
    // v10: tracks gain comment/dumper/dump_date/title_jp/artist_jp; games gain
    //      copyright/release_date/genre/title_jp — optional descriptive metadata from file tags.
    // v11: tracks and games gain date_added/date_last_updated (epoch millis) recorded by the scanner;
    //      games gain a date_added index for the "recently added" Home row's range query.
    // v12: tracks gain scanner_version/reader_version so a scan re-reads folders whose stored tracks
    //      were produced by older scanner/reader logic. Migrated with MIGRATION_11_12 (existing rows
    //      default to 0, i.e. stale) rather than a destructive rebuild, so a reader fix doesn't force
    //      users to clear + rescan their whole library.
    // v13: index the artistId side of the two join tables, which Room's foreign-key check asks for.
    //      Migrated with MIGRATION_12_13 (it only creates the two indices; no rows change) rather
    //      than a destructive rebuild.
    // v14: tracks gain length_source/loop_detector_version/file_stamp, so a detected length is told
    //      apart from a real one and survives a rescan. Migrated with MIGRATION_13_14 (existing rows
    //      get UNKNOWN / 0 / empty) rather than a destructive rebuild.
    // Other upgrades are handled by fallbackToDestructiveMigration (the library is a derived cache
    // and is rebuilt on the next scan), which also clears any duplicate rows left by older
    // insert-only rescans.
    version = 14,
    // No schema JSON is checked in (older upgrades are destructive, and the hand-written migrations
    // are covered by ChipboxMigrationTest), so Room need not ask for an export directory.
    exportSchema = false,
)
@ConstructedBy(ChipboxDatabaseConstructor::class)
@Suppress("TooManyFunctions")
abstract class ChipboxDatabase : RoomDatabase() {
    abstract fun artistDao(): ArtistDao
    abstract fun gameDao(): GameDao
    abstract fun trackDao(): TrackDao

    abstract fun gameArtistDao(): GameArtistDao
    abstract fun trackArtistDao(): TrackArtistDao

    abstract fun searchHistoryDao(): SearchHistoryDao
}

/**
 * Room generates the `actual` for each target at build time (KSP). Suppress
 * the unmatched-expect warning — the per-target actuals exist post-KSP.
 */
@Suppress("NO_ACTUAL_FOR_EXPECT", "KotlinNoActualForExpect")
expect object ChipboxDatabaseConstructor : RoomDatabaseConstructor<ChipboxDatabase> {
    override fun initialize(): ChipboxDatabase
}
