package com.voicepad.app.coder

import com.android.apksig.ApkVerifier
import com.android.apksig.util.DataSources
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.security.SecureRandom

/**
 * The signing path, without a phone: the same [CoderKeystore] and [ApkSigner]
 * code the app runs, checked with apksig's verifier and, when an unsigned APK
 * exists, with apksigner itself.
 *
 * This is the part that has to survive Android's runtime (apksig is a plain
 * Java library, but "plain Java" and "runs on ART" are not the same claim), so
 * the on-device run in the app installs a real APK; this test proves the
 * signature it produces is well formed.
 */
class ApkSignerTest {

    @Test fun keystoreIsCreatedOnceAndReused() {
        val dir = File("build/test-keystore").apply { deleteRecursively() }
        val password = randomPassword()

        val first = CoderKeystore.open(dir, password)
        val second = CoderKeystore.open(dir, password)

        assertTrue(File(dir, "coder-signing.p12").isFile)
        assertArrayEquals(first.privateKey.encoded, second.privateKey.encoded)
        assertArrayEquals(first.certificate.encoded, second.certificate.encoded)
        assertTrue(first.certificate.subjectX500Principal.name.contains("CN=VoicePad Coder Apps"))
        // 10000 days, within a day of what we asked for.
        val days = (first.certificate.notAfter.time - first.certificate.notBefore.time) / 86_400_000L
        assertTrue("validity was $days days", days in 9_999..10_001)
        assertEquals("RSA", first.certificate.publicKey.algorithm)
        assertEquals(2048, (first.certificate.publicKey as java.security.interfaces.RSAPublicKey).modulus.bitLength())
    }

    @Test fun tellsSignedFromUnsigned() {
        val keystore = CoderKeystore.open(File("build/test-keystore-detect"), "test-password")
        val unsigned = TestApk.bytes()

        // A release-pipeline APK arrives signed and must be installed as built.
        assertTrue(!ApkSigner.isSigned(unsigned))
        assertTrue(ApkSigner.isSigned(TestApkSigner.sign(unsigned, keystore)))
        assertTrue(!ApkSigner.isSigned(ByteArray(0)))
    }

    @Test fun signedApkVerifiesWithItsCertificate() {
        val keystore = CoderKeystore.open(File("build/test-keystore-sign"), "test-password")
        val unsigned = TestApk.bytes()

        val signed = TestApkSigner.sign(unsigned, keystore)

        assertTrue(signed.size > unsigned.size)
        val result = ApkVerifier.Builder(DataSources.asDataSource(ByteBuffer.wrap(signed)))
            .setMinCheckedPlatformVersion(ApkSigner.MIN_SDK)
            .build()
            .verify()
        assertEquals("verify errors: ${result.allErrors}", true, result.isVerified)
        assertTrue(result.isVerifiedUsingV2Scheme)
        assertArrayEquals(keystore.certificate.encoded, result.signerCertificates.first().encoded)
        // The unsigned input stayed unsigned: nothing is signed in place.
        assertTrue(
            !ApkVerifier.Builder(DataSources.asDataSource(ByteBuffer.wrap(unsigned))).build().verify().isVerified
        )
    }

    /**
     * Signs a real APK when one is around — the template emitted by
     * ProjectTemplateEmitTest and built with `./gradlew assembleRelease` — and
     * checks it with the SDK's apksigner, which is the Mac-side proof that what
     * the phone produces is installable.
     */
    @Test fun signsTheEmittedUnsignedApk() {
        val candidates = listOf(
            System.getProperty("vp.unsignedApk"),
            "build/coder-template/notes-demo/app/build/outputs/apk/release/app-release-unsigned.apk",
        ).filterNotNull().map(::File).firstOrNull { it.isFile }
        assumeTrue("no unsigned release APK to sign yet", candidates != null)
        val unsigned = candidates!!

        val keystore = CoderKeystore.open(File("build/test-keystore-real"), "test-password")
        val signed = File("build/signed-notes-demo.apk")
        signed.writeBytes(TestApkSigner.sign(unsigned.readBytes(), keystore))

        val verifier = ApkVerifier.Builder(signed).setMinCheckedPlatformVersion(ApkSigner.MIN_SDK).build().verify()
        assertEquals("verify errors: ${verifier.allErrors}", true, verifier.isVerified)
        println("signed ${unsigned.length()} → ${signed.length()} bytes, cert ${keystore.fingerprint}")

        val apksigner = apksigner()
        assumeTrue("apksigner not found under \$ANDROID_HOME or local.properties", apksigner != null)
        val process = ProcessBuilder(
            apksigner!!.absolutePath, "verify", "--verbose", "--print-certs", signed.absolutePath,
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        println(output)
        assertEquals("apksigner said:\n$output", 0, exit)
        assertTrue(
            "apksigner didn't report our certificate (${keystore.fingerprint}):\n$output",
            output.replace(":", "").lowercase().contains(keystore.fingerprint),
        )
    }

    private fun apksigner(): File? {
        val home = System.getenv("ANDROID_HOME") ?: System.getenv("ANDROID_SDK_ROOT")
            ?: File("../local.properties").takeIf { it.isFile }?.readLines()
                ?.firstOrNull { it.startsWith("sdk.dir=") }?.substringAfter("=")
        val sdk = home?.let(::File) ?: return null
        return sdk.resolve("build-tools").listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.name }
            ?.map { File(it, "apksigner") }
            ?.firstOrNull { it.canExecute() }
    }

    private fun randomPassword(): String =
        ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
}
