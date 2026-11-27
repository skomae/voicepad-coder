package com.voicepad.app.coder

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Drives the whole loop: write down an idea, hand the project to pi (or
 * claude-code) inside Termux, get the changed project back, put it in a
 * GitHub repo, build it there or on this Mac, install the APK here.
 */
class CoderController(private val context: Context, private val scope: CoroutineScope) {

    data class UiState(
        val projects: List<CoderProject> = emptyList(),
        val workspaceName: String? = null,
        val workspacePath: String? = null,
        val termuxInstalled: Boolean = false,
        val hasToken: Boolean = false,
        val agent: AgentSettings = AgentSettings(),
        /** Slug of the project being worked on. */
        val busy: String? = null,
        /** What's happening right now, in words. */
        val activity: String = "",
        val log: String = "",
        val logProject: String? = null,
        /** Parsed agent stream: what it is doing, tool by tool. */
        val events: List<AgentEvent> = emptyList(),
        val visible: Boolean = false,
        val message: String? = null,
        /** An APK is ready to install for this slug. */
        val readyToInstall: String? = null,
    )

    private val prefs = context.getSharedPreferences("coder", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val apiKey: String get() = prefs.getString("apiKey", "").orEmpty()
    private val token: String get() = prefs.getString("token", "").orEmpty()
    /** The agent run in progress, so Halt can stop it. */
    private var runJob: Job? = null

    private val workspace: Workspace? get() = Workspace.saved(context)

    fun open() = _state.update { it.copy(visible = true) }
    fun close() = _state.update { it.copy(visible = false, message = null) }

    fun refresh() {
        if (prefs.contains("workspaceTree") && Workspace.saved(context) == null) Workspace.forget(context)
        _state.update {
            it.copy(
                workspaceName = workspace?.displayName,
                workspacePath = workspace?.realPath,
                termuxInstalled = TermuxBridge.installed(context),
                hasToken = token.isNotBlank(),
            )
        }
    }

    fun dismissMessage() = _state.update { it.copy(message = null) }

    // region Settings

    fun setToken(value: String) {
        prefs.edit().putString("token", value.trim()).apply()
        _state.update { it.copy(hasToken = value.isNotBlank()) }
    }

    fun setApiKey(value: String) {
        prefs.edit().putString("apiKey", value.trim()).apply()
    }

    fun setAgent(settings: AgentSettings) {
        prefs.edit().putString("agent", json.encodeToString(AgentSettings.serializer(), settings)).apply()
        _state.update { it.copy(agent = settings) }
    }

    fun pickWorkspace(uri: Uri) {
        val saved = Workspace.save(context, uri)
        if (saved == null) {
            _state.update {
                it.copy(message = "That folder can't be shared with Termux. Pick one on this phone's storage (Documents/VoicePadCoder).")
            }
            return
        }
        refresh()
        _state.update { it.copy(message = "Projects live in ${saved.realPath}.") }
    }

    fun termuxSetupCommand(): String = TermuxBridge.setupHint()
    fun termuxInstalled(): Boolean = TermuxBridge.installed(context)

    // endregion

    // region Projects

    fun newProject(idea: String) {
        val text = idea.trim()
        if (text.isEmpty()) return
        val ws = workspace
        if (ws == null) {
            _state.update { it.copy(message = "Choose a project folder first (the gear icon).") }
            return
        }
        val existing = _state.value.projects
        val slug = uniqueSlug(Slugs.slug(text), existing.map { it.slug }.toSet())
        val appId = Slugs.appId(slug, existing.map { it.appId }.toSet())
        val project = CoderProject(
            slug = slug,
            name = Slugs.displayName(text),
            appId = appId,
            idea = text,
            status = "Writing the project…",
        )
        save(existing + project)

        scope.launch(Dispatchers.IO) {
            val ok = ws.materialiseTemplate(WorkspacePaths.staging(slug), project.name, appId, text)
            if (!ok) {
                update(slug) { it.copy(status = "Could not write the project files.") }
                return@launch
            }
            val imported = withContext(Dispatchers.IO) {
                ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) } == true
            }
            update(slug) {
                it.copy(status = if (imported) "Ready to vibe" else "Ready (Termux picks it up on the first run)")
            }
        }
    }

    fun deleteProject(slug: String) {
        val ws = workspace
        save(_state.value.projects.filterNot { it.slug == slug })
        scope.launch(Dispatchers.IO) {
            ws?.delete(WorkspacePaths.staging(slug))
            ws?.delete(WorkspacePaths.export(slug))
            ws?.delete(WorkspacePaths.apk(slug))
            ws?.delete(WorkspacePaths.log(slug))
        }
    }

    /** Rebuilds the staged copy from the template, keeping the idea and the name. */
    fun resetTemplate(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        scope.launch(Dispatchers.IO) {
            ws.clearDir(WorkspacePaths.staging(slug))
            ws.materialiseTemplate(WorkspacePaths.staging(slug), project.name, project.appId, project.idea)
            ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) }
            update(slug) { it.copy(status = "Template restored") }
        }
    }

    // endregion

    // region Agent

    fun vibe(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val shared = ws.realPath ?: return
        if (apiKey.isBlank()) {
            _state.update { it.copy(message = "Add an API key for ${_state.value.agent.provider.label} first.") }
            return
        }
        val job = Slugs.newJobId()
        val prompt = prompt(project)
        start(slug, "Vibing with ${_state.value.agent.kind.label}…")
        runJob = scope.launch(Dispatchers.IO) {
            try {
                _state.update { it.copy(events = emptyList()) }
                ws.clearDir(WorkspacePaths.LOGS)
                ws.writeText(WorkspacePaths.log(slug), "")
                ws.writeText(WorkspacePaths.job(slug, job), "queued")
                // Bring Termux's copy up to date first: the folder may have changed,
                // or the project may never have been imported (Termux installed later).
                TermuxBridge.run(context, TermuxBridge.scriptImport(shared, slug))
                val sent = TermuxBridge.run(context, TermuxBridge.scriptVibe(shared, slug, job, _state.value.agent, apiKey, prompt))
                if (!sent) {
                    fail(slug, "Termux isn't installed.")
                    return@launch
                }
                val outcome = await(project, job, TIMEOUT_AGENT_MS)
                refreshLog(slug)
                when (outcome) {
                    "done" -> update(slug) { it.copy(status = "Vibed — review the log, then build") }
                    "no-project" -> fail(slug, "The project isn't in Termux yet.")
                    null -> fail(slug, "The agent didn't start. Allow external apps in Termux (see the gear icon).")
                    else -> fail(slug, "The agent stopped with an error — see the log.")
                }
                _state.update { it.copy(readyToInstall = null) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }

    /** Stops the running agent. */
    fun halt(slug: String) {
        runJob?.cancel()
        runJob = null
        val shared = workspace?.realPath
        if (shared != null) {
            scope.launch(Dispatchers.IO) { TermuxBridge.run(context, TermuxBridge.scriptHalt(shared, slug)) }
        }
        update(slug) { it.copy(status = "Halted") }
        _state.update {
            it.copy(busy = null, activity = "", message = "Halted. The agent may have left the app half-written — run Vibe again, or restore the template first.")
        }
    }

    private fun prompt(project: CoderProject): String = buildString {
        appendLine("You are building an Android app inside this repository. The project already compiles.")
        appendLine()
        appendLine("The app: ${project.name} (applicationId ${project.appId})")
        appendLine("What it should do, in the user's words:")
        appendLine(project.idea.trim())
        appendLine()
        appendLine("Rules:")
        appendLine("- Write the app in the package ${project.appId}, starting from app/src/main/java/${Slugs.sourcePath(project.appId)}/MainActivity.kt; add more files in that package as needed.")
        appendLine("- Jetpack Compose with Material 3 only, plus what is already in app/build.gradle.kts. Do not add dependencies, plugins or Gradle changes unless the app truly needs them.")
        appendLine("- On-device only: no API keys, no accounts, no analytics, no network calls that need a server.")
        appendLine("- Keep the app name and the launcher entry point. Keep the code compiling: finish with a complete implementation, not a stub or TODOs.")
        appendLine("- Do not touch .github/, gradle wrapper files or the signing configuration.")
    }

    // endregion

    // region GitHub

    fun attachRepo(slug: String, fullName: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val (owner, name) = parseRepo(fullName) ?: run {
            _state.update { it.copy(message = "Use owner/name, e.g. skomae/my-app.") }
            return
        }
        if (token.isBlank()) {
            _state.update { it.copy(message = "Add a GitHub token first (the gear icon).") }
            return
        }
        start(slug, "Fetching $owner/$name…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val repo = api.repo(owner, name) ?: throw GitHubException("$owner/$name isn't visible to this token.")
                if (!repo.private) throw GitHubException("VoicePad Coder only works in private repos: make $owner/$name private first.")
                val tarball = api.downloadTarball(owner, name) ?: error("Empty repo")
                val files = Tars.extractGz(tarball)
                if (files.isEmpty()) throw GitHubException("$owner/$name has no files to work on.")
                ws.clearDir(WorkspacePaths.staging(slug))
                for ((path, bytes) in files) {
                    // The workflow the app dispatches is written below, from the template.
                    if (path.startsWith(".github/workflows/")) continue
                    ws.write("${WorkspacePaths.staging(slug)}/$path", bytes)
                }
                ws.writeText("${WorkspacePaths.staging(slug)}/${ProjectTemplate.WORKFLOW}", workflowFor(project.name).toString(Charsets.UTF_8))
                ws.realPath?.let { TermuxBridge.run(context, TermuxBridge.scriptImport(it, slug)) }
                update(slug) { it.copy(repo = repo.fullName, branch = repo.defaultBranch, status = "Working in ${repo.fullName}") }
                _state.update { it.copy(message = "Ready: ${files.size} files from ${repo.fullName}.") }
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }
    // endregion

    // region Build

    fun buildInCi(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        if (token.isBlank()) {
            _state.update { it.copy(message = "Add a GitHub token first (the gear icon).") }
            return
        }
        start(slug, "Collecting the project…")
        scope.launch(Dispatchers.IO) {
            try {
                val api = GitHubApi(token)
                val repo = ensureRepo(api, project)
                val files = collect(ws, slug) ?: throw GitHubException("Nothing to build yet: run the agent first.")
                // Wall-clock version codes: every build of every project is newer
                // than the last one, so an install always replaces instead of
                // failing as a downgrade (ColorOS takes its time over both).
                val version = versionNow()
                _state.update { it.copy(activity = "Pushing ${files.size} files to ${repo.fullName}…") }
                val commit = api.pushFiles(repo.owner, repo.name, project.branch, files, "VoicePad Coder: ${project.name}")
                update(slug) { it.copy(repo = repo.fullName, lastCommit = commit, versionCode = version) }
                _state.update { it.copy(activity = "Starting the build on GitHub Actions…") }
                val since = isoNow()
                api.dispatch(repo.owner, repo.name, "coder-build.yml", project.branch, mapOf("versionCode" to version.toString()))
                val run = awaitRun(api, repo, since)
                    ?: throw GitHubException("No build appeared. Check Actions → Build app in ${repo.fullName}.")
                if (run.conclusion != "success") {
                    update(slug) {
                        it.copy(lastBuild = BuildRecord(BuildKind.CI, BuildState.FAILED, message = run.conclusion ?: run.status, runUrl = run.htmlUrl), status = "Build failed")
                    }
                    throw GitHubException("The build failed (${run.conclusion ?: run.status}). ${run.htmlUrl}")
                }
                _state.update { it.copy(activity = "Downloading the APK…") }
                val zip = api.downloadArtifacts(repo.owner, repo.name, run.id) ?: throw GitHubException("The build produced no APK.")
                val apkName = apkInside(zip) ?: throw GitHubException("No APK in the build's artifacts.")
                val apkBytes = unzipOne(zip, apkName)
                ws.write(WorkspacePaths.apk(slug), apkBytes)
                update(slug) {
                    it.copy(
                        lastBuild = BuildRecord(BuildKind.CI, BuildState.SUCCESS, message = "run ${run.id}", runUrl = run.htmlUrl),
                        status = "Built on GitHub",
                    )
                }
                _state.update { it.copy(readyToInstall = slug, message = "Built and downloaded. Install it below.") }
            } catch (e: Exception) {
                update(slug) { it.copy(status = "Build failed") }
                _state.update { it.copy(message = e.message ?: e.toString()) }
            } finally {
                busy(null)
            }
        }
    }

    /**
     * Local build: export the project to the shared folder and hand over the
     * one command that builds and installs it with the same keystore.
     */
    fun buildLocally(slug: String) {
        val project = project(slug) ?: return
        val ws = workspace ?: return
        val job = Slugs.newJobId()
        val shared = ws.realPath ?: return
        start(slug, "Exporting the project…")
        scope.launch(Dispatchers.IO) {
            try {
                ws.writeText(WorkspacePaths.job(slug, job), "queued")
                TermuxBridge.run(context, TermuxBridge.scriptImport(shared, slug))
                val sent = TermuxBridge.run(context, TermuxBridge.scriptExport(shared, slug, job))
                if (!sent) throw GitHubException("Termux isn't installed.")
                val outcome = await(project, job, TIMEOUT_EXPORT_MS)
                if (outcome != "done") throw GitHubException("Couldn't export the project (${outcome ?: "Termux didn't answer"}).")
                toast("Exported to $shared/${WorkspacePaths.export(slug)}\nRun: ~/projects/voicepad-coder/scripts/coder-local-build.sh $slug")
            } catch (e: Exception) {
                fail(slug, e.message ?: e.toString())
            } finally {
                busy(null)
            }
        }
    }

    fun install(slug: String) {
        val ws = workspace ?: return
        scope.launch(Dispatchers.IO) {
            val bytes = ws.readBytes(WorkspacePaths.apk(slug)) ?: run {
                _state.update { it.copy(message = "No APK for $slug yet.") }
                return@launch
            }
            val file = File(context.cacheDir, "coder/$slug.apk").apply {
                parentFile?.mkdirs()
                writeBytes(bytes)
            }
            val result = ApkInstaller.install(context, file)
            if (!result.ok) {
                _state.update { it.copy(message = result.message) }
            }
        }
    }

    fun openRunUrl(slug: String) {
        val url = project(slug)?.lastBuild?.runUrl ?: project(slug)?.repo?.let { "https://github.com/$it/actions" } ?: return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun copyLocalCommand(slug: String) {
        toast("~/projects/voicepad-coder/scripts/coder-local-build.sh $slug")
    }

    // endregion

    // region Log

    fun refreshLog(slug: String) {
        val ws = workspace ?: return
        val log = ws.readText(WorkspacePaths.log(slug), 200_000).orEmpty()
        val events = AgentEvents.parseAll(ws.readText(WorkspacePaths.jsonl(slug), 400_000).orEmpty())
        _state.update { it.copy(log = log, events = events, logProject = slug) }
    }

    fun clearLog(slug: String) {
        workspace?.writeText(WorkspacePaths.log(slug), "")
        _state.update { it.copy(log = "", logProject = slug) }
    }

    // endregion

    // region Plumbing

    private suspend fun ensureRepo(api: GitHubApi, project: CoderProject): GitHubApi.Repo {
        project.repo?.let { full ->
            val (owner, name) = parseRepo(full) ?: throw GitHubException("Bad repo name $full")
            val repo = api.repo(owner, name) ?: throw GitHubException("$full isn't visible to this token.")
            if (!repo.private) throw GitHubException("$full is public. VoicePad Coder only builds private repos.")
            return repo
        }
        val created = api.createRepo(project.slug, "Vibed with VoicePad Coder: ${project.idea.take(120)}")
        update(project.slug) { it.copy(repo = created.fullName, branch = created.defaultBranch) }
        return created
    }

    private suspend fun collect(ws: Workspace, slug: String): Map<String, ByteArray>? {
        val exported = ws.readBytes(WorkspacePaths.export(slug)) ?: return null
        val files = Tars.extractGz(exported)
        if (files.isEmpty()) return null
        // The build workflow is ours; the agent is told not to touch it.
        return files.toMutableMap().apply {
            if (keys.none { it.endsWith("coder-build.yml") }) {
                val name = project(slug)?.name ?: slug
                put(ProjectTemplate.WORKFLOW, workflowFor(name))
            }
        }
    }

    /** Same workflow the template ships, for repos attached from GitHub that don't have one. */
    private fun workflowFor(name: String): ByteArray =
        ProjectTemplate.files(name, "com.voicepad.coder.apps.$name", name)
            .first { it.path == ProjectTemplate.WORKFLOW }.text.toByteArray()

    private suspend fun awaitRun(api: GitHubApi, repo: GitHubApi.Repo, since: String): GitHubApi.Run? {
        val deadline = System.currentTimeMillis() + TIMEOUT_BUILD_MS
        while (System.currentTimeMillis() < deadline) {
            val run = api.latestRun(repo.owner, repo.name, "coder-build.yml", since)
            if (run != null) {
                _state.update { it.copy(activity = "Build ${run.status}${run.conclusion?.let { c -> " · $c" } ?: ""}") }
                if (run.status == "completed") return run
            }
            delay(10_000)
        }
        return null
    }

    private suspend fun await(project: CoderProject, job: String, timeoutMs: Long): String? {
        val ws = workspace ?: return null
        val path = WorkspacePaths.job(project.slug, job)
        val deadline = System.currentTimeMillis() + timeoutMs
        var lastLogSize = -1L
        while (System.currentTimeMillis() < deadline) {
            val jobState = ws.readText(path)?.trim()
            if (jobState != null && jobState != "queued" && jobState != "running") return jobState
            val streamed = ws.readText(WorkspacePaths.jsonl(project.slug), 400_000).orEmpty()
            val parsed = AgentEvents.parseAll(streamed)
            val size = ws.size(WorkspacePaths.jsonl(project.slug))
            if (size != lastLogSize) {
                lastLogSize = size
                _state.update {
                    it.copy(
                        events = parsed,
                        activity = AgentEvents.headline(parsed) ?: it.activity,
                        logProject = project.slug,
                    )
                }
            }
            delay(1200)
        }
        return null
    }

    private fun apkInside(zip: ByteArray): String? {
        ZipInputStream(java.io.ByteArrayInputStream(zip)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (!entry.isDirectory && entry.name.endsWith(".apk")) return entry.name
            }
        }
        return null
    }

    private fun unzipOne(zip: ByteArray, name: String): ByteArray {
        ZipInputStream(java.io.ByteArrayInputStream(zip)).use { stream ->
            while (true) {
                val entry = stream.nextEntry ?: break
                if (entry.name == name) return stream.readBytes()
            }
        }
        error("$name isn't in the artifact")
    }

    private fun uniqueSlug(base: String, taken: Set<String>): String {
        if (base !in taken) return base
        var n = 2
        while ("$base-$n" in taken) n++
        return "$base-$n"
    }

    private fun parseRepo(full: String): Pair<String, String>? {
        val parts = full.trim().trim('/').removePrefix("https://github.com/").split('/')
        if (parts.size != 2 || parts.any { it.isBlank() }) return null
        return parts[0] to parts[1].removeSuffix(".git")
    }

    private fun isoNow(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date())

    private fun start(slug: String, activity: String) {
        _state.update { it.copy(busy = slug, activity = activity, message = null) }
        update(slug) { it.copy(status = activity) }
    }

    private fun busy(slug: String?) = _state.update { it.copy(busy = slug, activity = "") }

    private fun fail(slug: String, message: String) {
        update(slug) { it.copy(status = message.take(140)) }
        _state.update { it.copy(message = message) }
    }

    /** Minutes since the epoch: fits in versionCode's Int and always moves forward. */
    private fun versionNow(): Int = (System.currentTimeMillis() / 60_000L).toInt()

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    private fun project(slug: String): CoderProject? = _state.value.projects.firstOrNull { it.slug == slug }

    private fun update(slug: String, block: (CoderProject) -> CoderProject) {
        save(_state.value.projects.map { if (it.slug == slug) block(it) else it })
    }

    private fun save(projects: List<CoderProject>) {
        prefs.edit().putString("projects", json.encodeToString(kotlinx.serialization.builtins.ListSerializer(CoderProject.serializer()), projects)).apply()
        _state.update { it.copy(projects = projects) }
    }

    private fun load(): UiState {
        val projects = runCatching {
            prefs.getString("projects", null)?.let {
                json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(CoderProject.serializer()), it)
            }
        }.getOrNull().orEmpty()
        val agent = runCatching {
            prefs.getString("agent", null)?.let { json.decodeFromString(AgentSettings.serializer(), it) }
        }.getOrNull() ?: AgentSettings()
        return UiState(
            projects = projects,
            agent = agent,
            hasToken = token.isNotBlank(),
            termuxInstalled = TermuxBridge.installed(context),
            workspaceName = workspace?.displayName,
            workspacePath = workspace?.realPath,
        )
    }

    private companion object {
        const val TIMEOUT_AGENT_MS = 30 * 60 * 1000L
        const val TIMEOUT_EXPORT_MS = 3 * 60 * 1000L
        const val TIMEOUT_BUILD_MS = 25 * 60 * 1000L
    }
}
