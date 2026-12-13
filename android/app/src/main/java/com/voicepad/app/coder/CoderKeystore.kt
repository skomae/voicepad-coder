package com.voicepad.app.coder

import android.content.Context
import android.util.Log
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * The one key every app VoicePad Coder builds is signed with.
 *
 * The key is made on the phone and handed to each project's GitHub repo as
 * Actions secrets ([ciSecrets]); the release workflow signs with it. The phone
 * no longer signs APKs itself: it installs what the release pipeline built.
 * Keeping the same key is what lets each new build update the app in place —
 * Android compares the certificate, not who built the APK.
 *
 * The key is a plain RSA key pair in a PKCS12 file under `filesDir/keys`, so it
 * survives app updates. The private key has to stay extractable (apksig signs in
 * process), which rules out AndroidKeyStore.
 *
 * Pure `java.security` on purpose: a JVM unit test can create the same keystore
 * and sign with it, which is how the signing path is tested off-device.
 */
class CoderKeystore private constructor(
    val privateKey: PrivateKey,
    val certificateChain: List<X509Certificate>,
) {

    val certificate: X509Certificate get() = certificateChain.first()

    /** SHA-256 of the certificate, hex. The identity of "our" signing key. */
    val fingerprint: String =
        MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "CoderKeystore"
        private const val ALIAS = "coder"
        private const val FILE_NAME = "coder-signing.p12"
        private const val SUBJECT = "CN=VoicePad Coder Apps"
        private const val VALIDITY_DAYS = 10_000L
        private const val PREFS = "coder_keystore"
        private const val PREF_PASSWORD = "password"

        const val KEY_DIR = "keys"

        @Volatile private var cached: CoderKeystore? = null

        /** The phone's key, created on first use. */
        fun forApp(context: Context): CoderKeystore = cached ?: synchronized(this) {
            cached ?: open(File(context.filesDir, KEY_DIR), password(context)).also {
                cached = it
                Log.i(TAG, "signing key ready, SHA-256 ${it.fingerprint}")
            }
        }

        /** Names of the Actions secrets the build workflow signs with. */
        const val SECRET_KEYSTORE = "VPC_KEYSTORE_B64"
        const val SECRET_PASSWORD = "VPC_KEYSTORE_PASSWORD"
        const val KEY_ALIAS = ALIAS

        /**
         * The phone's key as Actions secrets, so CI signs release APKs with the
         * same key every earlier install used: the PKCS12 file (base64) and its
         * password. The phone itself no longer signs anything.
         */
        fun ciSecrets(context: Context): Map<String, String> {
            forApp(context) // creates the key on first use
            val file = File(File(context.filesDir, KEY_DIR), FILE_NAME)
            return mapOf(
                SECRET_KEYSTORE to java.util.Base64.getEncoder().encodeToString(file.readBytes()),
                SECRET_PASSWORD to password(context),
            )
        }

        /** Opens (or creates) the keystore in [directory], for tests and the app. */
        fun open(directory: File, password: String): CoderKeystore =
            synchronized(this) { loadOrCreate(directory, password) }

        private fun password(context: Context): String {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.getString(PREF_PASSWORD, null)?.let { return it }
            val random = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val generated = random.joinToString("") { "%02x".format(it) }
            // commit, not apply: the keystore is written right after this, and a
            // lost password would orphan the key (and with it every install).
            check(prefs.edit().putString(PREF_PASSWORD, generated).commit()) {
                "Could not save the signing key's password."
            }
            return generated
        }

        private fun loadOrCreate(directory: File, password: String): CoderKeystore {
            val file = File(directory, FILE_NAME)
            val store = KeyStore.getInstance("PKCS12")
            if (file.isFile) {
                try {
                    file.inputStream().use { store.load(it, password.toCharArray()) }
                    return read(store, password)
                } catch (e: Exception) {
                    // A key we cannot open is worse than none: signing with a
                    // fresh key would install over nothing and look like success.
                    Log.e(TAG, "Stored signing key can't be opened", e)
                    throw IllegalStateException("The signing key at ${file.path} can't be opened: ${e.message}", e)
                }
            }
            directory.mkdirs()
            val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048, SecureRandom()) }.generateKeyPair()
            val certificate = SelfSigned.create(pair, SUBJECT, VALIDITY_DAYS)
            store.load(null, null)
            store.setKeyEntry(ALIAS, pair.private, password.toCharArray(), arrayOf(certificate))
            val temporary = File(directory, "$FILE_NAME.tmp")
            temporary.outputStream().use { store.store(it, password.toCharArray()) }
            check(temporary.renameTo(file)) { "Could not write the signing key to ${file.path}." }
            Log.i(TAG, "created signing key at ${file.path}, subject ${certificate.subjectX500Principal}")
            return CoderKeystore(pair.private, listOf(certificate))
        }

        private fun read(store: KeyStore, password: String): CoderKeystore {
            val key = store.getKey(ALIAS, password.toCharArray()) as? PrivateKey
                ?: error("The signing key has no private key under alias $ALIAS.")
            val certificate = store.getCertificate(ALIAS) as? X509Certificate
                ?: error("The signing key has no certificate under alias $ALIAS.")
            return CoderKeystore(key, listOf(certificate))
        }
    }
}

/**
 * A self-signed X.509 v3 certificate around [pair]'s public key, encoded by hand.
 *
 * Android has no public API for this (AndroidKeyStore would keep the private key
 * inside the keystore, which apksig can't use) and BouncyCastle is ~4 MB for the
 * 60 lines below. The certificate is only a container for the public key: what
 * Android compares across updates is the key, not the certificate's fields.
 */
private object SelfSigned {

    private const val SHA256_WITH_RSA = "1.2.840.113549.1.1.11"

    fun create(pair: KeyPair, subject: String, days: Long): X509Certificate {
        val algorithm = Der.sequence(Der.oid(SHA256_WITH_RSA), Der.nullValue())
        val name = Der.sequence(Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.utf8(subject.removePrefix("CN=")))))
        val notBefore = Date(System.currentTimeMillis() - 24 * 60 * 60 * 1000L)
        val notAfter = Date(notBefore.time + days * 24 * 60 * 60 * 1000L)
        val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)

        // v3, CA:false, keyUsage digitalSignature — the minimum a signer needs.
        val extensions = Der.explicit(
            0xA3,
            Der.sequence(
                Der.sequence(Der.oid("2.5.29.19"), Der.bool(true), Der.octetString(Der.sequence())),
                Der.sequence(
                    Der.oid("2.5.29.15"),
                    Der.bool(true),
                    Der.octetString(Der.bitString(byteArrayOf(0x80.toByte()), 7)),
                ),
            ),
        )
        val tbs = Der.sequence(
            Der.explicit(0xA0, Der.integer(BigInteger.valueOf(2))),
            Der.integer(serial),
            algorithm,
            name,
            Der.sequence(Der.time(notBefore), Der.time(notAfter)),
            name,
            pair.public.encoded,
            extensions,
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(tbs)
            sign()
        }
        val encoded = Der.sequence(tbs, algorithm, Der.bitString(signature, 0))
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(encoded)) as X509Certificate
        certificate.verify(pair.public)
        return certificate
    }
}

/** Just enough DER for the certificate above. */
private object Der {

    fun sequence(vararg items: ByteArray): ByteArray = tlv(0x30, concat(items))
    fun set(vararg items: ByteArray): ByteArray = tlv(0x31, concat(items))
    fun bool(value: Boolean): ByteArray = tlv(0x01, byteArrayOf(if (value) 0xFF.toByte() else 0x00))
    fun nullValue(): ByteArray = byteArrayOf(0x05, 0x00)
    fun utf8(text: String): ByteArray = tlv(0x0C, text.toByteArray(Charsets.UTF_8))
    fun octetString(bytes: ByteArray): ByteArray = tlv(0x04, bytes)
    fun integer(value: BigInteger): ByteArray = tlv(0x02, value.toByteArray())
    fun explicit(tag: Int, bytes: ByteArray): ByteArray = tlv(tag, bytes)

    fun bitString(bytes: ByteArray, unusedBits: Int): ByteArray =
        tlv(0x03, byteArrayOf(unusedBits.toByte()) + bytes)

    /** UTCTime through 2049, GeneralizedTime after (10000 days lands in 2054). */
    fun time(date: Date): ByteArray {
        val year = SimpleDateFormat("yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date).toInt()
        return if (year < 2050) {
            tlv(0x17, SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date).toByteArray())
        } else {
            tlv(0x18, SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(date).toByteArray())
        }
    }

    fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map(String::toLong)
        val out = ByteArrayOutputStream()
        out.write((parts[0] * 40 + parts[1]).toInt())
        for (part in parts.drop(2)) {
            var value = part
            val encoded = ArrayList<Int>()
            do {
                encoded.add(0, (value and 0x7F).toInt())
                value = value shr 7
            } while (value > 0)
            for (index in encoded.indices) {
                out.write(encoded[index] or (if (index < encoded.lastIndex) 0x80 else 0))
            }
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun concat(items: Array<out ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        items.forEach(out::write)
        return out.toByteArray()
    }

    private fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val length = content.size
        if (length < 0x80) {
            out.write(length)
        } else {
            var remaining = length
            val bytes = ArrayList<Int>()
            while (remaining > 0) {
                bytes.add(0, remaining and 0xFF)
                remaining = remaining shr 8
            }
            out.write(0x80 or bytes.size)
            bytes.forEach(out::write)
        }
        out.write(content)
        return out.toByteArray()
    }
}
