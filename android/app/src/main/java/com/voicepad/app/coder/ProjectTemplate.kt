package com.voicepad.app.coder

/**
 * The skeleton of every vibed app: a one-module Jetpack Compose project that
 * builds here and in CI, signed with the same keystore as VoicePad Coder so
 * builds of the same app replace each other instead of piling up.
 *
 * The agent only has to change app/src/main/java/<pkg>/MainActivity.kt (and may
 * add more files under that package); everything else exists so the project
 * compiles on the first try.
 */
object ProjectTemplate {

    data class File(val path: String, val text: String)

    const val MAIN_ACTIVITY = "app/src/main/java/%s/MainActivity.kt"
    const val WORKFLOW = ".github/workflows/coder-build.yml"

    fun files(name: String, appId: String, idea: String): List<File> {
        val pkg = appId
        val mainPath = MAIN_ACTIVITY.format(Slugs.sourcePath(appId))
        return listOf(
            File("settings.gradle.kts", settings(name)),
            File("build.gradle.kts", rootBuild()),
            File("gradle.properties", GRADLE_PROPERTIES),
            File("gradle/wrapper/gradle-wrapper.properties", WRAPPER_PROPERTIES),
            File(".gitignore", GITIGNORE),
            File("app/build.gradle.kts", appBuild(pkg)),
            File("app/src/main/AndroidManifest.xml", manifestAt()),
            File("app/src/main/res/values/strings.xml", strings(name)),
            File("app/src/main/res/values/themes.xml", THEMES),
            File("app/src/main/res/drawable/ic_launcher.xml", LAUNCHER),
            File("$mainPath", mainActivity(pkg, name, idea)),
            File(WORKFLOW, workflow()),
            File("README.md", readme(name, idea)),
        )
    }

    /** Files copied byte for byte from the app's assets (the Gradle wrapper). */
    val binaryAssets = mapOf(
        "gradle/wrapper/gradle-wrapper.jar" to "coder/gradle-wrapper.jar",
        "gradlew" to "coder/gradlew",
    )

    private fun settings(name: String) = """
        pluginManagement {
            repositories {
                google()
                mavenCentral()
                gradlePluginPortal()
            }
        }
        dependencyResolutionManagement {
            repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
            repositories {
                google()
                mavenCentral()
            }
        }
        rootProject.name = ${'"'}${name.replace('"', ' ')}${'"'}
        include(":app")
    """.trimIndent() + "\n"

    private fun rootBuild() = """
        plugins {
            id("com.android.application") version "8.13.2" apply false
            id("org.jetbrains.kotlin.android") version "2.3.20" apply false
            id("org.jetbrains.kotlin.plugin.compose") version "2.3.20" apply false
        }
    """.trimIndent() + "\n"

    private fun appBuild(pkg: String) = """
        import org.jetbrains.kotlin.gradle.dsl.JvmTarget

        plugins {
            id("com.android.application")
            id("org.jetbrains.kotlin.android")
            id("org.jetbrains.kotlin.plugin.compose")
        }

        // Same keystore as VoicePad Coder when CI or the Mac provides one, so
        // rebuilding this app installs over the previous version.
        val keystorePath: String? = System.getenv("VP_KEYSTORE_PATH")

        android {
            namespace = "$pkg"
            compileSdk = 36

            defaultConfig {
                applicationId = "$pkg"
                minSdk = 26
                targetSdk = 36
                versionCode = (System.getenv("VP_VERSION_CODE") ?: (System.currentTimeMillis() / 60000).toString()).toInt()
                versionName = System.getenv("VP_VERSION_NAME") ?: "1.0"
            }

            signingConfigs {
                if (keystorePath != null) {
                    create("release") {
                        storeFile = file(keystorePath)
                        storePassword = System.getenv("VP_KEYSTORE_PASSWORD")
                        keyAlias = System.getenv("VP_KEY_ALIAS")
                        keyPassword = System.getenv("VP_KEY_PASSWORD")
                    }
                }
            }

            buildTypes {
                release {
                    isMinifyEnabled = false
                    signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
                }
            }

            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }

            buildFeatures { compose = true }
        }

        kotlin {
            compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        }

        dependencies {
            implementation(platform("androidx.compose:compose-bom:2025.12.01"))
            implementation("androidx.compose.ui:ui")
            implementation("androidx.compose.material3:material3")
            implementation("androidx.compose.material:material-icons-extended")
            implementation("androidx.activity:activity-compose:1.12.4")
            implementation("androidx.core:core-ktx:1.18.0")
        }
    """.trimIndent() + "\n"

    private fun manifestAt() = """
        <?xml version="1.0" encoding="utf-8"?>
        <manifest xmlns:android="http://schemas.android.com/apk/res/android">
            <application
                android:allowBackup="true"
                android:icon="@drawable/ic_launcher"
                android:label="@string/app_name"
                android:supportsRtl="true"
                android:theme="@style/Theme.Vibed">
                <activity
                    android:name=".MainActivity"
                    android:exported="true"
                    android:windowSoftInputMode="adjustResize">
                    <intent-filter>
                        <action android:name="android.intent.action.MAIN" />
                        <category android:name="android.intent.category.LAUNCHER" />
                    </intent-filter>
                </activity>
            </application>
        </manifest>
    """.trimIndent() + "\n"

    private fun strings(name: String) = """
        <?xml version="1.0" encoding="utf-8"?>
        <resources>
            <string name="app_name">${escapeXml(name)}</string>
        </resources>
    """.trimIndent() + "\n"

    private val THEMES = """<?xml version="1.0" encoding="utf-8"?>
        <resources>
            <style name="Theme.Vibed" parent="android:Theme.Material.NoActionBar">
                <item name="android:statusBarColor">@android:color/transparent</item>
                <item name="android:navigationBarColor">@android:color/transparent</item>
            </style>
        </resources>
    """.trimIndent()

    private val LAUNCHER = """<vector xmlns:android="http://schemas.android.com/apk/res/android"
        android:width="108dp"
        android:height="108dp"
        android:viewportWidth="108"
        android:viewportHeight="108">
        <path
            android:fillColor="#1E6FFF"
            android:pathData="M0,0h108v108h-108z" />
        <path
            android:fillColor="#FFFFFF"
            android:pathData="M54,26L86,44L54,62L22,44Z" />
        <path
            android:fillColor="#FFFFFF"
            android:pathData="M32,54L54,66L76,54L76,70L54,82L32,70Z" />
    </vector>
    """.trimIndent()

    private fun mainActivity(pkg: String, name: String, idea: String) = """
        package $pkg

        import android.os.Bundle
        import androidx.activity.ComponentActivity
        import androidx.activity.compose.setContent
        import androidx.activity.enableEdgeToEdge
        import androidx.compose.foundation.layout.Arrangement
        import androidx.compose.foundation.layout.Column
        import androidx.compose.foundation.layout.fillMaxSize
        import androidx.compose.foundation.layout.padding
        import androidx.compose.foundation.layout.Spacer
        import androidx.compose.foundation.layout.height
        import androidx.compose.material3.MaterialTheme
        import androidx.compose.material3.Scaffold
        import androidx.compose.material3.Surface
        import androidx.compose.material3.Text
        import androidx.compose.runtime.Composable
        import androidx.compose.ui.Alignment
        import androidx.compose.ui.Modifier
        import androidx.compose.ui.unit.dp

        /**
         * ${name.take(120)}
         *
         * Idea: ${idea.take(300)}
         */
        class MainActivity : ComponentActivity() {
            override fun onCreate(savedInstanceState: Bundle?) {
                super.onCreate(savedInstanceState)
                enableEdgeToEdge()
                setContent {
                    MaterialTheme {
                        Surface(Modifier.fillMaxSize()) { App() }
                    }
                }
            }
        }

        @Composable
        fun App() {
            Scaffold { insets ->
                Column(
                    Modifier.fillMaxSize().padding(insets).padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("${escapeKotlin(name)}", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "This is the starting screen. VoicePad Coder's agent replaces it.",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
    """.trimIndent() + "\n"

    private fun readme(name: String, idea: String) = """
        # $name

        Vibed with VoicePad Coder.

        > ${idea.lines().joinToString("\n> ")}

        Build it here:

        ```sh
        ./gradlew assembleRelease
        ```

        or let GitHub Actions do it: run the **Build app** workflow (Actions →
        Build app → Run workflow). Both use the same signing key, so a new build
        installs over the last one.
    """.trimIndent() + "\n"

    /**
     * CI: builds this app and uploads the APK as an artifact, signed with the
     * same repo secrets VoicePad Coder uses (ANDROID_KEYSTORE_*), so reflashing
     * a build never asks for an uninstall. Without them it falls back to a
     * debug key and says so.
     */
    private fun workflow(): String {
        val d = "$"
        return """
            name: Build app

            on:
              push:
                branches: [main]
              workflow_dispatch:
                inputs:
                  versionCode:
                    description: Version code for the APK
                    required: false

            jobs:
              build:
                runs-on: ubuntu-latest
                steps:
                  - uses: actions/checkout@v5

                  - uses: actions/setup-java@v5
                    with:
                      distribution: temurin
                      java-version: "17"

                  - uses: gradle/actions/setup-gradle@v4

                  - name: Version
                    shell: bash
                    run: |
                      code="${d}{{ inputs.versionCode }}"
                      if [ -z "${d}code" ]; then code=${d}(( ${d}(date +%s) / 60 )); fi
                      echo "VP_VERSION_CODE=${d}code" >> "${d}GITHUB_ENV"
                      echo "VP_VERSION_NAME=${d}{{ github.run_number }}.${d}code" >> "${d}GITHUB_ENV"

                  - name: Signing key
                    shell: bash
                    env:
                      KEYSTORE_BASE64: ${d}{{ secrets.ANDROID_KEYSTORE_BASE64 }}
                      KEYSTORE_PASSWORD: ${d}{{ secrets.ANDROID_KEYSTORE_PASSWORD }}
                      KEY_ALIAS: ${d}{{ secrets.ANDROID_KEY_ALIAS }}
                      KEY_PASSWORD: ${d}{{ secrets.ANDROID_KEY_PASSWORD }}
                    run: |
                      if [ -z "${d}KEYSTORE_BASE64" ]; then
                        echo "::warning::No signing key in this repo: the APK is debug-signed and won't install over a release build."
                        exit 0
                      fi
                      echo "${d}KEYSTORE_BASE64" | base64 --decode > "${d}RUNNER_TEMP/signing.jks"
                      {
                        echo "VP_KEYSTORE_PATH=${d}RUNNER_TEMP/signing.jks"
                        echo "VP_KEYSTORE_PASSWORD=${d}KEYSTORE_PASSWORD"
                        echo "VP_KEY_ALIAS=${d}KEY_ALIAS"
                        echo "VP_KEY_PASSWORD=${d}KEY_PASSWORD"
                      } >> "${d}GITHUB_ENV"

                  - name: Build
                    run: ./gradlew assembleRelease --no-daemon

                  - uses: actions/upload-artifact@v5
                    with:
                      name: apk
                      path: app/build/outputs/apk/release/app-release.apk
        """.trimIndent() + "\n"
    }

    private val GRADLE_PROPERTIES = """org.gradle.jvmargs=-Xmx2g -Dfile.encoding=UTF-8
        android.useAndroidX=true
        kotlin.code.style=official
    """.trimIndent()

    private val WRAPPER_PROPERTIES = """distributionBase=GRADLE_USER_HOME
        distributionPath=wrapper/dists
        distributionUrl=https\://services.gradle.org/distributions/gradle-8.14.3-bin.zip
        networkTimeout=10000
        validateDistributionUrl=true
        zipStoreBase=GRADLE_USER_HOME
        zipStorePath=wrapper/dists
    """.trimIndent()

    private val GITIGNORE = """.gradle/
        build/
        local.properties
        *.iml
        .idea/
        .DS_Store
    """.trimIndent()

    private fun escapeXml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun escapeKotlin(text: String) = text.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
}
