package app.coldshutter.device

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.storage.StorageManager
import app.coldshutter.core.StorageSnapshot
import java.io.IOException

/**
 * Measures how much every app is storing. Android doesn't let one app look inside another, but with "usage
 * access" switched on it does report sizes, and a hidden copy of a photo has to take up space somewhere.
 */
class StorageWatch(activity: Context) {
    private val context = activity.applicationContext
    private val stats = context.getSystemService(StorageStatsManager::class.java)
    private val packages = context.packageManager

    val allowed get() = context.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED

    /** Takes a second or two. Null if usage access is off. */
    fun snapshot(): StorageSnapshot? {
        if (!allowed) return null
        val apps = HashMap<String, Long>()
        // Some packages share one identity and are measured together, under the first one's name.
        for ((uid, group) in packages.getInstalledApplications(0).groupBy { it.uid }) {
            val size = try {
                stats.queryStatsForUid(StorageManager.UUID_DEFAULT, uid).run { appBytes + dataBytes }
            } catch (e: IOException) {
                continue
            } catch (e: SecurityException) {
                continue
            }
            apps[group.minOf { it.packageName }] = size
        }
        val shared = try {
            stats.queryExternalStatsForUser(StorageManager.UUID_DEFAULT, Process.myUserHandle()).totalBytes
        } catch (e: IOException) {
            0
        } catch (e: SecurityException) {
            0
        }
        return StorageSnapshot(StatFs(Environment.getDataDirectory().path).freeBytes, shared, apps)
    }

    /** "Pixel Camera" rather than "com.google.android.GoogleCamera". */
    fun label(packageName: String): String = try {
        packages.getApplicationLabel(packages.getApplicationInfo(packageName, 0)).toString()
    } catch (e: android.content.pm.PackageManager.NameNotFoundException) {
        packageName
    }
}
