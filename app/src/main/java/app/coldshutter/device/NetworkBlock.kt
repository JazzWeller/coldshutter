package app.coldshutter.device

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import app.coldshutter.core.Destination
import java.io.FileInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * A VPN that goes nowhere. While it runs, whatever other apps try to send lands here, gets counted by app, and
 * is thrown away. Airplane mode is the real wall; this is a second one, and the way to see who was knocking.
 * Android lets some of its own system traffic skip VPNs, so this can't be relied on alone.
 */
class NetworkBlock : VpnService() {
    @Volatile private var running = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!running) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        val tunnel = try {
            Builder()
                .setSession("ColdShutter network block")
                .addAddress("10.255.255.1", 32).addRoute("0.0.0.0", 0)
                .addAddress("fd00:c01d::1", 128).addRoute("::", 0)
                .addDnsServer("10.255.255.2")
                .setMtu(MTU)
                .establish()
        } catch (e: RuntimeException) {
            null
        }
        if (tunnel == null) return stopSelf()
        running = true
        current = this
        thread(name = "network block") { tunnel.use(::swallow) }
    }

    private fun swallow(tunnel: ParcelFileDescriptor) {
        val waiting = arrayOf(StructPollfd().apply { fd = tunnel.fileDescriptor; events = OsConstants.POLLIN.toShort() })
        val input = FileInputStream(tunnel.fileDescriptor)
        val packet = ByteArray(MTU)
        while (running) {
            try {
                if (Os.poll(waiting, 500) <= 0) continue
                val size = input.read(packet)
                if (size < 0) break
                Destination.of(packet, size)?.let(::count)
            } catch (e: IOException) {
                break
            } catch (e: ErrnoException) {
                break
            }
        }
    }

    private fun count(to: Destination) {
        val uid = try {
            getSystemService(ConnectivityManager::class.java).getConnectionOwnerUid(
                to.protocol,
                InetSocketAddress(InetAddress.getByAddress(to.fromAddress), to.fromPort),
                InetSocketAddress(InetAddress.getByAddress(to.toAddress), to.toPort),
            )
        } catch (e: RuntimeException) {
            android.os.Process.INVALID_UID
        }
        attempts.merge(uid, 1, Int::plus)
    }

    private fun end() {
        running = false
        current = null
        stopSelf()
    }

    override fun onRevoke() = end()

    override fun onDestroy() {
        end()
        super.onDestroy()
    }

    companion object {
        private const val MTU = 1500
        @Volatile private var current: NetworkBlock? = null

        /** Packets each app tried to send, by Android user ID. */
        private val attempts = ConcurrentHashMap<Int, Int>()

        /** What to show the person before this can run for the first time, or null if they already agreed. */
        fun permissionRequest(context: Context): Intent? = prepare(context)

        fun start(context: Context) {
            attempts.clear()
            context.startService(Intent(context, NetworkBlock::class.java))
        }

        fun stop() { current?.end() }

        /** App names with the number of packets they tried to send, most first. */
        fun attempts(context: Context): List<Pair<String, Int>> = attempts.entries
            .groupBy({ context.packageManager.getNameForUid(it.key)?.substringBefore(':') ?: "Android itself" }, { it.value })
            .map { it.key to it.value.sum() }
            .sortedByDescending { it.second }
    }
}
