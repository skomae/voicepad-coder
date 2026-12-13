package com.voicepad.app.coder

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubJsonTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test fun parsesCommitsWithoutFiles() {
        val text = """
            [{
              "sha": "d5de2bb4cafe...",
              "commit": {
                "author": { "name": "skomae" },
                "message": "seed: LFC android scaffold\n\nbody line",
                "committer": { "date": "2026-11-27T10:05:36Z" }
              }
            }]
        """.trimIndent()
        val commits = GitHubJson.parseCommits(json, text)
        assertEquals(1, commits.size)
        assertEquals("d5de2bb4", commits[0].sha8)
        assertEquals("skomae", commits[0].author)
        assertEquals("seed: LFC android scaffold", commits[0].subject)
        assertEquals("2026-11-27T10:05:36Z", commits[0].committedAt)
        assertTrue(commits[0].files.isEmpty())
    }

    @Test fun parsesCommitFiles() {
        val text = """
            { "files": [ { "filename": "app/build.gradle.kts" }, { "filename": "README.md" } ] }
        """.trimIndent()
        assertEquals(listOf("app/build.gradle.kts", "README.md"), GitHubJson.parseCommitFiles(json, text))
    }

    @Test fun parsesRuns() {
        val text = """
            { "workflow_runs": [
              { "id": 45979152071, "name": "Build app", "status": "completed",
                "conclusion": "success", "html_url": "https://github.com/skomae/Lfc/actions/runs/45979152071",
                "created_at": "2026-11-27T10:05:36Z", "head_sha": "d5de2bb4" }
            ] }
        """.trimIndent()
        val runs = GitHubJson.parseRuns(json, text)
        assertEquals(1, runs.size)
        val run = runs[0]
        assertEquals(45979152071L, run.id)
        assertEquals("Build app", run.name)
        assertEquals("completed", run.status)
        assertEquals("success", run.conclusion)
        assertEquals("d5de2bb4", run.headSha)
    }

    @Test fun parsesArtifacts() {
        val text = """
            { "artifacts": [
              { "name": "apk", "size_in_bytes": 11711982,
                "archive_download_url": "https://api.github.com/repos/skomae/Lfc/actions/artifacts/15187544857/zip",
                "expired": false }
            ] }
        """.trimIndent()
        val artifacts = GitHubJson.parseArtifacts(json, text)
        assertEquals(1, artifacts.size)
        assertEquals("apk", artifacts[0].name)
        assertEquals(11711982L, artifacts[0].sizeBytes)
        assertFalse(artifacts[0].expired)
        assertTrue(artifacts[0].archiveUrl.endsWith("/zip"))
    }

    @Test fun parsesReleasesWithApkAssets() {
        val text = """
            [ { "tag_name": "v1.2.3", "name": "Lfc 1.2.3", "assets": [
                  { "name": "lfc-release.apk", "browser_download_url": "https://github.com/skomae/Lfc/releases/download/v1.2.3/lfc-release.apk", "size": 11 },
                  { "name": "notes.txt", "browser_download_url": "https://example.com/n", "size": 2 }
              ] } ]
        """.trimIndent()
        val releases = GitHubJson.parseReleases(json, text)
        assertEquals(1, releases.size)
        assertEquals("v1.2.3", releases[0].tag)
        assertEquals(2, releases[0].assets.size)
        assertTrue(releases[0].assets.any { it.name.endsWith(".apk") })
    }
    @Test fun runsCarryTheirPullRequestsAndBranch() {
        val text = """
            { "workflow_runs": [
              { "id": 1, "status": "completed", "conclusion": "success", "html_url": "u",
                "created_at": "t", "head_sha": "abc", "head_branch": "feat/x",
                "pull_requests": [ { "number": 12 }, { "number": 15 } ] },
              { "id": 2, "status": "queued", "html_url": "u", "created_at": "t", "pull_requests": [] }
            ] }
        """.trimIndent()
        val runs = GitHubJson.parseRuns(json, text)
        assertEquals(listOf(12, 15), runs[0].pullRequests)
        assertEquals("feat/x", runs[0].headBranch)
        assertTrue(runs[1].pullRequests.isEmpty())
    }

    @Test fun releasesPointBackAtCommitAndPullRequests() {
        val sha = "0123456789abcdef0123456789abcdef01234567"
        // The Build app workflow's notes.
        val built = GitHubApi.Release(
            tag = "v3.1", name = null, assets = emptyList(), targetCommitish = sha,
            body = "Commit: https://github.com/o/r/commit/$sha\nPull request: https://github.com/o/r/pull/12\nBuild: https://github.com/o/r/actions/runs/9",
        )
        assertEquals(sha, built.commit)
        assertEquals(listOf(12), built.pullRequests)
        // VoicePad's own release body: "Pull requests: #3, #4".
        val voicepad = GitHubApi.Release("v1", null, emptyList(), "main", "Built from commit https://github.com/o/r/commit/$sha · Pull requests: #3, #4")
        assertEquals(sha, voicepad.commit)
        assertEquals(listOf(3, 4), voicepad.pullRequests)
        // A release that names neither.
        val bare = GitHubApi.Release("v0", null, emptyList(), "main", "notes")
        assertEquals(null, bare.commit)
        assertTrue(bare.pullRequests.isEmpty())
    }

    @Test fun parsesPullNumbersForACommit() {
        assertEquals(listOf(7, 3), GitHubJson.parsePullNumbers(json, """[ { "number": 7 }, { "number": 3 } ]"""))
    }
}
