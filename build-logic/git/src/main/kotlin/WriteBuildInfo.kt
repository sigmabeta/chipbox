import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.io.File

/**
 * Writes [entries] as `key=value` lines to [fileName] in [outputDirectory], for an app to read at
 * runtime (e.g. as a generated asset). Build identity stays out of generated code this way, so a
 * new commit changes only this file: the Kotlin compile, R8 and lint never see it.
 *
 * The entries are usually [BuildIdentity] providers, which resolve when this task's inputs are
 * fingerprinted, so the task reruns exactly when a value changes and is otherwise up to date or
 * from the build cache.
 */
@CacheableTask
abstract class WriteBuildInfo : DefaultTask() {
    @get:Input
    abstract val fileName: Property<String>

    @get:Input
    abstract val entries: MapProperty<String, String>

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun write() {
        val directory = outputDirectory.get().asFile
        directory.deleteRecursively()
        directory.mkdirs()
        File(directory, fileName.get()).writeText(render(entries.get()))
    }

    companion object {
        /** Sorted, one `key=value` per line; line breaks in a value become spaces. Byte-stable. */
        fun render(entries: Map<String, String>): String =
            entries.toSortedMap().entries.joinToString("") { (key, value) ->
                require('=' !in key && '\n' !in key) { "Invalid build info key: $key" }
                "$key=${value.replace('\r', ' ').replace('\n', ' ')}\n"
            }
    }
}
