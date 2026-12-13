package com.voicepad.app.transcription

import com.voicepad.models.DamagedModelException
import com.voicepad.models.Fetched
import com.voicepad.models.ModelFetcher
import com.voicepad.models.ModelFile
import com.voicepad.models.ModelSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** Nothing here uses the network: the archives are already in the staging folder, or all but renamed. */
class ModelDownloadsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var downloads: ModelDownloads
    private lateinit var target: File

    @Before fun setUp() {
        downloads = ModelDownloads(File(tmp.root, "downloads"), scope, ModelFetcher(scope, attempts = 1))
        target = File(tmp.root, "model")
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun archive(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        TarArchiveOutputStream(BZip2CompressorOutputStream(out)).use { tar ->
            for ((name, text) in files) {
                tar.putArchiveEntry(TarArchiveEntry(name).apply { size = text.length.toLong() })
                tar.write(text.toByteArray())
                tar.closeArchiveEntry()
            }
        }
    }.toByteArray()

    private fun source(bytes: ByteArray, sha256: String? = sha(bytes)) =
        ModelSource("http://localhost:1/model.tar.bz2", bytes.size.toLong(), sha256)

    private fun stage(source: ModelSource, bytes: ByteArray, suffix: String = "") =
        File(downloads.staged(source).path + suffix).apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    private suspend fun unpack(source: ModelSource) =
        downloads.unpack(source, target, "Model", {}) { it.substringAfterLast('/').takeIf { n -> n.endsWith(".onnx") } }

    @Test fun `unpacks only the wanted files, into an emptied folder`() = runBlocking {
        val bytes = archive("top/a.onnx" to "weights", "top/readme.md" to "no")
        val source = source(bytes)
        stage(source, bytes)
        target.mkdirs()
        File(target, "old.onnx").writeText("left over")
        unpack(source)
        assertEquals(listOf("a.onnx"), target.list()!!.toList())
        assertEquals("weights", File(target, "a.onnx").readText())
        assertFalse(downloads.hasStarted(source))
    }

    @Test fun `goes on with what an earlier run left`() = runBlocking {
        val bytes = archive("top/a.onnx" to "weights")
        val source = source(bytes)
        stage(source, bytes, ".part")
        stage(source, "${source.sha256}\n".toByteArray(), ".part.from")
        assertTrue(downloads.hasStarted(source))
        unpack(source)
        assertEquals("weights", File(target, "a.onnx").readText())
        assertFalse(downloads.hasStarted(source))
    }

    @Test fun `a failed connection keeps what has arrived`() = runBlocking {
        val bytes = archive("top/a.onnx" to "weights")
        val source = source(bytes)
        stage(source, bytes.copyOf(20), ".part")
        stage(source, "${source.sha256}\n".toByteArray(), ".part.from")
        assertTrue(runCatching { unpack(source) }.exceptionOrNull() is IOException)
        assertEquals(20L, File(downloads.staged(source).path + ".part").length())
        assertFalse(target.exists())
    }

    @Test fun `an archive that can't be unpacked is deleted`() = runBlocking {
        val bytes = ByteArray(500) { it.toByte() }
        val source = source(bytes, sha256 = null)
        stage(source, bytes, ".part")
        stage(source, "${source.url}\n".toByteArray(), ".part.from")
        assertTrue(runCatching { unpack(source) }.exceptionOrNull() is IOException)
        assertFalse(downloads.hasStarted(source))
        assertFalse(target.exists())
    }

    @Test fun `a damaged archive leaves no model behind`() = runBlocking {
        val bytes = archive("top/a.onnx" to "weights")
        val source = source(bytes, sha256 = "0".repeat(64))
        stage(source, bytes)
        assertTrue(runCatching { unpack(source) }.exceptionOrNull() is IOException)
        assertFalse(downloads.hasStarted(source))
        assertFalse(target.exists())
    }

    @Test fun `one install at a time into the same place`() = runBlocking {
        val running = AtomicInteger()
        val most = AtomicInteger()
        List(4) {
            async(Dispatchers.IO) {
                downloads.alone(target) {
                    most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    delay(20)
                    running.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(1, most.get())
    }

    @Test fun `damage found by the download itself is reported once`() = runBlocking {
        val file = tmp.newFile("a.gguf").apply { writeText("bad") }
        val whole = CompletableDeferred<Boolean>()
        val told = AtomicInteger()
        val reported = CompletableDeferred<Unit>()
        val loaded = downloads.load(
            ModelFile(file, sha("good".toByteArray())), Fetched(file, whole), { told.incrementAndGet(); reported.complete(Unit) },
        ) {
            file.delete() // what the download does with a damaged file
            "model"
        }
        assertEquals("model", loaded)
        whole.complete(false)
        withTimeout(5_000) { reported.await() }
        delay(100)
        assertEquals(1, told.get())
    }

    @Test fun `an installed file is checked behind the load`() = runBlocking {
        val file = tmp.newFile("a.gguf").apply { writeText("bad") }
        val reported = CompletableDeferred<Unit>()
        downloads.load(ModelFile(file, sha("good".toByteArray())), null, { reported.complete(Unit) }) { "model" }
        withTimeout(5_000) { reported.await() }
        assertFalse(file.exists())
    }

    @Test fun `a load that fails on a damaged download says so`() = runBlocking {
        val file = tmp.newFile("a.gguf").apply { writeText("bad") }
        val failure = runCatching {
            downloads.load(ModelFile(file, sha("good".toByteArray())), Fetched(file, CompletableDeferred(false)), {}) {
                file.delete()
                error("not a model")
            }
        }.exceptionOrNull()
        assertTrue(failure is DamagedModelException)
    }
}
