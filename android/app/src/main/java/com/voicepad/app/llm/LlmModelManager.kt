package com.voicepad.app.llm

import android.content.Context
import com.voicepad.app.transcription.ModelDownloads
import com.voicepad.app.transcription.ModelFolder
import com.voicepad.models.DamagedModelException
import com.voicepad.models.Fetched
import com.voicepad.models.ModelFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Downloads and caches one GGUF model per [LlmChoice] into app storage. */
class LlmModelManager(context: Context) {
    private val modelsDir = File(context.filesDir, "llm").apply { mkdirs() }
    private val folder = ModelFolder.get(context)
    private val downloads = ModelDownloads.get(context)

    fun file(choice: LlmChoice) = File(modelsDir, choice.fileName)

    fun isInstalled(choice: LlmChoice) =
        file(choice).exists() && File(modelsDir, choice.fileName + ".complete").exists()

    /**
     * Puts the GGUF on disk; [progress] reports 0..1. Returns the download, for
     * [load], or null when there was nothing to download. A failed or cancelled
     * download goes on from where it was next time.
     */
    suspend fun install(choice: LlmChoice, progress: (Double) -> Unit): Fetched? = withContext(Dispatchers.IO) {
        val target = file(choice)
        downloads.alone(target) {
            if (isInstalled(choice)) return@alone null
            val complete = File(target.path + ".complete")
            // A copy kept in the user's model folder (e.g. from before a reinstall) beats downloading.
            if (!target.exists() && folder.restore("llm/${choice.fileName}", target)) {
                complete.writeText(choice.fileName)
                progress(1.0)
                return@alone null
            }
            val fetched = downloads.fetcher.fetch(choice.source, target, choice.displayName, progress)
            complete.writeText(choice.fileName)
            downloads.scope.launch { if (fetched.whole.await()) folder.saveLater("llm/${choice.fileName}", target) }
            fetched
        }
    }

    /**
     * Runs [load] on the installed file at once and checks the file behind it.
     * [fetched] is what [install] returned. [onDamaged] runs at most once, later,
     * when the file turns out damaged; it's deleted by then. Throws
     * [DamagedModelException] when that is already known.
     */
    suspend fun <T> load(choice: LlmChoice, fetched: Fetched?, onDamaged: () -> Unit, load: suspend () -> T): T {
        // The folder's copy may be where the damage came from.
        suspend fun forgetCopy() = withContext(Dispatchers.IO) { folder.removeFile("llm/${choice.fileName}") }
        return try {
            downloads.load(ModelFile(file(choice), choice.sha256), fetched, { forgetCopy(); onDamaged() }, load)
        } catch (e: DamagedModelException) {
            forgetCopy()
            throw e
        }
    }
}
