package com.voicepad.app.transcription

import android.annotation.SuppressLint
import android.content.Context
import com.voicepad.app.AppLog
import com.voicepad.app.R
import com.voicepad.models.BlindLoad
import com.voicepad.models.DamagedModelException
import com.voicepad.models.Fetched
import com.voicepad.models.FileCheck
import com.voicepad.models.ModelFetcher
import com.voicepad.models.ModelFile
import com.voicepad.models.ModelSource
import com.voicepad.models.NotificationKeepAlive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's one downloader for models and voices. Archives wait in [stagingDir]
 * while they arrive; what a broken connection or a closed app leaves there is
 * continued next time.
 */
class ModelDownloads internal constructor(
    private val stagingDir: File,
    /** Lives as long as the process: checks go on after the download returns. */
    val scope: CoroutineScope,
    val fetcher: ModelFetcher,
) {
    val blind = BlindLoad(scope)
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** One install at a time into [target]; look again inside whether it's still needed. */
    suspend fun <T> alone(target: File, block: suspend () -> T): T =
        locks.getOrPut(target.path) { Mutex() }.withLock { block() }

    /** Where [source] waits until it's unpacked or moved. */
    fun staged(source: ModelSource) = File(stagingDir, source.url.substringAfterLast('/'))

    /** Whether some or all of [source] has arrived but isn't installed yet. */
    fun hasStarted(source: ModelSource) = staged(source).let { it.exists() || part(it).exists() }

    /** Deletes what has arrived of [source]. */
    fun discard(source: ModelSource) {
        val file = staged(source)
        FileCheck.discard(file)
        part(file).delete()
        File(part(file).path + ".from").delete()
    }

    /**
     * Unpacks the .tar.bz2 at [source] into [target] while it downloads. [keep]
     * gives the path in [target] for an entry's name, or null to skip it. Returns
     * once the archive was found whole; a failure leaves no [target] behind.
     */
    suspend fun unpack(source: ModelSource, target: File, title: String, progress: (Double) -> Unit, keep: (String) -> String?) {
        try {
            fetcher.fetchAndUnpack(source, staged(source), title, progress) { input ->
                // Runs again when the download has to start over.
                target.deleteRecursively()
                target.mkdirs()
                try {
                    TarArchiveInputStream(BZip2CompressorInputStream(input.buffered(1 shl 16))).use { tar ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val entry = tar.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val out = File(target, keep(entry.name) ?: continue)
                            out.parentFile?.mkdirs()
                            out.outputStream().use { tar.copyTo(it, 1 shl 16) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    throw UnpackException(e)
                }
            }
        } catch (e: Throwable) {
            target.deleteRecursively()
            // Continuing a download that can't be unpacked would fail the same way every time.
            if (e is UnpackException) discard(source)
            if (e is DamagedModelException) throw IOException("The download arrived damaged. Try again.", e)
            throw e
        }
    }

    /**
     * [BlindLoad.load] for one file that may have just been [fetched]. The download
     * deletes a damaged file itself, and BlindLoad says nothing about a file that's
     * gone, so this listens to both. [onDamaged] runs at most once.
     */
    suspend fun <T> load(model: ModelFile, fetched: Fetched?, onDamaged: suspend () -> Unit, load: suspend () -> T): T {
        val told = AtomicBoolean()
        val tell: suspend () -> Unit = { if (told.compareAndSet(false, true)) onDamaged() }
        val loaded = try {
            blind.load(listOf(model), { tell() }, load)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is DamagedModelException || fetched == null || fetched.whole.await()) throw e
            throw DamagedModelException(listOf(model.file)).apply { addSuppressed(e) }
        }
        if (fetched != null) scope.launch { if (!fetched.whole.await()) tell() }
        return loaded
    }

    /** A connection that failed isn't one of these: the fetcher reports that as it was. */
    private class UnpackException(cause: Throwable) : IOException("Couldn't unpack the download: ${cause.message ?: cause}", cause)

    companion object {
        // Holds the application context, which lives as long as the process does.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: ModelDownloads? = null
        fun get(context: Context): ModelDownloads =
            instance ?: synchronized(this) { instance ?: create(context.applicationContext).also { instance = it } }

        /** The recording and phone-control notifications are 1 and 2. */
        private const val NOTIFICATION_ID = 3

        private fun create(context: Context): ModelDownloads {
            // A file that can't be read during a check must not close the app.
            val log = CoroutineExceptionHandler { _, e -> AppLog.e("models", "background check failed: $e") }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + log)
            val keepAlive = NotificationKeepAlive(context, R.drawable.ic_download, "Model downloads", "Downloading", NOTIFICATION_ID)
            return ModelDownloads(File(context.filesDir, "downloads"), scope, ModelFetcher(scope, keepAlive))
        }

        private fun part(file: File) = File(file.path + ".part")
    }
}
