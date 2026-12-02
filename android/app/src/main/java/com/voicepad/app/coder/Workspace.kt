package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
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
 *
 * Read/write go through [uriFor] (a document URI built straight from the tree
 * id + relative path) and NOT through DocumentFile.findFile/listFiles. On
 * ColorOS the external-storage provider's queryChildDocuments returns zero rows,
 * so any child lookup that enumerates siblings silently reports the file as
 * missing — the app would see "no answer" from Termux even though Termux wrote
 * the file. Building the document id by hand and opening its stream directly
 * bypasses the broken child query entirely.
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
        val id = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull() ?: return@lazy null
        val volume = id.substringBefore(':', "")
        val path = id.substringAfter(':', "")
        if (volume != "primary" || path.isEmpty()) return@lazy null
        "/storage/emulated/0/$path"
    }

    private val treeId: String? by lazy {
        runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
    }

    /** The document URI for a workspace-relative [path], without any child query. */
    private fun uriFor(path: String): Uri? {
        val tid = treeId ?: return null
        val rel = path.trim('/').split('/').filter { it.isNotEmpty() }
        val docId = if (rel.isEmpty()) tid else "$tid/${rel.joinToString("/")}"
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    }

    fun exists(path: String): Boolean {
        val uri = uriFor(path) ?: return false
        return runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { it.count > 0 } ?: false
        }.getOrDefault(false)
    }

    fun readText(path: String, limit: Int = 512 * 1024): String? {
        val uri = uriFor(path) ?: return null
        return runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                val buffer = CharArray(limit)
                val read = reader.read(buffer)
                if (read <= 0) "" else String(buffer, 0, read)
            }
        }.getOrNull()
    }

    fun readBytes(path: String): ByteArray? {
        val uri = uriFor(path) ?: return null
        return runCatching { context.contentResolver.openInputStream(uri)?.use(InputStream::readBytes) }.getOrNull()
    }

    fun size(path: String): Long {
        val uri = uriFor(path) ?: return 0
        return runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_SIZE), null, null, null)
                ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
        }.getOrDefault(0L)
    }

    fun lastModified(path: String): Long {
        val uri = uriFor(path) ?: return 0
        return runCatching {
            context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)
                ?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
        }.getOrDefault(0L)
    }

    /** Writes (replacing) [path], creating any missing folders and the file itself. */
    fun write(path: String, bytes: ByteArray): Boolean {
        val parent = path.substringBeforeLast('/', "").trim('/')
        if (parent.isNotEmpty() && !mkdirs(parent)) return false
        val uri = uriFor(path) ?: return false
        return runCatching {
            // openOutputStream only opens a document that already exists, so a
            // brand-new file must be created first via createDocument — which,
            // like mkdirs, never enumerates siblings and so stays safe on ColorOS.
            val target = if (exists(path)) {
                uri
            } else {
                val parentUri = if (parent.isEmpty()) treeUri else uriFor(parent) ?: return@runCatching false
                DocumentsContract.createDocument(
                    context.contentResolver,
                    parentUri,
                    "application/octet-stream",
                    path.substringAfterLast('/'),
                ) ?: return@runCatching false
            }
            context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) } != null
        }.getOrDefault(false)
    }

    fun writeText(path: String, text: String): Boolean = write(path, text.toByteArray())

    fun mkdirs(path: String): Boolean {
        val tid = treeId ?: return false
        var currentId = tid
        for (seg in path.trim('/').split('/').filter { it.isNotEmpty() }) {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, currentId)
            val childId = "$currentId/$seg"
            val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId)
            val exists = runCatching {
                context.contentResolver.query(childUri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)
                    ?.use { it.count > 0 } ?: false
            }.getOrDefault(false)
            currentId = if (exists) childId else runCatching {
                DocumentsContract.createDocument(context.contentResolver, parentUri, DocumentsContract.Document.MIME_TYPE_DIR, seg)
                    ?.let { DocumentsContract.getDocumentId(it) }
            }.getOrNull() ?: return false
        }
        return true
    }

    fun delete(path: String) {
        val uri = uriFor(path) ?: return
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
    }

    /**
     * Renames a file inside the workspace (same parent). Used to publish a job
     * envelope atomically: the daemon in Termux must never read a half-written
     * JSON file, because a truncated base64 field would run the wrong script.
     */
    fun rename(path: String, newName: String): Boolean {
        val uri = uriFor(path) ?: return false
        return runCatching { DocumentsContract.renameDocument(context.contentResolver, uri, newName) != null }
            .getOrDefault(false)
    }

    fun clearDir(path: String) {
        val dir = find(path) ?: return
        dir.listFiles().forEach { it.delete() }
    }

    fun list(path: String): List<DocumentFile> = find(path)?.listFiles()?.toList().orEmpty()

    /** DocumentFile-backed lookup; used for the tree root and enumeration paths that still work. */
    fun find(path: String): DocumentFile? {
        var current = root ?: return null
        for (segment in path.trim('/').split('/').filter { it.isNotEmpty() }) {
            current = current.findFile(segment) ?: return null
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
            // cleared storage) while the preference survives. The tree root's
            // exists/canWrite don't enumerate children, so they're safe on
            // ColorOS (unlike child lookups).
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

    /** The Termux job queue: envelopes in, answers out (see assets/vpc-daemon.sh). */
    const val JOB_IN = "$JOBS/in"
    const val JOB_OUT = "$JOBS/out"
    const val HEARTBEAT = "$JOBS/daemon.heartbeat"
    fun jobEnvelope(id: String) = "$JOB_IN/$id.json"
    fun jobTemp(id: String) = "$JOB_IN/$id.tmp"
    fun jobStdout(id: String) = "$JOB_OUT/$id.out"
    fun jobStderr(id: String) = "$JOB_OUT/$id.err"
    fun jobExit(id: String) = "$JOB_OUT/$id.exit"

    /** The daemon script the app drops in the shared folder for Termux to run. */
    const val DAEMON = "bin/vpc-daemon.sh"
}
