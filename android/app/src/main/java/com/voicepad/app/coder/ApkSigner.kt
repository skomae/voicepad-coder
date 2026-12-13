package com.voicepad.app.coder

import com.android.apksig.ApkSigner as ApksigSigner
import com.android.apksig.KeyConfig
import com.android.apksig.apk.ApkSigningBlockNotFoundException
import com.android.apksig.apk.ApkUtils
import com.android.apksig.util.DataSinks
import com.android.apksig.util.DataSources
import java.nio.ByteBuffer
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.zip.ZipInputStream

/**
 * Signs an unsigned APK the way `apksigner sign` does, in process.
 *
 * `com.android.tools.build:apksig` is the library behind apksigner and behind
 * AGP's own signing step: plain Java, no native code. CI hands us an unsigned
 * release APK and this turns it into something PackageInstaller accepts, signed
 * with the phone's key ([CoderKeystore]).
 *
 * v1 (JAR signing) is off: minSdk is 26, so every device that can run these
 * apps verifies with APK Signature Scheme v2/v3.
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

    fun sign(unsigned: ByteArray, keystore: CoderKeystore): ByteArray =
        sign(unsigned, keystore.privateKey, keystore.certificateChain)

    fun sign(unsigned: ByteArray, privateKey: PrivateKey, certificateChain: List<X509Certificate>): ByteArray {
        require(certificateChain.isNotEmpty()) { "Signing needs at least one certificate." }
        val signer = ApksigSigner.SignerConfig.Builder(
            "voicepad-coder",
            KeyConfig.Jca(privateKey),
            certificateChain,
        ).build()
        val output = DataSinks.newInMemoryDataSink(unsigned.size + 64 * 1024)
        ApksigSigner.Builder(listOf(signer))
            .setInputApk(DataSources.asDataSource(ByteBuffer.wrap(unsigned)))
            .setOutputApk(output)
            .setMinSdkVersion(MIN_SDK)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
        val signed = output.getByteBuffer(0, output.size().toInt())
        return ByteArray(signed.remaining()).also { signed.get(it) }
    }
}
