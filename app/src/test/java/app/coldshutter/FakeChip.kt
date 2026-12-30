package app.coldshutter

import app.coldshutter.core.ChipKeys
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Stands in for the phone's security chip. */
class FakeChip : ChipKeys {
    val keys = HashMap<String, ByteArray>()
    override fun create(name: String) { keys[name] = ByteArray(32).also(SecureRandom()::nextBytes) }
    override fun exists(name: String) = name in keys
    override fun mac(name: String, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(keys.getValue(name), "HmacSHA256")); doFinal(data) }
    override fun delete(name: String) { keys.remove(name) }
    override fun names() = keys.keys.toSet()
}
