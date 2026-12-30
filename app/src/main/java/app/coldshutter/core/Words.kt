package app.coldshutter.core

/** Passphrases from the EFF's list of 7,776 words. Six of them give about 77 bits, far past guessing. */
object Words {
    private val list by lazy {
        requireNotNull(Words::class.java.getResourceAsStream("/words.txt")).bufferedReader().readLines().filter { it.isNotBlank() }
    }

    fun suggest(count: Int = 6) = List(count) { list[Crypto.randomBelow(list.size)] }
}

/** Shortest passphrase accepted if you pick your own. */
const val MIN_PASSPHRASE = 20

/** Extra spaces don't matter. Everything else, including capitals, does. */
fun tidyPassphrase(typed: CharArray): ByteArray {
    val out = StringBuilder()
    for (c in typed) if (!c.isWhitespace()) out.append(c) else if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
    if (out.isNotEmpty() && out.last() == ' ') out.setLength(out.length - 1)
    val bytes = out.toString().toByteArray()
    for (i in out.indices) out.setCharAt(i, ' ')
    return bytes
}
