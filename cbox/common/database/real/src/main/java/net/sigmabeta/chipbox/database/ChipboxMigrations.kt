package net.sigmabeta.chipbox.database

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * v11 -> v12: add per-track scanner/reader versions. The scanner re-reads a folder when any stored
 * track was produced by older logic, so this must preserve existing rows (defaulting them to 0, a
 * value no current version uses) instead of letting `fallbackToDestructiveMigration` wipe the
 * library. Room compares column defaults during post-migration validation, so these `DEFAULT 0`
 * clauses must match `TrackEntity`'s `@ColumnInfo(defaultValue = "0")`.
 *
 * `migrate(SQLiteConnection)` is used on every target: the JVM/CLI/server builders configure the
 * bundled SQLite driver, and Android's framework path wraps its `SupportSQLiteDatabase` in a
 * `SupportSQLiteConnection` before dispatching to this overload.
 */
private val MIGRATION_11_12 = object : Migration(SCHEMA_V11, SCHEMA_V12) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "ALTER TABLE track ADD COLUMN scanner_version INTEGER NOT NULL DEFAULT 0"
        )
        connection.execSQL(
            "ALTER TABLE track ADD COLUMN reader_version INTEGER NOT NULL DEFAULT 0"
        )
    }
}

/**
 * v12 -> v13: index the artistId side of the two artist join tables (their composite primary keys
 * only cover the other column). Adding an index changes no rows, so the library survives the
 * upgrade instead of falling through to `fallbackToDestructiveMigration`. Room validates indices
 * by name after migrating, so these must stay the names it derives for `Index("artistId")`:
 * `index_<table>_<column>`.
 */
private val MIGRATION_12_13 = object : Migration(SCHEMA_V12, SCHEMA_V13) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_game_artist_join_artistId` ON `game_artist_join` (`artistId`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_track_artist_join_artistId` ON `track_artist_join` (`artistId`)"
        )
    }
}

/**
 * v13 -> v14: record where each track's length came from, which loop detector version searched it,
 * and a stamp of its own files. Existing rows keep their lengths and get "not recorded" values. As in
 * [MIGRATION_11_12], the `DEFAULT` clauses must match `TrackEntity`'s `@ColumnInfo` defaults.
 */
private val MIGRATION_13_14 = object : Migration(SCHEMA_V13, SCHEMA_V14) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "ALTER TABLE track ADD COLUMN length_source TEXT NOT NULL DEFAULT 'UNKNOWN'"
        )
        connection.execSQL(
            "ALTER TABLE track ADD COLUMN loop_detector_version INTEGER NOT NULL DEFAULT 0"
        )
        connection.execSQL(
            "ALTER TABLE track ADD COLUMN file_stamp TEXT NOT NULL DEFAULT ''"
        )
    }
}

/**
 * Every migration, for `addMigrations`. Each app's database builder uses this list, and also falls
 * back to a destructive rebuild, so a migration left out of it silently wipes the library.
 */
val CHIPBOX_MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)

private const val SCHEMA_V11 = 11
private const val SCHEMA_V12 = 12
private const val SCHEMA_V13 = 13
private const val SCHEMA_V14 = 14
