package com.voicepad.app.coder

import java.math.BigInteger
import java.security.SecureRandom

/**
 * libsodium's `crypto_box_seal`, which is what GitHub's secrets API expects:
 * an ephemeral X25519 key, nonce = BLAKE2b-192(epk || pk), XSalsa20-Poly1305.
 *
 * Written out by hand for the same reason the keystore's certificate is: one
 * small sealed box does not justify BouncyCastle or a native libsodium. Speed
 * is irrelevant (a few secrets per build), so the field maths is BigInteger.
 * Checked against PyNaCl's SealedBox in SealedBoxTest.
 */
object SealedBox {

    /** Seals [message] for [recipientPublicKey] (32 bytes, X25519). */
    fun seal(message: ByteArray, recipientPublicKey: ByteArray, random: SecureRandom = SecureRandom()): ByteArray {
        require(recipientPublicKey.size == 32) { "An X25519 public key is 32 bytes." }
        val ephemeralSecret = ByteArray(32).also(random::nextBytes)
        val ephemeralPublic = X25519.publicKey(ephemeralSecret)
        val nonce = Blake2b.hash(ephemeralPublic + recipientPublicKey, 24)
        val shared = X25519.scalarMult(ephemeralSecret, recipientPublicKey)
        val key = Salsa.hsalsa20(shared, ByteArray(16))
        return ephemeralPublic + secretbox(message, nonce, key)
    }

    /** XSalsa20-Poly1305: tag || ciphertext. */
    internal fun secretbox(message: ByteArray, nonce: ByteArray, key: ByteArray): ByteArray {
        val stream = Salsa.xsalsa20(key, nonce, 32 + message.size)
        val cipher = ByteArray(message.size) { (message[it].toInt() xor stream[32 + it].toInt()).toByte() }
        val tag = Poly1305.mac(stream.copyOfRange(0, 32), cipher)
        return tag + cipher
    }

    internal fun le(bytes: ByteArray): BigInteger = BigInteger(1, bytes.reversedArray())

    internal fun leBytes(value: BigInteger, size: Int): ByteArray {
        val out = ByteArray(size)
        var v = value
        for (i in 0 until size) {
            out[i] = v.toInt().toByte()
            v = v.shiftRight(8)
        }
        return out
    }

    internal object X25519 {
        private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
        private val A24 = BigInteger.valueOf(121665)
        private val BASE = ByteArray(32).also { it[0] = 9 }

        fun publicKey(secret: ByteArray): ByteArray = scalarMult(secret, BASE)

        fun scalarMult(scalar: ByteArray, point: ByteArray): ByteArray {
            val k = scalar.copyOf().also {
                it[0] = (it[0].toInt() and 248).toByte()
                it[31] = ((it[31].toInt() and 127) or 64).toByte()
            }
            val kInt = le(k)
            val u = le(point.copyOf().also { it[31] = (it[31].toInt() and 127).toByte() }).mod(P)
            var x2 = BigInteger.ONE
            var z2 = BigInteger.ZERO
            var x3 = u
            var z3 = BigInteger.ONE
            var swap = 0
            for (t in 254 downTo 0) {
                val bit = if (kInt.testBit(t)) 1 else 0
                swap = swap xor bit
                if (swap == 1) {
                    x2 = x3.also { x3 = x2 }
                    z2 = z3.also { z3 = z2 }
                }
                swap = bit
                val a = x2.add(z2).mod(P)
                val aa = a.multiply(a).mod(P)
                val b = x2.subtract(z2).mod(P)
                val bb = b.multiply(b).mod(P)
                val e = aa.subtract(bb).mod(P)
                val c = x3.add(z3).mod(P)
                val d = x3.subtract(z3).mod(P)
                val da = d.multiply(a).mod(P)
                val cb = c.multiply(b).mod(P)
                x3 = da.add(cb).pow(2).mod(P)
                z3 = u.multiply(da.subtract(cb).pow(2)).mod(P)
                x2 = aa.multiply(bb).mod(P)
                z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
            }
            if (swap == 1) {
                x2 = x3
                z2 = z3
            }
            return leBytes(x2.multiply(z2.modPow(P.subtract(BigInteger.valueOf(2)), P)).mod(P), 32)
        }
    }

    internal object Salsa {
        private val SIGMA = "expand 32-byte k".toByteArray(Charsets.US_ASCII)

        private fun word(b: ByteArray, o: Int): Int =
            (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
                ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

        private fun put(out: ByteArray, o: Int, w: Int) {
            out[o] = w.toByte(); out[o + 1] = (w ushr 8).toByte()
            out[o + 2] = (w ushr 16).toByte(); out[o + 3] = (w ushr 24).toByte()
        }

        private fun state(key: ByteArray, input16: ByteArray): IntArray {
            val s = IntArray(16)
            s[0] = word(SIGMA, 0); s[5] = word(SIGMA, 4); s[10] = word(SIGMA, 8); s[15] = word(SIGMA, 12)
            for (i in 0 until 4) {
                s[1 + i] = word(key, 4 * i)
                s[11 + i] = word(key, 16 + 4 * i)
                s[6 + i] = word(input16, 4 * i)
            }
            return s
        }

        private fun rounds(x: IntArray) {
            fun qr(a: Int, b: Int, c: Int, d: Int) {
                x[b] = x[b] xor Integer.rotateLeft(x[a] + x[d], 7)
                x[c] = x[c] xor Integer.rotateLeft(x[b] + x[a], 9)
                x[d] = x[d] xor Integer.rotateLeft(x[c] + x[b], 13)
                x[a] = x[a] xor Integer.rotateLeft(x[d] + x[c], 18)
            }
            repeat(10) {
                qr(0, 4, 8, 12); qr(5, 9, 13, 1); qr(10, 14, 2, 6); qr(15, 3, 7, 11)
                qr(0, 1, 2, 3); qr(5, 6, 7, 4); qr(10, 11, 8, 9); qr(15, 12, 13, 14)
            }
        }

        fun hsalsa20(key: ByteArray, input16: ByteArray): ByteArray {
            val x = state(key, input16)
            rounds(x)
            val out = ByteArray(32)
            intArrayOf(0, 5, 10, 15, 6, 7, 8, 9).forEachIndexed { i, w -> put(out, 4 * i, x[w]) }
            return out
        }

        fun xsalsa20(key: ByteArray, nonce24: ByteArray, length: Int): ByteArray {
            val subkey = hsalsa20(key, nonce24.copyOfRange(0, 16))
            val out = ByteArray(length)
            var counter = 0L
            var offset = 0
            while (offset < length) {
                val input = ByteArray(16)
                System.arraycopy(nonce24, 16, input, 0, 8)
                for (i in 0 until 8) input[8 + i] = (counter ushr (8 * i)).toByte()
                val s = state(subkey, input)
                val x = s.copyOf()
                rounds(x)
                val block = ByteArray(64)
                for (i in 0 until 16) put(block, 4 * i, x[i] + s[i])
                val n = minOf(64, length - offset)
                System.arraycopy(block, 0, out, offset, n)
                offset += n
                counter++
            }
            return out
        }
    }

    internal object Poly1305 {
        private val P = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5))
        private val CLAMP = BigInteger("0ffffffc0ffffffc0ffffffc0fffffff", 16)
        private val MASK128 = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)

        fun mac(key: ByteArray, message: ByteArray): ByteArray {
            val r = le(key.copyOfRange(0, 16)).and(CLAMP)
            val s = le(key.copyOfRange(16, 32))
            var acc = BigInteger.ZERO
            var i = 0
            while (i < message.size) {
                val end = minOf(i + 16, message.size)
                val n = le(message.copyOfRange(i, end) + byteArrayOf(1))
                acc = acc.add(n).multiply(r).mod(P)
                i = end
            }
            return leBytes(acc.add(s).and(MASK128), 16)
        }
    }

    internal object Blake2b {
        private val IV = longArrayOf(
            0x6a09e667f3bcc908UL.toLong(), 0xbb67ae8584caa73bUL.toLong(), 0x3c6ef372fe94f82bUL.toLong(), 0xa54ff53a5f1d36f1UL.toLong(),
            0x510e527fade682d1UL.toLong(), 0x9b05688c2b3e6c1fUL.toLong(), 0x1f83d9abfb41bd6bUL.toLong(), 0x5be0cd19137e2179UL.toLong(),
        )
        private val SIGMA = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
            intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
            intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
            intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
            intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
            intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
            intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
            intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
        )

        fun hash(input: ByteArray, outLen: Int): ByteArray {
            val h = IV.copyOf()
            h[0] = h[0] xor (0x01010000L or outLen.toLong())
            var t = 0L
            var offset = 0
            // Every full block but the last is compressed with f = false.
            while (input.size - offset > 128) {
                t += 128
                compress(h, input.copyOfRange(offset, offset + 128), t, false)
                offset += 128
            }
            val last = input.copyOfRange(offset, input.size)
            t += last.size
            compress(h, last.copyOf(128), t, true)
            val out = ByteArray(64)
            for (i in 0 until 8) for (j in 0 until 8) out[8 * i + j] = (h[i] ushr (8 * j)).toByte()
            return out.copyOf(outLen)
        }

        private fun compress(h: LongArray, block: ByteArray, t: Long, last: Boolean) {
            val m = LongArray(16) { i ->
                var w = 0L
                for (j in 7 downTo 0) w = (w shl 8) or (block[8 * i + j].toLong() and 0xFF)
                w
            }
            val v = LongArray(16)
            System.arraycopy(h, 0, v, 0, 8)
            System.arraycopy(IV, 0, v, 8, 8)
            v[12] = v[12] xor t
            if (last) v[14] = v[14].inv()
            fun g(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
                v[a] = v[a] + v[b] + x; v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
                v[c] = v[c] + v[d]; v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
                v[a] = v[a] + v[b] + y; v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
                v[c] = v[c] + v[d]; v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
            }
            for (r in 0 until 12) {
                val s = SIGMA[r % 10]
                g(0, 4, 8, 12, m[s[0]], m[s[1]]); g(1, 5, 9, 13, m[s[2]], m[s[3]])
                g(2, 6, 10, 14, m[s[4]], m[s[5]]); g(3, 7, 11, 15, m[s[6]], m[s[7]])
                g(0, 5, 10, 15, m[s[8]], m[s[9]]); g(1, 6, 11, 12, m[s[10]], m[s[11]])
                g(2, 7, 8, 13, m[s[12]], m[s[13]]); g(3, 4, 9, 14, m[s[14]], m[s[15]])
            }
            for (i in 0 until 8) h[i] = h[i] xor v[i] xor v[i + 8]
        }
    }
}
