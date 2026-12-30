package app.coldshutter.device

import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.provider.Settings
import java.io.Closeable

/** Everything that could carry data off the phone, read fresh each time. */
class Radios(activity: Context) {
    private val context = activity.applicationContext
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager = context.getSystemService(WifiManager::class.java)
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)

    val airplaneMode get() = setting(Settings.Global.AIRPLANE_MODE_ON)
    val wifi get() = wifiManager.isWifiEnabled
    val bluetooth get() = bluetoothManager.adapter?.isEnabled == true

    /** A connection other than our own dead-end VPN. */
    @Suppress("DEPRECATION") // The replacement is a callback. Here we need the answer now; Tripwire uses the callback.
    val network get() = connectivity.allNetworks.any {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == false
    }

    val debugging get() = setting(Settings.Global.ADB_ENABLED)
    val screenLock get() = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** True when a cable is connected to something that talks, such as a computer. A plain charger doesn't count. */
    val usbData get() = context.registerReceiver(null, IntentFilter("android.hardware.usb.action.USB_STATE"))
        ?.getBooleanExtra("connected", false) == true

    val minutesSinceRestart get() = SystemClock.elapsedRealtime() / 60_000

    /**
     * Bytes sent and received over real connections since the phone started, or null if Android won't say.
     * Traffic inside the phone and into our own dead-end VPN is left out.
     */
    fun bytesSinceRestart(): Long? {
        val total = TrafficStats.getTotalTxBytes() to TrafficStats.getTotalRxBytes()
        if (total.first < 0 || total.second < 0) return null
        val inside = INSIDE.sumOf { maxOf(0, TrafficStats.getTxBytes(it)) + maxOf(0, TrafficStats.getRxBytes(it)) }
        return maxOf(0, total.first + total.second - inside)
    }

    /** The first thing that is switched on and shouldn't be, or null if the phone is dark. */
    fun problem(): String? = when {
        !airplaneMode -> "Airplane mode is off"
        wifi -> "Wi-Fi is on"
        bluetooth -> "Bluetooth is on"
        network -> "A network is connected"
        else -> null
    }

    private fun setting(name: String) = Settings.Global.getInt(context.contentResolver, name, 0) != 0

    companion object {
        /** Room for stray housekeeping packets. Any real connection uses far more. */
        const val NOTHING_MUCH = 2_000L
        private val INSIDE = listOf("lo", "dummy0", "tun0", "tun1", "tun2", "tun3")
    }
}

/** Calls [onTrip] the moment a radio or a network comes on. [check] should run about once a second as a backstop. */
class Tripwire(private val context: Context, private val radios: Radios, private val onTrip: (String) -> Unit) : Closeable {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val bytesAtStart = radios.bytesSinceRestart() ?: 0

    /** Bytes that got through since this was armed. Should stay at zero. */
    val bytesMoved get() = (radios.bytesSinceRestart() ?: 0) - bytesAtStart

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = onTrip("A network connected")
    }
    private val switches = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = check()
    }

    init {
        // A plain request matches every network except VPNs, and the only VPN here is our own.
        connectivity.registerNetworkCallback(NetworkRequest.Builder().build(), networks)
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_AIRPLANE_MODE_CHANGED)
            addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        // Only the system can send these, so "exported" doesn't open anything up. Bluetooth's comes from its own process.
        context.registerReceiver(switches, changes, Context.RECEIVER_EXPORTED)
    }

    fun check() {
        val problem = radios.problem() ?: if (bytesMoved > Radios.NOTHING_MUCH) "Data moved over a network" else null
        if (problem != null) onTrip(problem)
    }

    override fun close() {
        connectivity.unregisterNetworkCallback(networks)
        context.unregisterReceiver(switches)
    }
}
