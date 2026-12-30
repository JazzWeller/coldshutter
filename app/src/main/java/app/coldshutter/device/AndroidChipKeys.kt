package app.coldshutter.device

import android.security.keystore.BackendBusyException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import app.coldshutter.core.ChipKeys
import app.coldshutter.core.Vault
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory

/** [ChipKeys] backed by the Pixel's separate security chip, or by the main processor's secure area if there isn't one. */
class AndroidChipKeys : ChipKeys {
    private val store = KeyStore.getInstance(STORE).apply { load(null) }

    override fun create(name: String) = try {
        generate(name, separateChip = true)
    } catch (e: BackendBusyException) {
        throw e // The chip is there. Don't settle for less because it was busy for a moment.
    } catch (e: ProviderException) {
        // No separate chip, or one that can't hold this kind of key. Phone makers report that in different ways.
        generate(name, separateChip = false)
    }

    private fun generate(name: String, separateChip: Boolean) {
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_SIGN)
            .setKeySize(256)
            .setIsStrongBoxBacked(separateChip)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, STORE).run { init(spec); generateKey() }
    }

    override fun exists(name: String) = store.containsAlias(name)

    override fun mac(name: String, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(store.getKey(name, null)); doFinal(data) }

    override fun delete(name: String) = store.deleteEntry(name)

    override fun names() = store.aliases().toList().filter { it.startsWith(Vault.CHIP_PREFIX) }.toSet()

    /** True if the vault's key is in the separate chip. */
    fun inSeparateChip(): Boolean {
        val key = names().firstOrNull()?.let { store.getKey(it, null) as? SecretKey } ?: return false
        val info = SecretKeyFactory.getInstance(key.algorithm, STORE).getKeySpec(key, KeyInfo::class.java) as KeyInfo
        return info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
    }

    private companion object { const val STORE = "AndroidKeyStore" }
}
