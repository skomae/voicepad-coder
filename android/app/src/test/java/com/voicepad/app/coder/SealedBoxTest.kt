package com.voicepad.app.coder

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * SealedBox against libsodium: the vectors below were made with PyNaCl
 * (SealedBox(pk).encrypt), and opening them here with the same primitives
 * proves X25519, HSalsa20/XSalsa20, Poly1305 and BLAKE2b match libsodium.
 */
class SealedBoxTest {

    private val sk = hex("899012da3a191f861f1e240c3e8c468356d5534f12fcb8f0c43d20d1e891e6e4")
    private val pk = hex("1391373e601b37584a2b25e315e838a022a0c78850a6febf53ad935dc8168776")
    private val pynaclBox = hex(
        "92096b5634cba678a4b3165d6a595fc31fb316325ac04d38a892e794cd7c6a13715b5df6bfd93c1a87b639a1dc1b0e29" +
            "c8f167df3696139ce40f929174b20fabde99ac6564df38cfc4bd271af486f7820f5a17a06d03c74bbf683ebe9bdf3e54" +
            "b7c5254a14527c5a6534850e14bea5d7828ecfe715486a185b90fc8114f3a62808f651cba7f1be7407d1eacb6c717122" +
            "f2a53bb82959dd69affacaad45333c84211c0358a15c956ea6d4eff37c4823f4a98f76c65d0b8b"
    )
    private val message = ("hello secret " + "\u0000").toByteArray() + byteArrayOf(0xFF.toByte())

    @Test fun publicKeyMatchesLibsodium() {
        assertArrayEquals(pk, SealedBox.X25519.publicKey(sk))
    }

    @Test fun blake2bMatchesReference() {
        // hashlib.blake2b(b"a" * 300, digest_size=24)
        assertEquals(
            "ebc97fd5d4e71f2fe40a3c939e7b1c8105cf3398f31a61d1",
            hexOf(SealedBox.Blake2b.hash(ByteArray(300) { 'a'.code.toByte() }, 24)),
        )
    }

    @Test fun opensABoxSealedByPyNaCl() {
        val expected = ByteArray(0).let { var m = it; repeat(9) { m += message }; m }
        assertArrayEquals(expected, open(pynaclBox))
    }

    @Test fun sealThenOpenRoundTrips() {
        val secret = "a keystore, base64".toByteArray()
        val sealed = SealedBox.seal(secret, pk)
        assertEquals(32 + 16 + secret.size, sealed.size)
        assertArrayEquals(secret, open(sealed))
    }

    /** crypto_box_seal_open, built from the same primitives. */
    private fun open(sealed: ByteArray): ByteArray {
        val epk = sealed.copyOfRange(0, 32)
        val nonce = SealedBox.Blake2b.hash(epk + pk, 24)
        val key = SealedBox.Salsa.hsalsa20(SealedBox.X25519.scalarMult(sk, epk), ByteArray(16))
        val tag = sealed.copyOfRange(32, 48)
        val cipher = sealed.copyOfRange(48, sealed.size)
        val stream = SealedBox.Salsa.xsalsa20(key, nonce, 32 + cipher.size)
        assertArrayEquals("bad MAC", tag, SealedBox.Poly1305.mac(stream.copyOfRange(0, 32), cipher))
        return ByteArray(cipher.size) { (cipher[it].toInt() xor stream[32 + it].toInt()).toByte() }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
