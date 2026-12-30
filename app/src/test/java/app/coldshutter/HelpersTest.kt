package app.coldshutter

import app.coldshutter.core.*
import org.junit.Assert.*
import org.junit.Test

class HelpersTest {
    @Test fun suggestedPassphrasesAreSixListedWordsAndDiffer() {
        val seen = List(50) { Words.suggest() }
        assertTrue(seen.all { it.size == 6 && it.all { w -> w.matches(Regex("[a-z-]{3,}")) } })
        assertEquals(50, seen.toSet().size)
        assertTrue(seen.all { it.joinToString(" ").length >= MIN_PASSPHRASE })
    }

    @Test fun spacingDoesNotMatterButLettersDo() {
        fun tidy(s: String) = String(tidyPassphrase(s.toCharArray()))
        assertEquals("one two three", tidy("  one  two\nthree "))
        assertEquals("One two", tidy("One two"))
        assertEquals("", tidy("   "))
    }

    @Test fun storageReportFindsWhoGrew() {
        val before = StorageSnapshot(free = 1_000_000_000, shared = 5_000, apps = mapOf("us" to 10L, "camera" to 100L, "quiet" to 7L, "removed" to 50L))
        val after = StorageSnapshot(free = 1_000_000_000 - 4_360_950, shared = 5_000, apps = mapOf("us" to 4_000_010L, "camera" to 60_100L, "quiet" to 7L, "new" to 1_000L))
        val report = compare(before, after, "us")
        assertEquals(4_000_000, report.ours)
        assertEquals(listOf("camera" to 60_000L, "new" to 1_000L), report.apps.map { it.name to it.bytes })
        assertEquals(listOf(true, false), report.apps.map { it.worthALook })
        assertEquals(0, report.shared.bytes)
        // 4,360,950 used, less ours, camera and new, plus the 50 that "removed" gave back.
        assertEquals(300_000, report.system.bytes)
        assertTrue(report.system.worthALook)
    }

    @Test fun sizesReadNaturally() {
        assertEquals(listOf("999 bytes", "1 KB", "50 KB", "4.2 MB", "-3 KB"), listOf(999L, 1_000, 50_900, 4_210_000, -3_000).map(::readableSize))
        assertEquals(listOf("4.2 MB more", "9.4 MB less"), listOf(4_210_000L, -9_400_000).map(::readableChange))
    }

    @Test fun packetsAreReadEnoughToNameTheSender() {
        val v4 = ByteArray(28).also { it[0] = 0x45; it[9] = 17; it[12] = 10; it[15] = 1; it[16] = 8; it[19] = 8; it[20] = 0x9c.toByte(); it[21] = 0x40; it[23] = 53 }
        val a = Destination.of(v4, v4.size)!!
        assertEquals(listOf(17, 40000, 53), listOf(a.protocol, a.fromPort, a.toPort))
        assertArrayEquals(byteArrayOf(8, 0, 0, 8), a.toAddress)

        val v6 = ByteArray(60).also { it[0] = 0x60; it[6] = 6; it[24] = 0x20; it[42] = 1; it[43] = 0xbb.toByte() }
        val b = Destination.of(v6, v6.size)!!
        assertEquals(listOf(6, 443, 16), listOf(b.protocol, b.toPort, b.toAddress.size))

        assertNull(Destination.of(v4, 10))
        assertNull(Destination.of(ByteArray(0), 0))
        assertNull(Destination.of(ByteArray(40) { 0xff.toByte() }, 40))
        assertNull(Destination.of(v4.copyOf().also { it[9] = 1 }, v4.size)) // ping
        assertNull(Destination.of(v4.copyOf().also { it[7] = 5 }, v4.size)) // later fragment
    }
}
