package com.voicepad.app.coder

/**
 * The skeleton of every vibed app: a one-module Jetpack Compose project. Gradle
 * builds it unsigned; the release workflow signs it in CI with the one key every
 * generated app shares (an Actions secret VoicePad Coder sets), so builds of the
 * same app replace each other instead of piling up. The phone never signs.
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

        // Unsigned here on purpose: the release workflow signs the APK with the
        // shared VoicePad Coder key from the repo's Actions secrets, so every
        // build of this app updates the last one in place.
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

            buildTypes {
                release {
                    isMinifyEnabled = false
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

        That gives an unsigned `app-release-unsigned.apk`. The installable build
        comes from GitHub Actions: the **Build app** workflow signs it with the
        VoicePad Coder key (repo secrets `VPC_KEYSTORE_B64` and
        `VPC_KEYSTORE_PASSWORD`, set by the app) and publishes it as a release,
        so a new build installs over the last one.
    """.trimIndent() + "\n"

    /**
     * CI: builds this app, signs the release APK with the shared VoicePad Coder
     * key (Actions secrets the app sets before each build), uploads it as an
     * artifact and publishes it as a GitHub release. VoicePad Coder installs
     * that APK exactly as built.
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

            permissions:
              contents: write
              pull-requests: read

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

                  - name: Build
                    run: ./gradlew assembleRelease --no-daemon

                  - name: Sign
                    shell: bash
                    env:
                      VPC_KEYSTORE_B64: ${d}{{ secrets.VPC_KEYSTORE_B64 }}
                      VPC_KEYSTORE_PASSWORD: ${d}{{ secrets.VPC_KEYSTORE_PASSWORD }}
                    run: |
                      if [ -z "${d}VPC_KEYSTORE_B64" ] || [ -z "${d}VPC_KEYSTORE_PASSWORD" ]; then
                        echo "::error::No signing key. Build once from VoicePad Coder: it sets the VPC_KEYSTORE_B64 and VPC_KEYSTORE_PASSWORD secrets."
                        exit 1
                      fi
                      ks="${d}RUNNER_TEMP/coder.p12"
                      echo "${d}VPC_KEYSTORE_B64" | base64 -d > "${d}ks"
                      bt=${d}(ls -d "${d}ANDROID_HOME"/build-tools/* | sort -V | tail -1)
                      "${d}bt/apksigner" sign --ks "${d}ks" --ks-type PKCS12 --ks-key-alias ${CoderKeystore.KEY_ALIAS} \
                        --ks-pass env:VPC_KEYSTORE_PASSWORD --key-pass env:VPC_KEYSTORE_PASSWORD \
                        --min-sdk-version 26 --v1-signing-enabled false \
                        --out app-release.apk app/build/outputs/apk/release/app-release-unsigned.apk
                      rm -f "${d}ks"
                      "${d}bt/apksigner" verify app-release.apk

                  - uses: actions/upload-artifact@v5
                    with:
                      name: apk
                      path: app-release.apk

                  - name: Release
                    shell: bash
                    env:
                      GH_TOKEN: ${d}{{ github.token }}
                    run: |
                      # Point the release back at the commit and the PR(s) it came from.
                      base="${d}GITHUB_SERVER_URL/${d}GITHUB_REPOSITORY"
                      notes="Commit: ${d}base/commit/${d}GITHUB_SHA"
                      prs=${d}(gh api "repos/${d}GITHUB_REPOSITORY/commits/${d}GITHUB_SHA/pulls" --jq '.[].number' 2>/dev/null || true)
                      for n in ${d}prs; do notes="${d}notes"${d}'\n'"Pull request: ${d}base/pull/${d}n"; done
                      notes="${d}notes"${d}'\n'"Build: ${d}base/actions/runs/${d}GITHUB_RUN_ID (signed by the Build app workflow)"
                      gh release create "v${d}VP_VERSION_NAME" app-release.apk \
                        --target "${d}GITHUB_SHA" \
                        --title "Build ${d}VP_VERSION_NAME" \
                        --notes "${d}notes"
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
