package com.voicepad.app.coder

import com.android.apksig.ApkSigner as ApksigSigner
import com.android.apksig.KeyConfig
import com.android.apksig.util.DataSinks
import com.android.apksig.util.DataSources
import java.nio.ByteBuffer
import java.security.PrivateKey
import java.security.cert.X509Certificate

/**
 * Test-only signing, the way CI's `apksigner sign` does it with the same
 * PKCS12 key: proves the key [CoderKeystore] hands to CI makes valid
 * signatures, and makes signed fixtures for [ApkSigner.isSigned].
 */
object TestApkSigner {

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
            .setMinSdkVersion(ApkSigner.MIN_SDK)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
        val signed = output.getByteBuffer(0, output.size().toInt())
        return ByteArray(signed.remaining()).also { signed.get(it) }
    }
}
