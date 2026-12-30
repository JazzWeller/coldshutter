package app.coldshutter.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

sealed class VaultProblem(message: String) : Exception(message)
class WrongPassphrase : VaultProblem("That passphrase doesn't open this vault.")
class ChipKeyGone : VaultProblem("This phone's security chip no longer has the key for this vault, so it can't be opened.")
class Damaged : VaultProblem("The vault file is damaged or was changed by something else.")

enum class Kind { PHOTO, NOTE }

/** One encrypted file, and the random key that opens it. Destroying the key is what deletes the content. */
class Blob internal constructor(val name: String, internal val key: ByteArray)

class Item internal constructor(
    val kind: Kind,
    internal val body: Blob,
    internal val thumb: Blob?,
    val time: Long,
    /** First line of a note. Empty for photos. */
    val title: String,
) {
    val id get() = body.name
    internal val blobs get() = listOfNotNull(body, thumb)
}

/**
 * An open vault. See README.md for the file format.
 *
 *     passphrase --Argon2id--> stretched --+
 *                                          +--HKDF--> wrapping key --opens--> master key --opens--> index
 *     security chip --HMAC(stretched)------+                                                          |
 *                                                                      one random key per file <------+
 *
 * Both the passphrase and this phone's chip are needed to get the wrapping key. Deleting something makes a
 * new chip key and a new master key and destroys the old ones, so an old copy of the index left behind in
 * flash storage no longer opens, and neither does the deleted file.
 */
class Vault private constructor(
    private val dir: File,
    private val chip: ChipKeys,
    private var header: ByteArray,
    private var master: ByteArray,
    /** Kept only while the vault is open, because renewing the keys needs it. */
    private val stretched: ByteArray,
    private val contents: MutableList<Item>,
) : Closeable {
    private var closed = false

    /** Newest first. */
    val items: List<Item> @Synchronized get() = contents.sortedByDescending { it.time }

    @Synchronized
    fun addPhoto(jpeg: ByteArray, thumb: ByteArray, time: Long): Item {
        checkOpen()
        val item = Item(Kind.PHOTO, write(jpeg, PHOTO_BLOCK), write(thumb, SMALL_BLOCK), time, "")
        contents += item
        writeIndex()
        return item
    }

    /**
     * Saves a note, replacing [old] if given. The previous text is destroyed the same way a deleted item is.
     * [hurry] skips that last step, for when the vault is about to lock; the next unlock finishes the job.
     */
    @Synchronized
    fun saveNote(old: Item?, text: String, time: Long, hurry: Boolean = false): Item {
        checkOpen()
        val bytes = text.toByteArray()
        val item = Item(Kind.NOTE, write(bytes, SMALL_BLOCK), null, time, titleOf(text))
        bytes.wipe()
        contents += item
        if (old == null) writeIndex() else forget(old, hurry)
        return item
    }

    @Synchronized
    fun delete(item: Item) {
        checkOpen()
        forget(item, hurry = false)
    }

    @Synchronized fun readPhoto(item: Item): ByteArray = read(item.body)

    @Synchronized fun readThumb(item: Item): ByteArray = read(requireNotNull(item.thumb))

    @Synchronized fun readNote(item: Item): String {
        val bytes = read(item.body)
        return String(bytes).also { bytes.wipe() }
    }

    /** Forgets every key. Nothing can be read until the next unlock. */
    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        master.wipe()
        stretched.wipe()
        contents.forEach { item -> item.blobs.forEach { it.key.wipe() } }
        contents.clear()
    }

    private fun forget(item: Item, hurry: Boolean) {
        contents.remove(item)
        if (hurry) writeIndex() else renewKeys()
        item.blobs.forEach { it.key.wipe() }
    }

    private fun renewKeys() {
        val (newHeader, newMaster) = newHeader(chip, stretched, header.salt, header.cost)
        master.wipe()
        header = newHeader
        master = newMaster
        writeIndex()
        sweep()
    }

    /**
     * Removes files that the index doesn't list and chip keys that the header doesn't name. Also cleans up
     * after a crash. Returns true if there was anything to remove.
     */
    private fun sweep(): Boolean {
        val keep = contents.flatMap { it.blobs }.mapTo(HashSet()) { it.name } + VAULT_FILE
        val files = dir.list().orEmpty().filterNot { it in keep }
        val keys = chip.names() - header.chipKey
        files.forEach { File(dir, it).delete() }
        keys.forEach(chip::delete)
        return files.isNotEmpty() || keys.isNotEmpty()
    }

    private fun write(plain: ByteArray, block: Int): Blob {
        val blob = Blob(Crypto.randomBytes(16).hex(), Crypto.randomBytes(Crypto.KEY))
        store(File(dir, blob.name), Crypto.sealPadded(blob.key, plain, block, blob.bound))
        return blob
    }

    private fun read(blob: Blob): ByteArray {
        checkOpen()
        try {
            return Crypto.openPadded(blob.key, File(dir, blob.name).readBytes(), blob.bound)
        } catch (e: IOException) {
            throw Damaged()
        } catch (e: SealBroken) {
            throw Damaged()
        }
    }

    private fun writeIndex() {
        val index = encode(contents)
        store(File(dir, VAULT_FILE), header + Crypto.sealPadded(master, index, INDEX_BLOCK, header))
        index.wipe()
    }

    private fun checkOpen() = check(!closed) { "vault is locked" }

    companion object {
        private const val VAULT_FILE = "vault"
        private const val PHOTO_BLOCK = 1 shl 20
        private const val SMALL_BLOCK = 1 shl 16
        private const val INDEX_BLOCK = 1 shl 14

        fun exists(dir: File) = File(dir, VAULT_FILE).exists()

        fun create(dir: File, chip: ChipKeys, passphrase: ByteArray, cost: Cost = Cost.DEFAULT): Vault {
            check(!exists(dir)) { "a vault already exists" }
            dir.mkdirs()
            val salt = Crypto.randomBytes(SALT)
            val stretched = Crypto.stretch(passphrase, salt, cost)
            val (header, master) = newHeader(chip, stretched, salt, cost)
            return Vault(dir, chip, header, master, stretched, ArrayList()).apply { writeIndex(); sweep() }
        }

        /** Throws a [VaultProblem] if it can't. */
        fun unlock(dir: File, chip: ChipKeys, passphrase: ByteArray): Vault {
            val file = try { File(dir, VAULT_FILE).readBytes() } catch (e: IOException) { throw Damaged() }
            if (file.size < HEADER || !file.copyOf(MAGIC.size).contentEquals(MAGIC)) throw Damaged()
            val header = file.copyOf(HEADER)
            if (!header.cost.sane) throw Damaged()
            if (!chip.exists(header.chipKey)) throw ChipKeyGone()

            val stretched = Crypto.stretch(passphrase, header.salt, header.cost)
            val wrapping = wrappingKey(chip, header.chipKey, stretched, header.salt)
            val master = try {
                Crypto.open(wrapping, header.wrapped, header.plainPart)
            } catch (e: SealBroken) {
                stretched.wipe()
                throw WrongPassphrase()
            } finally {
                wrapping.wipe()
            }
            val contents = try {
                val index = Crypto.openPadded(master, file.copyOfRange(HEADER, file.size), header)
                decode(index).also { index.wipe() }
            } catch (e: SealBroken) {
                throw Damaged()
            } catch (e: IOException) {
                throw Damaged()
            }
            val vault = Vault(dir, chip, header, master, stretched, contents)
            // Leftovers mean the last session ended in a hurry. Their keys may still be in an old index, so renew.
            if (vault.sweep()) vault.renewKeys()
            return vault
        }

        internal fun titleOf(text: String) = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty().take(80)

        // Header: magic 8, cost 12, salt 32, chip key name 16, then the sealed master key.
        private val MAGIC = "COLDSH01".toByteArray()
        private const val SALT = 32
        private const val PLAIN = 8 + 12 + SALT + 16
        private const val HEADER = PLAIN + Crypto.KEY + Crypto.OVERHEAD

        private val ByteArray.plainPart get() = copyOf(PLAIN)
        private val ByteArray.cost get() = ByteBuffer.wrap(this, 8, 12).run { Cost(int, int, int) }
        private val ByteArray.salt get() = copyOfRange(20, 20 + SALT)
        private val ByteArray.chipKey get() = CHIP_PREFIX + copyOfRange(20 + SALT, PLAIN).hex()
        private val ByteArray.wrapped get() = copyOfRange(PLAIN, HEADER)

        /** A changed header must not be able to make us allocate gigabytes. */
        private val Cost.sane get() = memoryKiB in 8..(1 shl 20) && passes in 1..64 && lanes in 1..16

        const val CHIP_PREFIX = "coldshutter."

        private fun newHeader(chip: ChipKeys, stretched: ByteArray, salt: ByteArray, cost: Cost): Pair<ByteArray, ByteArray> {
            val name = Crypto.randomBytes(16)
            val plain = ByteBuffer.allocate(PLAIN).put(MAGIC).putInt(cost.memoryKiB).putInt(cost.passes).putInt(cost.lanes)
                .put(salt).put(name).array()
            chip.create(CHIP_PREFIX + name.hex())
            val master = Crypto.randomBytes(Crypto.KEY)
            val wrapping = wrappingKey(chip, CHIP_PREFIX + name.hex(), stretched, salt)
            return Pair(plain + Crypto.seal(wrapping, master, plain), master).also { wrapping.wipe() }
        }

        private fun wrappingKey(chip: ChipKeys, name: String, stretched: ByteArray, salt: ByteArray): ByteArray {
            val fromChip = chip.mac(name, "coldshutter chip 1".toByteArray() + stretched)
            val both = stretched + fromChip
            return Crypto.derive(both, salt, "coldshutter wrapping key 1").also { fromChip.wipe(); both.wipe() }
        }

        private val Blob.bound get() = "coldshutter file 1 $name".toByteArray()

        /** Writes to a temporary file first, so a crash leaves either the old version or the new one. */
        private fun store(target: File, bytes: ByteArray) {
            val temporary = File(target.path + ".new")
            FileOutputStream(temporary).use { it.write(bytes); it.fd.sync() }
            temporary.setLastModified(0)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            runCatching { FileChannel.open(target.parentFile!!.toPath(), StandardOpenOption.READ).use { it.force(true) } }
        }

        private fun encode(items: List<Item>): ByteArray {
            val bytes = ByteArrayOutputStream(1024 + items.size * 256)
            val out = DataOutputStream(bytes)
            fun put(blob: Blob) { out.write(blob.name.unhex()); out.write(blob.key) }
            out.writeByte(1)
            out.writeInt(items.size)
            for (item in items) {
                out.writeByte(item.kind.ordinal)
                put(item.body)
                out.writeBoolean(item.thumb != null)
                item.thumb?.let(::put)
                out.writeLong(item.time)
                out.writeUTF(item.title)
            }
            return bytes.toByteArray()
        }

        private fun decode(index: ByteArray): MutableList<Item> {
            val input = DataInputStream(ByteArrayInputStream(index))
            fun blob() = Blob(ByteArray(16).also(input::readFully).hex(), ByteArray(Crypto.KEY).also(input::readFully))
            if (input.readByte().toInt() != 1) throw Damaged()
            return MutableList(input.readInt()) {
                Item(
                    kind = Kind.entries[input.readByte().toInt()],
                    body = blob(),
                    thumb = if (input.readBoolean()) blob() else null,
                    time = input.readLong(),
                    title = input.readUTF(),
                )
            }
        }
    }
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun String.unhex() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
