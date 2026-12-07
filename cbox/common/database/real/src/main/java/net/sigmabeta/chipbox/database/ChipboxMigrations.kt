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
val MIGRATION_11_12 = object : Migration(SCHEMA_V11, SCHEMA_V12) {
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
val MIGRATION_12_13 = object : Migration(SCHEMA_V12, SCHEMA_V13) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_game_artist_join_artistId` ON `game_artist_join` (`artistId`)"
        )
        connection.execSQL(
            "CREATE INDEX IF NOT EXISTS `index_track_artist_join_artistId` ON `track_artist_join` (`artistId`)"
        )
    }
}

private const val SCHEMA_V11 = 11
private const val SCHEMA_V12 = 12
private const val SCHEMA_V13 = 13
