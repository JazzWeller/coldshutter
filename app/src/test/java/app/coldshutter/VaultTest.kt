package app.coldshutter

import app.coldshutter.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random

class VaultTest {
    @get:Rule val folder = TemporaryFolder()
    private val chip = FakeChip()
    private val quick = Cost(memoryKiB = 64, passes = 1, lanes = 1)
    private val dir by lazy { File(folder.root, "vault") }
    private val right = "correct horse battery staple again please".toByteArray()

    private fun create() = Vault.create(dir, chip, right, quick)
    private fun unlock() = Vault.unlock(dir, chip, right)
    private fun photo(seed: Long, size: Int = 300_000) = ByteArray(size).also { Random(seed).nextBytes(it) }

    /** Does any file in the vault folder contain these bytes? */
    private fun onDisk(wanted: ByteArray) = dir.walk().filter { it.isFile }.any { file ->
        val all = file.readBytes()
        (0..all.size - wanted.size).any { at -> wanted.indices.all { all[at + it] == wanted[it] } }
    }

    @Test fun photosAndNotesSurviveLockingAndUnlocking() {
        val jpeg = photo(1)
        create().use { it.addPhoto(jpeg, photo(2, 9_000), 111); it.saveNote(null, "\n  Door code\n4417 then #", 222) }
        unlock().use { vault ->
            val (note, picture) = vault.items
            assertEquals(Kind.NOTE, note.kind)
            assertEquals("Door code", note.title)
            assertEquals("\n  Door code\n4417 then #", vault.readNote(note))
            assertArrayEquals(jpeg, vault.readPhoto(picture))
            assertArrayEquals(photo(2, 9_000), vault.readThumb(picture))
        }
    }

    @Test fun nothingReadableIsWrittenToStorage() {
        val jpeg = photo(3)
        val text = "meet at the old boathouse, bring the green notebook"
        create().use {
            it.addPhoto(jpeg, photo(4, 5_000), 1)
            val note = it.saveNote(null, text, 2)
            it.saveNote(note, "$text at nine", 3)
            for (secret in listOf(jpeg.copyOf(24), photo(4, 5_000).copyOf(24), "boathouse".toByteArray(), "meet at".toByteArray())) assertFalse(onDisk(secret))
        }
        assertFalse(onDisk(right))
        // Names and dates say nothing either.
        dir.listFiles()!!.forEach { assertTrue(it.name, it.name == "vault" || it.name.matches(Regex("[0-9a-f]{32}"))); assertEquals(0L, it.lastModified()) }
    }

    @Test fun wrongPassphraseIsRefused() {
        create().close()
        assertThrows(WrongPassphrase::class.java) { Vault.unlock(dir, chip, "correct horse battery staple again pleasf".toByteArray()) }
        assertThrows(WrongPassphrase::class.java) { Vault.unlock(dir, chip, ByteArray(0)) }
        unlock().close()
    }

    @Test fun copiedFilesAreUselessWithoutThisPhonesChip() {
        create().use { it.addPhoto(photo(5), photo(6, 100), 1) }
        assertThrows(ChipKeyGone::class.java) { Vault.unlock(dir, FakeChip(), right) }
        // Another chip with a key of the same name but different contents.
        val other = FakeChip().also { it.create(chip.names().single()) }
        assertThrows(WrongPassphrase::class.java) { Vault.unlock(dir, other, right) }
    }

    @Test fun deletedThingsStayDeletedEvenFromAnOldCopyOfEveryFile() {
        val vault = create()
        val gone = vault.addPhoto(photo(7), photo(8, 100), 1)
        vault.addPhoto(photo(9), photo(10, 100), 2)
        // What an examiner might scrape out of flash: every byte the vault had before the deletion.
        val scraped = File(folder.root, "scraped").also { dir.copyRecursively(it) }
        vault.delete(gone)
        vault.close()

        assertEquals(1, chip.names().size)
        assertThrows(ChipKeyGone::class.java) { Vault.unlock(scraped, chip, right) }
        assertEquals(3, dir.list()!!.size)
        unlock().use { assertArrayEquals(photo(9), it.readPhoto(it.items.single())) }
    }

    @Test fun editingANoteDestroysTheOldText() {
        val vault = create()
        val first = vault.saveNote(null, "old text", 1)
        val scraped = File(folder.root, "scraped").also { dir.copyRecursively(it) }
        vault.saveNote(first, "new text", 2)
        vault.close()
        assertThrows(ChipKeyGone::class.java) { Vault.unlock(scraped, chip, right) }
        unlock().use { assertEquals("new text", it.readNote(it.items.single())) }
    }

    @Test fun aHurriedSaveIsFinishedAtTheNextUnlock() {
        val vault = create()
        val first = vault.saveNote(null, "old text", 1)
        vault.saveNote(first, "typed just before locking", 2, hurry = true)
        vault.close()
        val before = chip.names()
        assertEquals(3, dir.list()!!.size)
        unlock().use { assertEquals("typed just before locking", it.readNote(it.items.single())) }
        assertEquals(2, dir.list()!!.size)
        assertNotEquals(before, chip.names())
        unlock().use { assertEquals("typed just before locking", it.readNote(it.items.single())) }
    }

    @Test fun changedOrSwappedFilesAreNoticed() {
        val vault = create()
        vault.addPhoto(photo(11), photo(12, 100), 1)
        vault.addPhoto(photo(13), photo(14, 100), 2)
        vault.close()
        val (a, b) = unlock().use { v -> v.items.map { File(dir, it.id) } }
        val swap = a.readBytes(); a.writeBytes(b.readBytes()); b.writeBytes(swap)
        unlock().use { v -> v.items.forEach { assertThrows(Damaged::class.java) { v.readPhoto(it) } } }

        val file = File(dir, "vault")
        val good = file.readBytes()
        for (at in listOf(0, 9, 21, 60, 80, 127, 200, good.size - 1)) {
            file.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor 0x40).toByte() })
            assertThrows("byte $at", VaultProblem::class.java) { unlock().close() }
        }
        file.writeBytes(good.copyOf(50)); assertThrows(Damaged::class.java) { unlock() }
        file.writeBytes(good); unlock().close()
    }

    @Test fun aCrashHalfwayThroughLeavesAWorkingVault() {
        create().use { it.saveNote(null, "safe", 1) }
        File(dir, "vault.new").writeText("half written")
        File(dir, "0123456789abcdef0123456789abcdef").writeText("a photo that never made it into the index")
        chip.create(Vault.CHIP_PREFIX + "leftover")
        unlock().use { assertEquals("safe", it.readNote(it.items.single())) }
        assertEquals(2, dir.list()!!.size)
        assertEquals(1, chip.names().size)
    }

    @Test fun aLockedVaultForgetsItsKeys() {
        val vault = create()
        val item = vault.saveNote(null, "x", 1)
        val key = item.javaClass.getDeclaredField("body").run { isAccessible = true; get(item) as Blob }
            .let { b -> b.javaClass.getDeclaredField("key").run { isAccessible = true; get(b) as ByteArray } }
        assertTrue(key.any { it != 0.toByte() })
        vault.close()
        assertTrue(key.all { it == 0.toByte() })
        assertThrows(IllegalStateException::class.java) { vault.readNote(item) }
        assertThrows(IllegalStateException::class.java) { vault.saveNote(null, "y", 2) }
        assertTrue(vault.items.isEmpty())
    }

    @Test fun theRealPassphraseCostWorks() {
        val start = System.nanoTime()
        Vault.create(dir, chip, right).close()
        unlock().close()
        println("full-cost create and unlock: ${(System.nanoTime() - start) / 1_000_000} ms")
    }
}
