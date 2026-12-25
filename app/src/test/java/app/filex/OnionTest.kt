package app.filex

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.EdECPoint
import java.security.spec.EdECPublicKeySpec
import java.security.spec.EdECPrivateKeySpec
import java.security.spec.NamedParameterSpec
import java.math.BigInteger
import kotlin.random.Random

/** The home-made parts, against the ones that come with Java. */
class OnionTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun `public keys match the standard's own examples`() {
        for ((seed, key) in listOf(
            "9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60" to "d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a",
            "4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb" to "3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c",
            "c5aa8df43f9f837bedb7442f31dcb7b166d38535076f094b85ce3a2e0b4458f7" to "fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025",
        )) assertArrayEquals(hex(key), Onion.publicKey(hex(seed)))
    }

    @Test fun `public keys fit what Java signs`() {
        val factory = KeyFactory.getInstance("Ed25519")
        repeat(20) {
            val seed = Random.nextBytes(32)
            val signed = Signature.getInstance("Ed25519").run {
                initSign(factory.generatePrivate(EdECPrivateKeySpec(NamedParameterSpec.ED25519, seed)))
                update(seed)
                sign()
            }
            val y = Onion.publicKey(seed).reversedArray()
            val odd = y[0].toInt() and 0x80 != 0
            y[0] = (y[0].toInt() and 0x7f).toByte()
            val key = factory.generatePublic(EdECPublicKeySpec(NamedParameterSpec.ED25519, EdECPoint(odd, BigInteger(1, y))))
            assert(Signature.getInstance("Ed25519").run { initVerify(key); update(seed); verify(signed) })
        }
    }

    @Test fun `hashes match Java's`() {
        for (n in listOf(0, 1, 48, 135, 136, 137, 271, 272, 1000)) {
            val data = Random.nextBytes(n)
            assertArrayEquals("$n", MessageDigest.getInstance("SHA3-256").digest(data), Onion.sha3(data))
        }
    }

    @Test fun `both phones come to the same address, and a new pairing to a different one`() {
        val secret = Random.nextBytes(32)
        val host = Onion.host("aa", "bb")
        assertEquals(host, Onion.host("bb", "aa"))
        val address = Onion.address(Onion.seed(secret, host))
        assertEquals(address, Onion.address(Onion.seed(secret.copyOf(), host)))
        assert(address.matches(Regex("[a-z2-7]{55}d\\.onion"))) { address }
        assertNotEquals(address, Onion.address(Onion.seed(Random.nextBytes(32), host)))
        assertNotEquals(address, Onion.address(Onion.seed(secret, "bb")))
    }
}
