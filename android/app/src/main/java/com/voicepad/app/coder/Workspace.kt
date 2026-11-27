package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream

/**
 * The folder VoicePad Coder and Termux share. The app writes projects and jobs
 * here through Android's document API; Termux (a legacy-storage app) sees the
 * same folder at [realPath], so the agent can copy a project into its own home,
 * work on it there, and drop the result back.
 *
 * The folder must be on the phone's own storage (Documents/VoicePadCoder by
 * default); a document provider that hides its real path can't be shared with
 * Termux.
 */
class Workspace(private val context: Context, val treeUri: Uri) {

    val root: DocumentFile? = DocumentFile.fromTreeUri(context, treeUri)

    val displayName: String get() = root?.name ?: "workspace"

    /**
     * "/storage/emulated/0/Documents/VoicePadCoder" for a primary-storage
     * document tree, or null when the provider can't be expressed as a path
     * Termux can reach.
     */
    val realPath: String? by lazy {
        val id = runCatching { android.provider.DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return@lazy null
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':', "")
        if (volume != "primary" || path.isEmpty()) return@lazy null
        "/storage/emulated/0/$path"
    }

    fun exists(path: String): Boolean = find(path) != null

    fun readText(path: String, limit: Int = 512 * 1024): String? {
        val file = find(path) ?: return null
        return runCatching {
            context.contentResolver.openInputStream(file.uri)?.bufferedReader()?.use { reader ->
                val buffer = CharArray(limit)
                val read = reader.read(buffer)
                if (read <= 0) "" else String(buffer, 0, read)
            }
        }.getOrNull()
    }

    fun readBytes(path: String): ByteArray? {
        val file = find(path) ?: return null
        return runCatching { context.contentResolver.openInputStream(file.uri)?.use(InputStream::readBytes) }.getOrNull()
    }

    fun size(path: String): Long = find(path)?.length() ?: 0

    fun lastModified(path: String): Long = find(path)?.lastModified() ?: 0

    /** Writes (replacing) [path], creating any missing folders. */
    fun write(path: String, bytes: ByteArray): Boolean {
        val parent = parentOf(path, create = true) ?: return false
        val name = path.substringAfterLast('/')
        val existing = parent.findFile(name)
        var file = existing ?: parent.createFile(guessMime(name), name) ?: return false
        // The external-storage provider appends the mime type's extension to a
        // new file ("notes.md" + text/plain arrived as "notes.md.txt"), which
        // would make every later write create another copy. Rename it back.
        if (file.name != name) {
            runCatching { file.renameTo(name) }
            file = parent.findFile(name) ?: file
        }
        return runCatching {
            context.contentResolver.openOutputStream(file.uri, "wt")?.use { it.write(bytes) } != null
        }.getOrDefault(false)
    }

    fun writeText(path: String, text: String): Boolean = write(path, text.toByteArray())

    fun mkdirs(path: String): Boolean = parentOf("$path/x", create = true) != null

    fun delete(path: String) {
        find(path)?.delete()
    }

    fun clearDir(path: String) {
        val dir = find(path) ?: return
        dir.listFiles().forEach { it.delete() }
    }

    fun list(path: String): List<DocumentFile> = find(path)?.listFiles()?.toList().orEmpty()

    fun find(path: String): DocumentFile? {
        var current = root ?: return null
        for (segment in path.trim('/').split('/').filter { it.isNotEmpty() }) {
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun parentOf(path: String, create: Boolean): DocumentFile? {
        var current = root ?: return null
        val segments = path.trim('/').split('/').dropLast(1).filter { it.isNotEmpty() }
        for (segment in segments) {
            val next = current.findFile(segment)
                ?: (if (create) current.createDirectory(segment) else null)
            current = next ?: return null
        }
        return current
    }

    /** Copies the project skeleton into [prefix] inside the workspace. */
    fun materialiseTemplate(prefix: String, name: String, appId: String, idea: String): Boolean {
        val files = ProjectTemplate.files(name, appId, idea)
        for (file in files) {
            if (!write("$prefix/${file.path}", file.text.toByteArray())) return false
        }
        for ((path, asset) in ProjectTemplate.binaryAssets) {
            val bytes = context.assets.open(asset).use { it.readBytes() }
            if (!write("$prefix/$path", bytes)) return false
        }
        return true
    }

    /** Assets can't be listed reliably by nested path on every OEM, so probe the known ones. */
    fun assetExists(path: String): Boolean = runCatching { context.assets.open(path).close() }.isSuccess

    private fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "md" -> "text/markdown"
        "kt", "kts", "gradle", "properties", "xml", "yml", "yaml", "txt", "log", "json" -> "text/plain"
        "jar", "apk", "zip" -> "application/octet-stream"
        else -> "application/octet-stream"
    }

    companion object {
        private const val PREFS = "coder"
        private const val KEY_TREE = "workspaceTree"

        /** The folder picked before, if its permission is still held. */
        fun saved(context: Context): Workspace? {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val uri = prefs.getString(KEY_TREE, null)?.let(Uri::parse) ?: return null
            val held = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isWritePermission }
            if (!held) return null
            val workspace = Workspace(context, uri)
            // The folder can be gone (deleted in Files, or an uninstall that
            // cleared storage) while the preference survives.
            val root = workspace.root ?: return null
            if (!root.exists() || !root.canWrite()) return null
            return workspace
        }

        /** Default suggestion for the folder picker: Documents/VoicePadCoder. */
        fun suggestedTreeUri(): Uri =
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADocuments%2FVoicePadCoder")

        /** Records a picked folder; false when it can't be shared with Termux. */
        fun save(context: Context, uri: Uri): Workspace? {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
            val workspace = Workspace(context, uri)
            if (workspace.realPath == null || workspace.root?.canWrite() != true) return null
            workspace.mkdirs("staging")
            workspace.mkdirs("jobs")
            workspace.mkdirs("logs")
            workspace.mkdirs("exports")
            workspace.mkdirs("apk")
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TREE, uri.toString()).apply()
            return workspace
        }

        fun forget(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_TREE).apply()
        }
    }
}

/** Files the app keeps out of the shared folder's way. */
object WorkspacePaths {
    const val STAGING = "staging"
    const val JOBS = "jobs"
    const val LOGS = "logs"
    const val EXPORTS = "exports"
    const val APK = "apk"

    fun staging(slug: String) = "$STAGING/$slug"
    fun job(slug: String, id: String) = "$JOBS/$slug-$id"
    fun log(slug: String) = "$LOGS/$slug.log"
    fun jsonl(slug: String) = "$LOGS/$slug.jsonl"
    fun pid(slug: String) = "$LOGS/$slug.pid"
    fun export(slug: String) = "$EXPORTS/$slug.tar.gz"
    fun apk(slug: String) = "$APK/$slug.apk"
}
