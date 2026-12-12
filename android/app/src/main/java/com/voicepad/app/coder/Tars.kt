package com.voicepad.app.coder

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.ByteArrayInputStream

/** Reads a .tar.gz into memory. Used to move a project between the phone, Mac and GitHub. */
object Tars {

    fun extractGz(bytes: ByteArray, skip: Set<String> = setOf(".git", "build", ".gradle")): Map<String, ByteArray> {
        val files = LinkedHashMap<String, ByteArray>()
        TarArchiveInputStream(GzipCompressorInputStream(ByteArrayInputStream(bytes))).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                val name = entry.name.removePrefix("./")
                if (name.isEmpty() || entry.isDirectory) continue
                if (name.split('/').any { it in skip }) continue
                // Archives from a phone shouldn't be trusted to stay in their folder.
                if (name.split('/').any { it == ".." }) continue
                files[name] = tar.readBytes()
            }
        }
        return files
    }

    /** Strips the single top-level folder GitHub wraps its tarballs in. */
    fun stripTopLevel(files: Map<String, ByteArray>): Map<String, ByteArray> {
        if (files.isEmpty()) return files
        val tops = files.keys.map { it.substringBefore('/') }.toSet()
        if (tops.size != 1 || tops.first().isEmpty()) return files
        val prefix = tops.first() + "/"
        return files.mapKeys { (k, _) -> k.removePrefix(prefix) }.filterKeys { it.isNotEmpty() }
    }

    /** Wraps a directory listing into a .tar.gz (no gzip writer needed elsewhere, so keep it simple). */
    fun archive(files: Map<String, ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        org.apache.commons.compress.archivers.tar.TarArchiveOutputStream(
            org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream(out)
        ).use { tar ->
            for ((path, content) in files) {
                val entry = org.apache.commons.compress.archivers.tar.TarArchiveEntry(path)
                entry.size = content.size.toLong()
                entry.mode = 0b110100100 // 0644
                tar.putArchiveEntry(entry)
                tar.write(content)
                tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }
}
