package com.voicepad.app.coder

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

class GitHubException(message: String) : IOException(message)

/**
 * The pieces of GitHub a coding session needs: open (or create) a repo, put a
 * whole project in it in one commit, start the build workflow, fetch the APK
 * it produced. Uses the REST API directly, so nothing has to be installed in
 * Termux for it.
 */
class GitHubApi(private val token: String, private val json: Json = Json { ignoreUnknownKeys = true }) {

    data class Repo(
        val owner: String,
        val name: String,
        val private: Boolean,
        val defaultBranch: String,
        /** ISO-8601 of the last push, for the repo list; null when GitHub didn't say. */
        val pushedAt: String? = null,
    ) {
        val fullName: String get() = "$owner/$name"
        val url: String get() = "https://github.com/$owner/$name"
    }

    data class Run(val id: Long, val status: String, val conclusion: String?, val htmlUrl: String, val createdAt: String)

    private class Response(val code: Int, val body: ByteArray, val headers: Map<String, List<String>>) {
        val text: String get() = body.toString(Charsets.UTF_8)
    }

    suspend fun login(): String = withContext(Dispatchers.IO) {
        val r = get("/user")
        check(r.code == 200) { "GitHub rejected the token (${r.code})." }
        json.parseToJsonElement(r.text).jsonObject["login"]!!.jsonPrimitive.content
    }

    /** Every repo this token can push to, newest push first (the Repo tab's list). */
    suspend fun listRepos(limit: Int = 40): List<Repo> = withContext(Dispatchers.IO) {
        val r = get("/user/repos?sort=pushed&per_page=${limit.coerceIn(1, 100)}&affiliation=owner,collaborator")
        check(r.code == 200) { "GitHub error ${r.code}: ${r.text.take(200)}" }
        json.parseToJsonElement(r.text).jsonArray.map { parseRepo(it.jsonObject) }
    }

    suspend fun repo(owner: String, name: String): Repo? = withContext(Dispatchers.IO) {
        val r = get("/repos/$owner/$name")
        if (r.code == 404) null else {
            check(r.code == 200) { "GitHub error ${r.code}: ${r.text.take(200)}" }
            parseRepo(r.text)
        }
    }

    suspend fun createRepo(name: String, description: String): Repo = withContext(Dispatchers.IO) {
        val body = buildJsonObject {
            put("name", name)
            put("description", description.take(350))
            put("private", true)
            put("auto_init", false)
            put("has_issues", true)
            put("has_wiki", false)
        }
        val r = send("POST", "/user/repos", body.toString())
        if (r.code == 422) throw GitHubException("A repo called $name already exists (or that name is taken).")
        check(r.code == 201) { "Could not create the repo (${r.code}): ${r.text.take(200)}" }
        parseRepo(r.text)
    }

    /** The repo's default branch as a .tar.gz, or null when the repo is empty. */
    suspend fun downloadTarball(owner: String, name: String): ByteArray? = withContext(Dispatchers.IO) {
        val r = send("GET", "https://api.github.com/repos/$owner/$name/tarball", body = null, absolute = true)
        if (r.code == 404) return@withContext null
        check(r.code in 200..299) { "Downloading $owner/$name failed (${r.code})." }
        r.body
    }

    /** Every file in [files], in one commit on [branch]. Returns the new commit sha. */
    suspend fun pushFiles(
        owner: String,
        name: String,
        branch: String,
        files: Map<String, ByteArray>,
        message: String,
    ): String = withContext(Dispatchers.IO) {
        val head = get("/repos/$owner/$name/git/ref/heads/$branch")
        val headSha = if (head.code == 200) {
            json.parseToJsonElement(head.text).jsonObject["object"]!!.jsonObject["sha"]!!.jsonPrimitive.content
        } else null

        val tree = buildJsonArray {
            for ((path, bytes) in files) {
                if (path.endsWith("/")) continue
                val blob = send("POST", "/repos/$owner/$name/git/blobs", buildJsonObject {
                    put("content", Base64.getEncoder().encodeToString(bytes))
                    put("encoding", "base64")
                }.toString())
                check(blob.code == 201) { "Uploading $path failed (${blob.code})." }
                val sha = json.parseToJsonElement(blob.text).jsonObject["sha"]!!.jsonPrimitive.content
                add(buildJsonObject {
                    put("path", path)
                    put("mode", "100644")
                    put("type", "blob")
                    put("sha", sha)
                })
            }
        }

        val baseTree = headSha?.let { sha ->
            val commit = get("/repos/$owner/$name/git/commits/$sha")
            if (commit.code == 200) json.parseToJsonElement(commit.text).jsonObject["tree"]!!.jsonObject["sha"]!!.jsonPrimitive.content else null
        }
        val treeBody = buildJsonObject {
            if (baseTree != null) put("base_tree", baseTree)
            put("tree", tree)
        }
        val treeRes = send("POST", "/repos/$owner/$name/git/trees", treeBody.toString())
        check(treeRes.code == 201) { "GitHub would not take the tree (${treeRes.code}): ${treeRes.text.take(200)}" }
        val treeSha = json.parseToJsonElement(treeRes.text).jsonObject["sha"]!!.jsonPrimitive.content

        val commitBody = buildJsonObject {
            put("message", message)
            put("tree", treeSha)
            if (headSha != null) put("parents", buildJsonArray { add(headSha) })
        }
        val commitRes = send("POST", "/repos/$owner/$name/git/commits", commitBody.toString())
        check(commitRes.code == 201) { "Could not create the commit (${commitRes.code})." }
        val commitSha = json.parseToJsonElement(commitRes.text).jsonObject["sha"]!!.jsonPrimitive.content

        val refRes = if (headSha == null) {
            send("POST", "/repos/$owner/$name/git/refs", buildJsonObject {
                put("ref", "refs/heads/$branch")
                put("sha", commitSha)
            }.toString())
        } else {
            send("PATCH", "/repos/$owner/$name/git/refs/heads/$branch", buildJsonObject {
                put("sha", commitSha)
                put("force", false)
            }.toString())
        }
        check(refRes.code in 200..201) { "Could not update $branch (${refRes.code})." }
        commitSha
    }

    suspend fun dispatch(owner: String, name: String, workflowFile: String, ref: String, inputs: Map<String, String>) {
        withContext(Dispatchers.IO) {
            val body = buildJsonObject {
                put("ref", ref)
                putJsonObject("inputs") { inputs.forEach { (k, v) -> put(k, v) } }
            }
            val r = send("POST", "/repos/$owner/$name/actions/workflows/$workflowFile/dispatches", body.toString())
            check(r.code == 204) {
                when (r.code) {
                    404 -> "The repo has no $workflowFile workflow yet (push the project first)."
                    403 -> "This token may not run workflows."
                    else -> "Starting the build failed (${r.code}): ${r.text.take(200)}"
                }
            }
        }
    }

    /** The newest run of [workflowFile] that started at or after [since] (ISO-8601), if any. */
    suspend fun latestRun(owner: String, name: String, workflowFile: String, since: String?): Run? =
        withContext(Dispatchers.IO) {
            val r = get("/repos/$owner/$name/actions/workflows/$workflowFile/runs?per_page=10")
            check(r.code == 200) { "Could not list builds (${r.code})." }
            val runs = json.parseToJsonElement(r.text).jsonObject["workflow_runs"]?.jsonArray ?: return@withContext null
            runs.mapNotNull { element ->
                val o = element.jsonObject
                Run(
                    id = o["id"]!!.jsonPrimitive.content.toLong(),
                    status = o["status"]?.jsonPrimitive?.contentOrNull ?: "",
                    conclusion = o["conclusion"]?.jsonPrimitive?.contentOrNull,
                    htmlUrl = o["html_url"]?.jsonPrimitive?.contentOrNull ?: "",
                    createdAt = o["created_at"]?.jsonPrimitive?.contentOrNull ?: "",
                )
            }.filter { since == null || it.createdAt >= since }
                .maxByOrNull { it.id }
        }

    /** The zip GitHub keeps for one run's artifacts, or null when the run made none. */
    suspend fun downloadArtifacts(owner: String, name: String, runId: Long): ByteArray? = withContext(Dispatchers.IO) {
        val r = get("/repos/$owner/$name/actions/runs/$runId/artifacts")
        check(r.code == 200) { "Could not list artifacts (${r.code})." }
        val artifacts = json.parseToJsonElement(r.text).jsonObject["artifacts"]?.jsonArray ?: JsonArray(emptyList())
        val url = artifacts.firstOrNull()?.jsonObject?.get("archive_download_url")?.jsonPrimitive?.contentOrNull
            ?: return@withContext null
        val download = send("GET", url, body = null, absolute = true)
        check(download.code in 200..299) { "Downloading the APK failed (${download.code})." }
        download.body
    }

    private fun parseRepo(text: String): Repo = parseRepo(json.parseToJsonElement(text).jsonObject)

    private fun parseRepo(o: JsonObject): Repo = Repo(
        owner = o["owner"]?.jsonObject?.get("login")?.jsonPrimitive?.contentOrNull
            ?: o["owner"]?.jsonPrimitive?.contentOrNull
            ?: "",
        name = o["name"]!!.jsonPrimitive.content,
        private = o["private"]?.jsonPrimitive?.contentOrNull.toBoolean(),
        defaultBranch = o["default_branch"]?.jsonPrimitive?.contentOrNull ?: "main",
        pushedAt = o["pushed_at"]?.jsonPrimitive?.contentOrNull,
    )

    private fun get(path: String): Response = send("GET", path, null)

    private fun send(method: String, path: String, body: String?, absolute: Boolean = false): Response {
        val url = URL(if (absolute) path else "https://api.github.com$path")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            setRequestProperty("User-Agent", "VoicePad-Coder")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                outputStream.use { it.write(body.toByteArray()) }
            }
        }
        val code = try {
            connection.responseCode
        } catch (e: IOException) {
            connection.disconnect()
            throw IOException("Can't reach GitHub: ${e.message}", e)
        }
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
        val headers = connection.headerFields
            .filterKeys { it != null }
            .mapValues { it.value ?: emptyList() }
        connection.disconnect()
        return Response(code, bytes, headers)
    }
}
