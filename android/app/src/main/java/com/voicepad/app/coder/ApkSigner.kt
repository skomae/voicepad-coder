package com.voicepad.app.coder

import com.android.apksig.apk.ApkSigningBlockNotFoundException
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSources
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream

/**
 * Reads APK signatures. The phone no longer signs anything: release APKs are
 * signed in CI (the project's Build app workflow, with the key from
 * [CoderKeystore.ciSecrets]) and installed exactly as built. This only tells a
 * signed APK from an unsigned one, so an unsigned build is refused up front.
 */
object ApkSigner {

    /** The oldest platform the generated apps support; see ProjectTemplate. */
    const val MIN_SDK = 26

    /**
     * True when [apk] already carries a signature: an APK Signing Block (v2/v3)
     * or v1 JAR signature files. A signed APK — anything from a GitHub release
     * pipeline — is installed exactly as built and never re-signed here, so it
     * updates the app that pipeline installed instead of clashing with its key.
     */
    fun isSigned(apk: ByteArray): Boolean {
        val hasBlock = try {
            ApkUtils.findApkSigningBlock(DataSources.asDataSource(ByteBuffer.wrap(apk)))
            true
        } catch (_: ApkSigningBlockNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
        if (hasBlock) return true
        return runCatching {
            ZipInputStream(apk.inputStream()).use { zip ->
                generateSequence { zip.nextEntry }.any { e ->
                    val n = e.name.uppercase()
                    n.startsWith("META-INF/") && (n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))
                }
            }
        }.getOrDefault(false)
    }
}
