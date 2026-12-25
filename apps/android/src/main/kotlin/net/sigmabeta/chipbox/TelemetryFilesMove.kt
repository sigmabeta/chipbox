package net.sigmabeta.chipbox

import java.io.File

/**
 * Moves the crash reports and unsent Events of earlier versions from [filesDir], which Android backs up, to
 * [noBackupFilesDir], which it doesn't. Crash reports have whole error messages, which can name the user's music.
 *
 * Call it before the crash handler and Telemetry start. It never throws, and it can be interrupted and run again: each
 * file moves by itself, and one already at its new place is kept. A file that can't be moved is deleted, because losing
 * a report is better than backing it up. With nothing left to move it only looks for the two directories.
 */
internal fun moveTelemetryFilesOutOfBackup(filesDir: File, noBackupFilesDir: File) {
    listOf("crashes", "telemetry").forEach { name ->
        try {
            moveDirectory(File(filesDir, name), File(noBackupFilesDir, name))
        } catch (_: SecurityException) {
            // The next launch tries again.
        }
    }
}

private fun moveDirectory(from: File, to: File) {
    if (!from.exists()) return
    to.mkdirs()
    from.listFiles().orEmpty().forEach { file ->
        val moved = File(to, file.name)
        if (!moved.exists()) file.renameTo(moved)
    }
    // What is left could not be moved, or was moved by a launch that ended here.
    from.deleteRecursively()
}
