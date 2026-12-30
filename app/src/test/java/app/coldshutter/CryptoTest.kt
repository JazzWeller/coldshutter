package app.coldshutter.core

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/** The published answers from each standard, so a bad library version can't slip in unnoticed. */
class CryptoTest {
    private fun bytes(hex: String) = hex.replace(" ", "").unhex()

    @Test fun chacha20Poly1305MatchesRfc8439() {
        val key = bytes("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = bytes("070000004041424344454647")
        val bound = bytes("50515253c0c1c2c3c4c5c6c7")
        val sealed = nonce + bytes(
            "d31a8d34648e60db7b86afbc53ef7ec2 a4aded51296e08fea9e2b5a736ee62d6 3dbea45e8ca9671282fafb69da92728b" +
                "1a71de0a9e060b2905d6a5b67ecd3b36 92ddbd7f2d778b8c9803aee328091b58 fab324e4fad675945585808b4831d7bc" +
                "3ff4def08e4b7a9de576d26586cec64b 6116 1ae10b594f09e26a7e902ecbd0600691",
        )
        val plain = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
        assertEquals(plain, String(Crypto.open(key, sealed, bound)))
    }

    @Test fun argon2idMatchesRfc9106() {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(3).withMemoryAsKB(32).withParallelism(4)
                .withSalt(ByteArray(16) { 2 }).withSecret(ByteArray(8) { 3 }).withAdditional(ByteArray(12) { 4 }).build(),
        )
        val out = ByteArray(32)
        generator.generateBytes(ByteArray(32) { 1 }, out)
        assertArrayEquals(bytes("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659"), out)
    }

    @Test fun hkdfMatchesRfc5869() {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ByteArray(22) { 0x0b }, bytes("000102030405060708090a0b0c"), bytes("f0f1f2f3f4f5f6f7f8f9")))
        val out = ByteArray(42)
        hkdf.generateBytes(out, 0, 42)
        assertArrayEquals(bytes("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865"), out)
    }

    @Test fun sealedDataOpensOnlyUnchangedAndOnlyWhereItBelongs() {
        val key = Crypto.randomBytes(32)
        val here = "here".toByteArray()
        for (size in listOf(0, 1, 63, 64, 65, 70_000)) {
            val plain = Crypto.randomBytes(size)
            val sealed = Crypto.sealPadded(key, plain, 1 shl 16, here)
            assertArrayEquals(plain, Crypto.openPadded(key, sealed, here))
            assertThrows(SealBroken::class.java) { Crypto.openPadded(key, sealed, "there".toByteArray()) }
            assertThrows(SealBroken::class.java) { Crypto.openPadded(Crypto.randomBytes(32), sealed, here) }
            for (at in listOf(0, 12, sealed.size / 2, sealed.size - 1)) {
                val changed = sealed.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                assertThrows(SealBroken::class.java) { Crypto.openPadded(key, changed, here) }
            }
            assertThrows(SealBroken::class.java) { Crypto.openPadded(key, sealed.copyOf(sealed.size - 1), here) }
        }
    }

    @Test fun paddingHidesTheSize() {
        val key = Crypto.randomBytes(32)
        val sizes = listOf(1, 500, 40_000, 65_528).map { Crypto.sealPadded(key, ByteArray(it), 1 shl 16, key).size }
        assertEquals(1, sizes.toSet().size)
    }

    @Test fun sealingTheSameThingTwiceLooksDifferent() {
        val key = Crypto.randomBytes(32)
        assertFalse(Crypto.seal(key, ByteArray(50), key).contentEquals(Crypto.seal(key, ByteArray(50), key)))
    }
}
