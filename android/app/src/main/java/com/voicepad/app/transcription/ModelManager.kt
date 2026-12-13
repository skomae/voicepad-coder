package com.voicepad.app.transcription

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Downloads and unpacks sherpa-onnx model archives into app storage. */
class ModelManager(private val context: Context) {
    private val modelsDir = File(context.filesDir, "models").apply { mkdirs() }
    private val downloads = ModelDownloads.get(context)

    fun directory(choice: EngineChoice) = File(modelsDir, choice.archive)

    fun isInstalled(choice: EngineChoice) = choice.components.all { File(directory(it), ".complete").exists() }

    /**
     * A download that was cut off (the process died, the network went) leaves the
     * folder behind without its `.complete` marker, or part of the archive. That is different from "never
     * asked for": it must be finished rather than ignored, or the engine never
     * becomes ready and every recording silently transcribes to nothing.
     */
    fun isUnfinished(choice: EngineChoice): Boolean = !isInstalled(choice) &&
        choice.components.any { directory(it).listFiles()?.isNotEmpty() == true || downloads.hasStarted(it.source) }

    /** Deletes [choice]'s model folders (e.g. after they failed to load) so they download fresh. */
    fun discard(choice: EngineChoice) = choice.components.forEach {
        directory(it).deleteRecursively()
        downloads.discard(it.source)
    }

    /** Downloads every archive [choice] needs; [progress] reports 0..1 across all of them. */
    suspend fun install(choice: EngineChoice, progress: (Double) -> Unit) {
        val parts = choice.components
        parts.forEachIndexed { i, part ->
            installOne(part) { p -> progress((i + p) / parts.size) }
        }
        progress(1.0)
    }

    /**
     * Streams the .tar.bz2 straight into the model folder, keeping only the
     * int8 weights and token files. [progress] reports 0..1. A download that
     * was cut off goes on from where it was.
     */
    private suspend fun installOne(choice: EngineChoice, progress: (Double) -> Unit) = withContext(Dispatchers.IO) {
        val target = directory(choice)
        downloads.alone(target) {
            if (isInstalled(choice)) return@alone
            val folder = ModelFolder.get(context)
            // A copy kept in the user's model folder (e.g. from before a reinstall) beats downloading.
            if (folder.restore("models/${choice.archive}", target)) {
                downloads.discard(choice.source)
                progress(1.0)
                return@alone
            }
            downloads.unpack(choice.source, target, choice.displayName, progress) { entry ->
                entry.substringAfterLast('/').takeIf(::wanted)
            }
            File(target, ".complete").writeText(choice.archive)
            folder.saveLater("models/${choice.archive}", target)
            progress(1.0)
        }
    }

    private fun wanted(name: String): Boolean =
        name.endsWith("tokens.txt") || name.endsWith(".int8.onnx")
}
