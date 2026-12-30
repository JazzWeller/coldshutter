package app.coldshutter.core

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import java.nio.ByteBuffer
import java.security.SecureRandom

/** Sealed data did not open: the key is wrong or the bytes were changed. */
class SealBroken : Exception("sealed data did not open")

/** How much work one passphrase guess takes. Stored in the vault header so it can be raised later. */
data class Cost(val memoryKiB: Int, val passes: Int, val lanes: Int) {
    companion object {
        /** RFC 9106's recommendation for devices that can't spare 2 GiB. */
        val DEFAULT = Cost(memoryKiB = 64 * 1024, passes = 3, lanes = 4)
    }
}

internal fun ByteArray.wipe() = fill(0)

/**
 * The only place that touches ciphers. Everything here is a published standard from Bouncy Castle, run in
 * this app's own process: ChaCha20-Poly1305 (RFC 8439), Argon2id (RFC 9106) and HKDF-SHA256 (RFC 5869).
 */
internal object Crypto {
    const val KEY = 32
    private const val NONCE = 12
    private const val TAG = 16
    private const val LENGTH = 8
    const val OVERHEAD = NONCE + TAG

    private val random = SecureRandom()

    fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

    fun randomBelow(limit: Int) = random.nextInt(limit)

    /** Result is nonce, ciphertext, tag. [bound] is not stored, but opening fails unless it is the same. */
    fun seal(key: ByteArray, plain: ByteArray, bound: ByteArray): ByteArray {
        val out = ByteArray(NONCE + plain.size + TAG)
        val nonce = randomBytes(NONCE)
        nonce.copyInto(out)
        val cipher = cipher(true, key, nonce, bound)
        val at = NONCE + cipher.processBytes(plain, 0, plain.size, out, NONCE)
        cipher.doFinal(out, at)
        return out
    }

    fun open(key: ByteArray, sealed: ByteArray, bound: ByteArray): ByteArray {
        if (sealed.size < OVERHEAD) throw SealBroken()
        val cipher = cipher(false, key, sealed.copyOf(NONCE), bound)
        val out = ByteArray(sealed.size - OVERHEAD)
        try {
            val at = cipher.processBytes(sealed, NONCE, sealed.size - NONCE, out, 0)
            cipher.doFinal(out, at)
        } catch (e: InvalidCipherTextException) {
            out.wipe()
            throw SealBroken()
        }
        return out
    }

    /** Like [seal], but rounds the size up to a multiple of [block] so the file size says little about the content. */
    fun sealPadded(key: ByteArray, plain: ByteArray, block: Int, bound: ByteArray): ByteArray {
        val size = (LENGTH + plain.size + block - 1) / block * block
        val out = ByteArray(NONCE + size + TAG)
        val nonce = randomBytes(NONCE)
        nonce.copyInto(out)
        val cipher = cipher(true, key, nonce, bound)
        val length = ByteBuffer.allocate(LENGTH).putLong(plain.size.toLong()).array()
        val zeros = ByteArray(size - LENGTH - plain.size)
        var at = NONCE
        for (part in arrayOf(length, plain, zeros)) at += cipher.processBytes(part, 0, part.size, out, at)
        cipher.doFinal(out, at)
        return out
    }

    fun openPadded(key: ByteArray, sealed: ByteArray, bound: ByteArray): ByteArray {
        val padded = open(key, sealed, bound)
        try {
            if (padded.size < LENGTH) throw SealBroken()
            val size = ByteBuffer.wrap(padded).long
            if (size < 0 || size > padded.size - LENGTH) throw SealBroken()
            return padded.copyOfRange(LENGTH, LENGTH + size.toInt())
        } finally {
            padded.wipe()
        }
    }

    /** Turns a passphrase into a key, slowly on purpose. */
    fun stretch(passphrase: ByteArray, salt: ByteArray, cost: Cost): ByteArray {
        val generator = Argon2BytesGenerator()
        generator.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(cost.memoryKiB)
                .withIterations(cost.passes)
                .withParallelism(cost.lanes)
                .build(),
        )
        return ByteArray(KEY).also { generator.generateBytes(passphrase, it) }
    }

    fun derive(secret: ByteArray, salt: ByteArray, purpose: String): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(secret, salt, purpose.toByteArray()))
        return ByteArray(KEY).also { hkdf.generateBytes(it, 0, it.size) }
    }

    private fun cipher(sealing: Boolean, key: ByteArray, nonce: ByteArray, bound: ByteArray) =
        ChaCha20Poly1305().apply { init(sealing, AEADParameters(KeyParameter(key), TAG * 8, nonce, bound)) }
}
