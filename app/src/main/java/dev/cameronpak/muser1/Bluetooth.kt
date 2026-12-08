package dev.cameronpak.muser1

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Local addition: the Charm's Bluetooth page (Bluetooth, Phones, Speakers, Available devices), drawn with the
 * settings list. Pairing uses Android's public calls. Connecting and forgetting are not open to ordinary apps on
 * every Android build, so when Android refuses, the row says so and Android's own Bluetooth screen opens.
 */
@SuppressLint("MissingPermission")
internal class BluetoothPage(private val context: Context, accent: Int, onBack: () -> Unit,
                             private val askPermission: () -> Unit, private val openSystem: () -> Unit, private val say: (String) -> Unit) {
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val found = LinkedHashMap<String, BluetoothDevice>()
    private var opened: String? = null
    private var registered = false
    val view = SettingsPanel(context, accent, { rows() }, { stop(); onBack() }, "Bluetooth")
    private val granted get() = listOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        .all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.action == BluetoothDevice.ACTION_FOUND) {
                val device = if (android.os.Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                if (device != null && granted && !device.name.isNullOrBlank()) found[device.address] = device
            }
            if (view.isAttachedToWindow) view.rebuild()
        }
    }
    fun start() {
        if (!registered) {
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED); addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
            })
            registered = true
        }
        search(); view.rebuild()
    }
    fun stop() {
        if (registered) { runCatching { context.unregisterReceiver(receiver) }; registered = false }
        if (granted) runCatching { adapter?.cancelDiscovery() }
    }
    private fun search() { if (granted && adapter?.isEnabled == true) runCatching { found.clear(); adapter?.startDiscovery() } }
    private fun connected(device: BluetoothDevice) = runCatching { device.javaClass.getMethod("isConnected").invoke(device) as Boolean }.getOrDefault(false)
    private fun connect(device: BluetoothDevice) {
        val bluetooth = adapter ?: return
        var done = false
        fun finish(ok: Boolean) { if (done) return; done = true; if (ok) say("Connecting to " + device.name) else { say("Android would not connect it from here"); openSystem() } }
        runCatching {
            bluetooth.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    finish(runCatching { proxy.javaClass.getMethod("connect", BluetoothDevice::class.java).invoke(proxy, device) as Boolean }.getOrDefault(false))
                    bluetooth.closeProfileProxy(profile, proxy)
                }
                override fun onServiceDisconnected(profile: Int) = Unit
            }, BluetoothProfile.A2DP)
        }.onFailure { finish(false) }
    }
    private fun forget(device: BluetoothDevice) {
        val ok = runCatching { device.javaClass.getMethod("removeBond").invoke(device) as Boolean }.getOrDefault(false)
        if (ok) say("Forgot " + device.name) else { say("Android would not forget it from here"); openSystem() }
    }
    private fun rows(): List<SettingsRow> {
        val bluetooth = adapter ?: return listOf(SettingsRow("Bluetooth", "Not available on this device", icon = "bluetooth", kind = RowKind.ACTION) {})
        if (!granted) return listOf(SettingsRow("Bluetooth", "Allow Bluetooth", { "Tap" }, icon = "bluetooth", kind = RowKind.CHOICE) { askPermission() })
        val on = bluetooth.isEnabled
        val list = mutableListOf(SettingsRow("Bluetooth", "Bluetooth", { if (bluetooth.isEnabled) "On" else "Off" }, icon = "bluetooth", kind = RowKind.TOGGLE, checked = { bluetooth.isEnabled }) {
            if (!bluetooth.isEnabled) runCatching { context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } else openSystem()
        })
        if (!on) return list
        val paired = runCatching { bluetooth.bondedDevices.toList() }.getOrDefault(emptyList())
        fun group(device: BluetoothDevice) = when (device.bluetoothClass?.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> "Phones"; BluetoothClass.Device.Major.AUDIO_VIDEO -> "Speakers"; else -> "Other devices" }
        fun iconFor(name: String) = when (name) { "Phones" -> "phone"; "Speakers" -> "speaker"; else -> "bluetooth" }
        for (name in listOf("Phones", "Speakers", "Other devices")) for (device in paired.filter { group(it) == name }) {
            list += SettingsRow(name, device.name ?: device.address, { if (connected(device)) "Connected" else "Paired" }, icon = iconFor(name), kind = RowKind.STATUS) { opened = if (opened == device.address) null else device.address }
            if (opened == device.address) {
                list += SettingsRow(name, "Connect", icon = "link", kind = RowKind.ACTION) { connect(device) }
                list += SettingsRow(name, "Forget device", icon = "forget", kind = RowKind.ACTION) { forget(device); opened = null }
            }
        }
        val fresh = found.values.filter { device -> paired.none { it.address == device.address } }
        if (fresh.isEmpty()) list += SettingsRow("Available devices", if (bluetooth.isDiscovering) "Searching for devices" else "Search again", icon = "search", kind = RowKind.ACTION) { search() }
        for (device in fresh) list += SettingsRow("Available devices", device.name ?: device.address, { if (device.bondState == BluetoothDevice.BOND_BONDING) "Pairing" else "Pair" }, icon = "bluetooth", kind = RowKind.CHOICE) {
            runCatching { bluetooth.cancelDiscovery(); device.createBond() }
        }
        return list
    }
}
