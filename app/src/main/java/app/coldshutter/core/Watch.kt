package app.coldshutter.core

/** How much storage everything was using at one moment, in bytes. */
class StorageSnapshot(
    val free: Long,
    /** Photos, downloads and other shared files. */
    val shared: Long,
    /** Per app: the app itself plus everything it has stored. */
    val apps: Map<String, Long>,
)

class Growth(val name: String, val bytes: Long) {
    /** Too big for a line in a log, big enough for a shrunken photo. */
    val worthALook get() = bytes >= 50_000
}

class StorageReport(
    val ours: Long,
    /** Other apps that grew, biggest first. */
    val apps: List<Growth>,
    val shared: Growth,
    /**
     * Whatever is left: space used by Android itself, including the camera process's own folder. An app
     * isn't allowed to look inside, so this is only a total, and it is approximate.
     */
    val system: Growth,
)

/** What changed between two snapshots. [us] is this app's own package name. */
fun compare(before: StorageSnapshot, after: StorageSnapshot, us: String): StorageReport {
    val growth = (before.apps.keys + after.apps.keys).associateWith { (after.apps[it] ?: 0) - (before.apps[it] ?: 0) }
    val shared = after.shared - before.shared
    val used = before.free - after.free
    return StorageReport(
        ours = growth[us] ?: 0,
        apps = growth.filter { it.key != us && it.value > 0 }.map { Growth(it.key, it.value) }.sortedByDescending { it.bytes },
        shared = Growth("Shared photos and files", shared),
        system = Growth("Android itself", used - growth.values.sum() - shared),
    )
}

fun readableSize(bytes: Long): String {
    val size = kotlin.math.abs(bytes)
    val text = when {
        size < 1_000 -> "$size bytes"
        size < 1_000_000 -> "${size / 1_000} KB"
        else -> "${size / 1_000_000}.${size % 1_000_000 / 100_000} MB"
    }
    return if (bytes < 0) "-$text" else text
}

/** "4.2 MB more" or "4.2 MB less". */
fun readableChange(bytes: Long) = if (bytes < 0) "${readableSize(-bytes)} less" else "${readableSize(bytes)} more"
