package com.voicepad.app.coder

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Emits a real project from [ProjectTemplate] next to the build, so the
 * template can be compiled for real (`./gradlew assembleRelease` in it) rather
 * than only asserted about. A unit test can't open the app's assets, so the
 * Gradle wrapper is copied from the host project instead.
 */
class ProjectTemplateEmitTest {

    @Test fun emitsABuildableProject() {
        val root = File("build/coder-template/notes-demo")
        root.deleteRecursively()
        root.mkdirs()

        val files = ProjectTemplate.files(
            name = "Notes demo",
            appId = "dev.vibed.notesdemo",
            idea = "a notes app where I add items by speaking and tag them",
        )
        for (file in files) {
            val out = File(root, file.path)
            out.parentFile?.mkdirs()
            out.writeText(file.text)
        }
        // The Gradle wrapper ships in the app's assets; here it comes from the host repo.
        val host = File("..")
        for ((path, _) in ProjectTemplate.binaryAssets) {
            val source = when {
                path.endsWith(".jar") -> File(host, "gradle/wrapper/gradle-wrapper.jar")
                else -> File(host, "gradlew")
            }
            val out = File(root, path)
            out.parentFile?.mkdirs()
            source.copyTo(out, overwrite = true)
        }
        File(root, "gradlew").setExecutable(true)

        assertTrue(File(root, "gradlew").canExecute())
        assertTrue(File(root, "app/src/main/java/dev/vibed/notesdemo/MainActivity.kt").isFile)
        assertTrue(File(root, ".github/workflows/coder-build.yml").isFile)
        println("emitted ${files.size} files to ${root.absolutePath}")
    }
}
