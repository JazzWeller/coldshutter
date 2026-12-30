package app.coldshutter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The app's promises about what it can reach, checked on every build. */
class ManifestTest {
    private val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
    private fun all(tag: String) = manifest.getElementsByTagName(tag).let { list -> List(list.length) { list.item(it).attributes } }
    private operator fun org.w3c.dom.NamedNodeMap.get(name: String) = getNamedItem(name)?.nodeValue

    @Test fun theAppAsksForNothingThatCouldSendOrSharePhotos() {
        val (removed, asked) = all("uses-permission").partition { it["tools:node"] == "remove" }
        assertEquals(listOf("android.permission.INTERNET"), removed.map { it["android:name"] })
        assertEquals(
            setOf("CAMERA", "ACCESS_NETWORK_STATE", "ACCESS_WIFI_STATE", "HIDE_OVERLAY_WINDOWS", "PACKAGE_USAGE_STATS", "QUERY_ALL_PACKAGES"),
            asked.map { it["android:name"]!!.removePrefix("android.permission.") }.toSet(),
        )
    }

    @Test fun nothingIsBackedUpOrOpenToOtherApps() {
        assertEquals("false", all("application").single()["android:allowBackup"])
        assertEquals(listOf(".MainActivity"), (all("activity") + all("service")).filter { it["android:exported"] == "true" }.map { it["android:name"] })
        assertTrue(all("receiver").isEmpty() && all("provider").isEmpty())
        assertEquals("true", all("activity").single()["android:excludeFromRecents"])
    }

    /** Only the vault may write files, and nothing may use the network, logs, clipboard or shared photo storage. */
    @Test fun theCodeStaysAwayFromLeakyParts() {
        val banned = listOf("java.net.Socket", "HttpURLConnection", "android.util.Log", "println(", "ClipboardManager", "MediaStore", "getExternal", "cacheDir", "SharedPreferences", "com.google")
        val writers = listOf("FileOutputStream", "openFileOutput", "RandomAccessFile", "writeBytes", "writeText", "createTempFile")
        for (file in File("src/main/java").walk().filter { it.extension == "kt" }) {
            val code = file.readLines().filterNot { it.trim().startsWith("//") || it.trim().startsWith("*") || it.trim().startsWith("/*") }.joinToString("\n")
            banned.forEach { assertTrue("${file.name} uses $it", it !in code) }
            if (file.name != "Vault.kt") writers.forEach { assertTrue("${file.name} uses $it", it !in code) }
        }
    }
}
