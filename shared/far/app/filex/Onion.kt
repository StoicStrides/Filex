package app.filex

import java.math.BigInteger
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The private Tor address that two paired phones share. Both work it out from the secret that they
 * agreed on when they were paired, so nothing has to be exchanged or looked up, and nobody else can
 * know that it exists. One of the two answers there, and the other one calls.
 */
object Onion {
    /** Which of the two phones answers. */
    fun host(a: String, b: String) = minOf(a, b)

    fun seed(secret: ByteArray, host: String): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(secret, "HmacSHA256")); doFinal("filex far $host".toByteArray()) }

    fun address(seed: ByteArray): String {
        val key = publicKey(seed)
        val check = sha3(".onion checksum".toByteArray() + key + VERSION)
        return base32(key + check.copyOf(2) + VERSION) + ".onion"
    }

    /** The key in the form that Tor wants. */
    fun key(seed: ByteArray): String = "ED25519-V3:" + Base64.getEncoder().encodeToString(expand(seed))

    private const val VERSION: Byte = 3

    private fun expand(seed: ByteArray) = MessageDigest.getInstance("SHA-512").digest(seed).also {
        it[0] = (it[0].toInt() and 248).toByte()
        it[31] = (it[31].toInt() and 127 or 64).toByte()
    }

    private fun base32(b: ByteArray) = buildString {
        var held = 0
        var bits = 0
        for (x in b) {
            held = (held shl 8) or (x.toInt() and 255)
            bits += 8
            while (bits >= 5) {
                bits -= 5
                append("abcdefghijklmnopqrstuvwxyz234567"[(held shr bits) and 31])
            }
        }
    }

    // --- Ed25519 (RFC 8032). Android has no way to get a public key from a seed. -----------

    private val P = BigInteger.TWO.pow(255) - 19.toBigInteger()
    private val D = (-121665).toBigInteger() * 121666.toBigInteger().modInverse(P) mod P
    private val BASE_Y = 4.toBigInteger() * 5.toBigInteger().modInverse(P) mod P
    private val BASE_X = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202")

    private infix fun BigInteger.mod(m: BigInteger): BigInteger = this.mod(m)

    /** A point as x = X/Z, y = Y/Z, xy = T/Z. */
    private class Point(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger) {
        operator fun plus(o: Point): Point {
            val a = (y - x) * (o.y - o.x) mod P
            val b = (y + x) * (o.y + o.x) mod P
            val c = t * BigInteger.TWO * D * o.t mod P
            val d = z * BigInteger.TWO * o.z mod P
            val e = b - a
            val f = d - c
            val g = d + c
            val h = b + a
            return Point(e * f mod P, g * h mod P, f * g mod P, e * h mod P)
        }
    }

    fun publicKey(seed: ByteArray): ByteArray {
        val scalar = BigInteger(1, expand(seed).copyOf(32).reversedArray())
        var sum = Point(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
        var power = Point(BASE_X, BASE_Y, BigInteger.ONE, BASE_X * BASE_Y mod P)
        for (i in 0 until 255) {
            if (scalar.testBit(i)) sum += power
            power += power
        }
        val z = sum.z.modInverse(P)
        val x = sum.x * z mod P
        val y = (sum.y * z mod P).let { if (x.testBit(0)) it.setBit(255) else it }
        val big = y.toByteArray()
        return ByteArray(32) { i -> big.getOrElse(big.size - 1 - i) { 0 } }
    }

    // --- SHA3-256 (FIPS 202). Android doesn't have that one either. ------------------------

    fun sha3(data: ByteArray): ByteArray {
        val rate = 136
        val s = LongArray(25)
        val padded = data.copyOf((data.size / rate + 1) * rate)
        padded[data.size] = 6
        padded[padded.size - 1] = (padded.last().toInt() or 0x80).toByte()
        for (block in padded.indices step rate) {
            for (i in 0 until rate) s[i / 8] = s[i / 8] xor ((padded[block + i].toLong() and 255) shl (8 * (i % 8)))
            keccak(s)
        }
        return ByteArray(32) { (s[it / 8] ushr (8 * (it % 8))).toByte() }
    }

    private fun keccak(s: LongArray) {
        var lfsr = 1
        val c = LongArray(5)
        repeat(24) {
            for (x in 0..4) c[x] = s[x] xor s[x + 5] xor s[x + 10] xor s[x + 15] xor s[x + 20]
            for (x in 0..4) {
                val d = c[(x + 4) % 5] xor c[(x + 1) % 5].rotateLeft(1)
                for (y in 0..20 step 5) s[x + y] = s[x + y] xor d
            }
            var x = 1
            var y = 0
            var held = s[1]
            for (t in 0..23) {
                val next = (2 * x + 3 * y) % 5
                x = y
                y = next
                val old = s[x + 5 * y]
                s[x + 5 * y] = held.rotateLeft((t + 1) * (t + 2) / 2 % 64)
                held = old
            }
            for (row in 0..20 step 5) {
                val r = s.copyOfRange(row, row + 5)
                for (i in 0..4) s[row + i] = r[i] xor (r[(i + 1) % 5].inv() and r[(i + 2) % 5])
            }
            for (j in 0..6) {
                if (lfsr and 1 != 0) s[0] = s[0] xor (1L shl ((1 shl j) - 1))
                lfsr = (lfsr shl 1) xor (if (lfsr and 0x80 != 0) 0x171 else 0)
            }
        }
    }
}
