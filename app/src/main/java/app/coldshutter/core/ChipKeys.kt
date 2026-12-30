package app.coldshutter.core

/**
 * Keys that live in the phone's security chip and never come out. The chip only answers "what is the
 * HMAC-SHA256 of this data under key X", so every passphrase guess has to go through this one phone.
 */
interface ChipKeys {
    fun create(name: String)
    fun exists(name: String): Boolean
    fun mac(name: String, data: ByteArray): ByteArray
    fun delete(name: String)

    /** Every key this app has made. */
    fun names(): Set<String>
}
