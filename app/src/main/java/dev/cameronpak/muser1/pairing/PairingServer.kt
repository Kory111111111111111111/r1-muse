/*
 * Copyright (c) Meta Platforms, Inc. and affiliates.
 * Licensed under the Apache License, Version 2.0.
 */
package dev.cameronpak.muser1.pairing

import android.Manifest
import android.bluetooth.*
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ParcelUuid
import dev.cameronpak.muser1.DeviceCredentials
import dev.cameronpak.muser1.DeviceIdentity
import dev.cameronpak.muser1.gadget.GadgetSession
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue

class PairingServer(
    private val context: Context,
    val identity: DeviceIdentity,
    private val sdkTokenProvider: () -> String?,
    private val onProvisioned: (DeviceCredentials) -> Boolean,
    private val onStatus: (String) -> Unit,
    /** Non-null turns on the Bluetooth gadget link: the musegadgets service next to setup, confirmed by a press. */
    private val gadgetKey: (() -> ByteArray?)? = null,
    private val saveGadgetKey: (ByteArray) -> Unit = {},
    private val battery: () -> Int = { 100 },
    /** The current token pair, for the sealed hand-over to the owner's phone. */
    private val currentCredentials: () -> DeviceCredentials? = { null },
    /** The phone swapped the token pair for a new one and handed it back. True once it is stored. */
    private val saveTokens: (access: String, refresh: String) -> Boolean = { _, _ -> false },
    /** Optional atomic commit for gadget credentials + proof key + tokenOnly flag. */
    private val saveGadget: ((DeviceCredentials, ByteArray, Boolean) -> Boolean)? = null,
    /** Classic setup only: the r1 screen confirms the peer before the SDK token or credentials go out. */
    private val onConfirmPeer: (peerAddress: String, respond: (Boolean) -> Unit) -> Unit = { _, respond -> respond(true) },
    private val onRejected: () -> Unit = {},
) : AutoCloseable {
    private val gate = PairingGate()
    internal val gadget: GadgetSession? = gadgetKey?.let { key -> GadgetSession(key, battery, { control, bytes ->
        (if (control) controlChar else dataChar)?.let { synchronized(this) { if (peer != null) { outgoing.add(it to bytes); notifyNext() } } }
    }, { if (dev.cameronpak.muser1.BuildConfig.DEBUG) android.util.Log.i("Gadget", it) },
        credentials = { currentCredentials()?.let { Triple(identity.nodeId, it.accessToken, it.refreshToken) } },
        saveTokens = { access, refresh -> saveTokens(access, refresh) },
        room = { (mtu - 3).coerceAtMost(512) }) }
    private var controlChar: BluetoothGattCharacteristic? = null
    private var dataChar: BluetoothGattCharacteristic? = null
    private val pendingServices = ArrayDeque<BluetoothGattService>()
    private val advertisedName get() = if (gadgetKey != null) identity.gadgetName else identity.bleName
    /** What a read of the setup TX characteristic returns: the last plaintext status, or that the last one was encrypted. */
    @Volatile private var lastStatus = ""
    private var ticker: Job? = null
    private var startedAt = 0L
    private val stale = java.util.Collections.synchronizedSet(HashSet<String>())
    private var pressQueued = false
    private var pressArmed = false
    private var authOkPending = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val assembler = BleFraming.Assembler()
    private val crypto = PairingCrypto(identity.deviceId, identity.nodeId, identity.mac, requirePress = gadgetKey != null)
    private val outgoing = ConcurrentLinkedQueue<Pair<BluetoothGattCharacteristic, ByteArray>>()
    private var manager: BluetoothManager? = null
    private var server: BluetoothGattServer? = null
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var peer: BluetoothDevice? = null
    private val connectedMtu = mutableMapOf<BluetoothDevice, Int>()
    @Volatile private var mtu = 23
    private var notifying = false
    private var closeAfterDrain = false
    private var generation = 0L
    private var provisioning = false
    private var subscribed = false
    private var controlSubscribed = false
    private var dataSubscribed = false
    private var nusSubscribed = false
    private val namePreferences = context.getSharedPreferences("pairing-bluetooth", Context.MODE_PRIVATE)
    @Volatile private var running = false

    @Synchronized fun start(): Boolean {
        if (running) return true
        if (Build.VERSION.SDK_INT >= 31 &&
            (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED ||
             context.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED)) {
            onStatus("Bluetooth permissions are required")
            return false
        }
        return try {
            manager = context.getSystemService(BluetoothManager::class.java)
            val adapter = manager?.adapter
            if (adapter == null || !adapter.isEnabled || !adapter.isMultipleAdvertisementSupported) {
                onStatus("Bluetooth LE peripheral mode is unavailable")
                false
            } else {
                startedAt = android.os.SystemClock.elapsedRealtime()
                val existing = try {
                    manager!!.getConnectedDevices(BluetoothProfile.GATT)
                } catch (_: Exception) {
                    emptyList()
                }
                existing.forEach { connectedMtu.putIfAbsent(it, 23) }
                server = manager!!.openGattServer(context, callback) ?: return false
                val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
                val rx = BluetoothGattCharacteristic(RX_UUID,
                    BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
                    BluetoothGattCharacteristic.PERMISSION_WRITE)
                tx = BluetoothGattCharacteristic(TX_UUID,
                    BluetoothGattCharacteristic.PROPERTY_READ or BluetoothGattCharacteristic.PROPERTY_NOTIFY,
                    BluetoothGattCharacteristic.PERMISSION_READ).also {
                    it.addDescriptor(BluetoothGattDescriptor(CCCD_UUID,
                        BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
                }
                service.addCharacteristic(rx); service.addCharacteristic(tx)
                advertiser = adapter.bluetoothLeAdvertiser ?: run { close(); return false }
                // Android advertises only the adapter's local name. Restore it after the pairing window.
                if (!namePreferences.contains("previous")) namePreferences.edit().putString("previous", adapter.name).commit()
                if (!adapter.setName(advertisedName)) { close(); return false }
                running = true
                // The session's clock: reply-audio credit, and asking the phone again for the tunnel. It runs here,
                // not in a screen's scope, so it lives exactly as long as this server does.
                ticker?.cancel()
                ticker = scope.launch { while (true) { delay(250); try { gadget?.tick() } catch (_: Exception) {} } }
                pendingServices.clear()
                if (gadget != null) pendingServices += gadgetServices()
                if (!server!!.addService(service)) { close(); return false }
                onStatus("Opening pairing")
                true
            }
        } catch (_: SecurityException) { close(); onStatus("Bluetooth permissions are required"); false }
          catch (_: Exception) { close(); onStatus("Bluetooth setup failed"); false }
    }

    override fun close() {
        synchronized(this) {
            running = false
            generation++
            provisioning = false
            gate.onWindowClosed()
            scope.coroutineContext.cancelChildren()
            rotation?.cancel()
            try { advertiser?.stopAdvertising(advertiseCallback) } catch (_: Exception) {}
            try { advertiser?.stopAdvertisingSet(setCallback) } catch (_: Exception) {}
            activeSet = null
            try { server?.close() } catch (_: Exception) {}
            try {
                val previous = namePreferences.getString("previous", null)
                if (previous != null) {
                    if (manager?.adapter?.name == advertisedName) manager?.adapter?.setName(previous)
                    namePreferences.edit().remove("previous").commit()
                }
            } catch (_: Exception) {}
            advertiser = null; server = null; tx = null
            connectedMtu.clear()
            clearSessionLocked()
        }
        gadget?.reset()
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) { onStatus("Bluetooth advertising failed ($errorCode)"); close() }
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings) { onStatus("Pairing as ${advertisedName}") }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            if (status != BluetoothGatt.GATT_SUCCESS) { close(); onStatus("Bluetooth service failed"); return }
            synchronized(this@PairingServer) { pendingServices.removeFirstOrNull() }?.let { server?.addService(it); return }
            scope.launch {
                repeat(20) { if (manager?.adapter?.name == advertisedName) return@repeat; delay(50) }
                synchronized(this@PairingServer) {
                    if (!running) return@launch
                    if (gadget != null) { advertiseGadget(); return@launch }
                    val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                        .setConnectable(true).setTimeout(0).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).build()
                    val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID)).setIncludeDeviceName(false).build()
                    val scan = AdvertiseData.Builder().setIncludeDeviceName(true).build()
                    advertiser?.startAdvertising(settings, data, scan, advertiseCallback)
                }
            }
        }
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            var resetGadget = false
            synchronized(this@PairingServer) {
                if (server == null) return
                android.util.Log.i("Gadget", if (newState == BluetoothProfile.STATE_CONNECTED) "bluetooth: a device connected" else "bluetooth: a device disconnected")
                if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                    connectedMtu.putIfAbsent(device, 23)
                    // In gadget mode the phone is whichever device first talks to these services: Android also reports
                    // speakers and other links here, and they must neither take the place nor be cut off.
                    if (gadget == null) {
                        if (peer != null && peer != device) server?.cancelConnection(device) else claimPeer(device)
                    }
                    // A link that was already up when this server started has lost its subscriptions, and the phone
                    // does not know. Drop it so the phone connects afresh.
                    // Android only lets a server end a link it has claimed first, so claim it, then let it go.
                    else if (android.os.SystemClock.elapsedRealtime() - startedAt < 3000 && stale.add(device.address)) {
                        android.util.Log.i("Gadget", "bluetooth: dropping a link left from before")
                        try { server?.connect(device, false) } catch (_: Exception) {}
                        scope.launch { delay(500); try { server?.cancelConnection(device) } catch (_: Exception) {} }
                    }
                } else {
                    connectedMtu.remove(device)
                    if (device == peer) {
                        clearSessionLocked()
                        resetGadget = true
                        if (gadget != null && running) readvertise()
                    }
                }
            }
            if (resetGadget) gadget?.reset()
        }
        override fun onMtuChanged(device: BluetoothDevice, value: Int) {
            synchronized(this@PairingServer) {
                if (server == null) return
                val size = value.coerceIn(23, 512)
                connectedMtu[device] = size
                if (device == peer) mtu = size
            }
        }
        override fun onCharacteristicReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, characteristic: BluetoothGattCharacteristic) {
            synchronized(this@PairingServer) {
                if (!running) {
                    respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                    return
                }
                val fixed = when (characteristic.uuid) {
                    short(0x2A19) -> byteArrayOf(battery().coerceIn(0, 100).toByte())
                    short(0x2A29) -> "Rabbit".toByteArray()
                    short(0x2A24) -> "r1".toByteArray()
                    short(0x2A26) -> dev.cameronpak.muser1.BuildConfig.VERSION_NAME.toByteArray()
                    short(0x2A28) -> "mg1".toByteArray()
                    else -> null
                }
                if (fixed != null && gadget != null) {
                    if (offset > fixed.size) respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET)
                    else server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, fixed.drop(offset).toByteArray())
                    return
                }
                if ((device != peer && !(gadget != null && peer == null)) || characteristic.uuid != TX_UUID || offset != 0) {
                    respond(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET)
                } else {
                    server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, (if (gadget != null) lastStatus else "").toByteArray(UTF_8))
                }
            }
        }
        override fun onCharacteristicWriteRequest(device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            var gadgetChannel: UUID? = null
            var setupPayload: ByteArray? = null
            synchronized(this@PairingServer) {
                if (!running) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                    return
                }
                if (gadget != null && peer == null) claimPeer(device)
                if (gadget != null && device == peer && !preparedWrite && offset == 0 && value.size <= 512 &&
                    (characteristic.uuid == MG_CONTROL || characteristic.uuid == MG_DATA || characteristic.uuid == NUS_RX)) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_SUCCESS)
                    gadgetChannel = when (characteristic.uuid) {
                        MG_CONTROL -> if (controlSubscribed) MG_CONTROL else null
                        MG_DATA -> if (dataSubscribed) MG_DATA else null
                        else -> null
                    }
                } else {
                    val valid = device == peer && characteristic.uuid == RX_UUID && !preparedWrite && offset == 0 && value.size <= 512
                    if (responseNeeded) respond(device, requestId, if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE)
                    if (valid && subscribed && !closeAfterDrain) setupPayload = assembler.feed(value)
                }
            }
            if (gadgetChannel != null) {
                try {
                    when (gadgetChannel) {
                        MG_CONTROL -> gadget?.onControl(value)
                        MG_DATA -> gadget?.onData(value)
                    }
                } catch (e: Exception) {
                    android.util.Log.i("Gadget", "command failed: " + e.javaClass.simpleName)
                }
                return
            }
            setupPayload?.let { bytes -> synchronized(this@PairingServer) { handle(bytes) } }
        }
        override fun onDescriptorWriteRequest(device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray) {
            var gadgetSub: Pair<Boolean, Boolean>? = null
            synchronized(this@PairingServer) {
                if (!running) {
                    if (responseNeeded) respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                    return
                }
                val channel = descriptor.characteristic.uuid
                val accepted = channel == TX_UUID || (gadget != null &&
                    (channel == MG_CONTROL || channel == MG_DATA || channel == NUS_TX))
                val enable = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                val disable = value.contentEquals(BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE)
                val validRequest = descriptor.uuid == CCCD_UUID && accepted && !preparedWrite && offset == 0 && (enable || disable)
                if (validRequest && enable && gadget != null && peer == null) claimPeer(device)
                val valid = validRequest && (device == peer || (disable && peer == null))
                if (valid && device == peer) {
                    when (channel) {
                        MG_CONTROL -> {
                            controlSubscribed = enable
                            gadgetSub = true to enable
                        }
                        MG_DATA -> {
                            dataSubscribed = enable
                            gadgetSub = false to enable
                        }
                        NUS_TX -> nusSubscribed = enable
                        else -> subscribed = enable
                    }
                }
                if (responseNeeded) respond(device, requestId, if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE)
            }
            gadgetSub?.let { (control, on) -> gadget?.subscribed(control, on) }
        }
        override fun onDescriptorReadRequest(device: BluetoothDevice, requestId: Int, offset: Int, descriptor: BluetoothGattDescriptor) {
            synchronized(this@PairingServer) {
                if (!running) {
                    respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                    return
                }
                val channel = descriptor.characteristic.uuid
                val accepted = channel == TX_UUID || (gadget != null &&
                    (channel == MG_CONTROL || channel == MG_DATA || channel == NUS_TX))
                val enabled = device == peer && when (channel) {
                    TX_UUID -> subscribed
                    MG_CONTROL -> controlSubscribed
                    MG_DATA -> dataSubscribed
                    NUS_TX -> nusSubscribed
                    else -> false
                }
                val allowedPeer = device == peer || (gadget != null && (peer == null || device in connectedMtu))
                if (accepted && allowedPeer && offset == 0 && descriptor.uuid == CCCD_UUID) {
                    val value = if (enabled) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                    server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, 0, value)
                } else {
                    respond(device, requestId, BluetoothGatt.GATT_FAILURE)
                }
            }
        }
        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            var failed = false
            synchronized(this@PairingServer) {
                if (device != peer) return
                notifying = false
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    notificationFailedLocked(status)
                    failed = true
                } else {
                    notifyNext()
                }
            }
            if (failed) gadget?.reset()
        }
    }

    private fun claimPeer(device: BluetoothDevice) {
        if (peer != null) return
        peer = device
        mtu = connectedMtu[device] ?: 23
        rotation?.cancel()
        rotation = null
    }

    private fun respond(device: BluetoothDevice, id: Int, status: Int) { server?.sendResponse(device, id, status, 0, null) }
    private fun short(id: Int) = UUID.fromString(String.format("%08x-0000-1000-8000-00805f9b34fb", id))
    private fun gadgetServices(): List<BluetoothGattService> {
        fun channel(id: UUID) = BluetoothGattCharacteristic(id,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_WRITE).apply {
            addDescriptor(BluetoothGattDescriptor(CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE)) }
        fun text(id: Int) = BluetoothGattCharacteristic(short(id), BluetoothGattCharacteristic.PROPERTY_READ, BluetoothGattCharacteristic.PERMISSION_READ)
        controlChar = channel(MG_CONTROL); dataChar = channel(MG_DATA)
        return listOf(
            BluetoothGattService(MG_SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { addCharacteristic(controlChar); addCharacteristic(dataChar) },
            BluetoothGattService(short(0x180F), BluetoothGattService.SERVICE_TYPE_PRIMARY).apply { addCharacteristic(text(0x2A19)) },
            BluetoothGattService(short(0x180A), BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                addCharacteristic(text(0x2A29)); addCharacteristic(text(0x2A24)); addCharacteristic(text(0x2A26)); addCharacteristic(text(0x2A28)) },
            BluetoothGattService(NUS, BluetoothGattService.SERVICE_TYPE_PRIMARY).apply {
                addCharacteristic(BluetoothGattCharacteristic(NUS_RX, BluetoothGattCharacteristic.PROPERTY_WRITE or
                    BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE, BluetoothGattCharacteristic.PERMISSION_WRITE))
                addCharacteristic(BluetoothGattCharacteristic(NUS_TX, BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0).apply {
                    addDescriptor(BluetoothGattDescriptor(CCCD_UUID, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE)) }) })
    }
    /** Android stops a connectable advertisement when a phone connects. Start it again once the phone has gone. */
    private fun readvertise() { scope.launch { delay(150); synchronized(this@PairingServer) { if (running && peer == null) advertiseGadget() } } }

    private fun isPaired(): Boolean = gadgetKey?.invoke() != null

    private var rotation: Job? = null
    private val setCallback = object : android.bluetooth.le.AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: android.bluetooth.le.AdvertisingSet?, txPower: Int, status: Int) {
            synchronized(this@PairingServer) {
                if (!running) return
                if (status != ADVERTISE_SUCCESS || set == null) {
                    android.util.Log.i("Gadget", "bluetooth: advertising failed $status")
                    return
                }
                activeSet = set
                onStatus("Pairing as ${advertisedName}")
                // While unpaired, stay steadily on Link setup (0x02) so iOS discovery/setup never misses a cycle.
                // Once paired, rotate between MG_SERVICE and saved Link setup (0x03) while disconnected.
                if (isPaired() && peer == null) startRotation(set) else {
                    rotation?.cancel()
                    rotation = null
                }
            }
        }
    }

    private fun startRotation(set: android.bluetooth.le.AdvertisingSet) {
        rotation?.cancel()
        rotation = scope.launch {
            var setup = false
            while (isActive) {
                delay(1500)
                setup = !setup
                val shouldRotate = synchronized(this@PairingServer) { running && peer == null && set === activeSet && isPaired() }
                if (!shouldRotate) break
                try {
                    set.setAdvertisingData(advertisement(setup))
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    private fun advertisement(setup: Boolean): AdvertiseData =
        if (!setup) AdvertiseData.Builder().addServiceUuid(ParcelUuid(MG_SERVICE)).setIncludeDeviceName(false).build()
        // Flags: bit 0 set up, bit 1 a Bluetooth gadget. Company id 0xFFFF is the test id the protocol names.
        else AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE_UUID))
            .addManufacturerData(0xFFFF, byteArrayOf(if (isPaired()) 3 else 2)).setIncludeDeviceName(false).build()
    private var activeSet: android.bluetooth.le.AdvertisingSet? = null
    private fun advertiseGadget() {
        val paired = isPaired()
        // Android switches the set off when a phone connects. Switch the same set back on: stopping and starting one
        // callback in quick succession can leave nothing advertising.
        activeSet?.let { set ->
            try {
                set.setAdvertisingData(advertisement(setup = !paired))
                set.enableAdvertising(true, 0, 0)
                if (paired && peer == null) startRotation(set)
                android.util.Log.i("Gadget", "bluetooth: advertising_gadget paired=$paired (re-enabled)")
                return
            } catch (_: Exception) {
                activeSet = null
            }
        }
        rotation?.cancel()
        rotation = null
        val parameters = android.bluetooth.le.AdvertisingSetParameters.Builder().setLegacyMode(true).setConnectable(true).setScannable(true)
            // INTERVAL_LOW is the short interval (100 ms). INTERVAL_HIGH is one advertisement a second: with two
            // advertisements taking turns, a phone scanning in the background could go minutes without seeing this r1.
            .setInterval(android.bluetooth.le.AdvertisingSetParameters.INTERVAL_LOW)
            .setTxPowerLevel(android.bluetooth.le.AdvertisingSetParameters.TX_POWER_MEDIUM).build()
        try {
            advertiser?.startAdvertisingSet(parameters, advertisement(setup = !paired), AdvertiseData.Builder().setIncludeDeviceName(true).build(), null, null, setCallback)
            android.util.Log.i("Gadget", "bluetooth: advertising_gadget paired=$paired (started)")
        } catch (e: Exception) {
            android.util.Log.i("Gadget", "bluetooth: advertising failed " + e.javaClass.simpleName)
        }
    }

    /**
     * This r1 swapped its token pair itself, so the copy the phone took at the start of this connection is stale.
     * End the link: the phone connects again and asks for the pair afresh.
     */
    @Synchronized fun dropPhone() {
        val device = peer ?: return
        android.util.Log.i("Gadget", "bluetooth: ending the link so the phone takes the new token pair")
        try { server?.connect(device, false) } catch (_: Exception) {}
        scope.launch { delay(500); try { server?.cancelConnection(device) } catch (_: Exception) {} }
    }

    /** The owner's confirmation on the r1 itself. It counts only after the confirm_required notification has drained. */
    @Synchronized fun press(): Boolean {
        if (!pressArmed || !crypto.confirmPress()) return false
        pressArmed = false
        val status = JSONObject().put("type", "status").put("status", "pairing_confirmed")
        sdkTokenProvider()?.takeIf { it.isNotBlank() }?.let { status.put("sdk_token", it) }
        android.util.Log.i("Gadget", "setup: confirmed")
        sendEncrypted(status); onStatus("pairing_confirmed")
        return true
    }
    /**
     * Android changes this r1's Bluetooth address every few minutes, and the phone remembers a gadget by address.
     * Bonding hands the phone the key that lets it recognise the r1 under every later address. Called only once the
     * phone has proved it is the owner's, so it can never disturb a setup.
     */
    fun bond() {
        val device = synchronized(this) { peer } ?: return
        scope.launch {
            try {
                if (device.bondState != BluetoothDevice.BOND_NONE) { android.util.Log.i("Gadget", "bluetooth: bond state " + device.bondState); return@launch }
                // This Android build's Bluetooth service crashes when it shows a pairing code for a device whose name
                // it does not know. Ask for the phone's name first, and never bond without it.
                var asked = false
                repeat(10) {
                    if (device.name != null) return@repeat
                    if (!asked) { asked = true; android.util.Log.i("Gadget", "bluetooth: asking the phone's name, started=" + device.fetchUuidsWithSdp()) }
                    delay(700)
                }
                if (device.name == null) { android.util.Log.i("Gadget", "bluetooth: the phone's name is unknown, not bonding"); return@launch }
                android.util.Log.i("Gadget", "bluetooth: bonding started=" + device.createBond())
            } catch (e: Exception) { android.util.Log.i("Gadget", "bluetooth: bonding failed " + e.javaClass.simpleName) }
        }
    }
    @Synchronized fun dismiss() { if (pressQueued || pressArmed) { pressQueued = false; pressArmed = false; crypto.reset() } }

    @Synchronized private fun clearSessionLocked() {
        pressQueued = false; pressArmed = false; authOkPending = false
        generation++; provisioning = false; gate.onSessionReset()
        subscribed = false; controlSubscribed = false; dataSubscribed = false; nusSubscribed = false
        peer = null; mtu = 23; assembler.reset(); crypto.reset(); outgoing.clear(); notifying = false; closeAfterDrain = false
    }

    private fun handle(bytes: ByteArray) {
        val command = try { JSONObject(String(bytes, UTF_8)) } catch (_: Exception) { sendPlain("error_invalid_command"); return }
        if (dev.cameronpak.muser1.BuildConfig.DEBUG) android.util.Log.i("Gadget", "setup < " + command.optString("action").take(40))
        when (val action = command.optString("action")) {
            "get_device_info" -> {
                android.util.Log.i("Gadget", "setup: device_info")
                send(JSONObject().put("type", "device_info").put("node_id", identity.nodeId)
                    .put("device_id", identity.deviceId).put("mac", identity.mac).put("model", "hatch_link")
                    .put("version", "1.0.0").put("build_sha", "").put("network_ready", online())
                    .put("pairing_protocol", 5).put("pairing_auth", "none").put("pairing_auth_epoch", 0)
                    .put("pairing_policy", crypto.policy).apply {
                        // "optional": this r1 joins Wi-Fi by itself, so the phone may hand over the token alone.
                        if (gadget != null) put("wifi", "optional").put("mgcommands", 1) })
            }
            "pairing_client_hello" -> try {
                generation++; provisioning = false; pressQueued = false; pressArmed = false; authOkPending = false; gate.onSessionReset()
                outgoing.removeIf { it.first == tx }
                val ready = crypto.hello(command)
                android.util.Log.i("Gadget", "setup: hello_accepted")
                send(ready)
            } catch (_: PairingException) { sendPlain("error_pairing_invalid_hello") }
            "pairing_encrypted" -> try { handleEncrypted(crypto.decrypt(command)) } catch (_: PairingException) {
                sendPlain("error_pairing_decrypt"); peer?.let { server?.cancelConnection(it) }
            }
            "wifi_scan", "provision", "provision_v2", "set_wifi", "set_auth", "ota", "device.ota", "unpair" -> sendPlain("error_encryption_required")
            else -> if (!crypto.confirmed) sendPlain("error_unknown_action")
        }
    }

    private fun handleEncrypted(command: JSONObject) {
        if (dev.cameronpak.muser1.BuildConfig.DEBUG) android.util.Log.i("Gadget", "setup < (encrypted) " + command.optString("action").take(40) + " keys=" + command.keys().asSequence().filter { !it.contains("token") && it != "password" }.joinToString(","))
        if (!crypto.confirmed && command.optString("action") != "pairing_client_finished") {
            if (pressQueued || pressArmed) sendEncryptedStatus("error_pairing_confirm_required")
            else resetWithError()
            return
        }
        when (command.optString("action")) {
            "pairing_client_finished" -> if (crypto.confirm(command) && gadget != null) {
                pressQueued = true
                sendEncrypted(JSONObject().put("type", "status").put("status", "confirm_required"))
            } else if (crypto.confirmed) {
                if (gadget == null) {
                    // Classic setup: the r1 screen confirms the peer before the SDK token goes out.
                    val addr = runCatching { peer?.address }.getOrNull().orEmpty()
                    val sessGen = generation
                    val token = gate.requireConfirm(addr, sessGen)
                    if (token == null) sendPairingConfirmed()
                    else {
                        crypto.extend()
                        onStatus("Confirm on r1")
                        onConfirmPeer(addr.ifBlank { "Bluetooth device" }) { allowed ->
                            val reject = synchronized(this@PairingServer) {
                                if (!running || !crypto.confirmed) return@synchronized false
                                when (gate.resolve(token, sessGen, allowed)) {
                                    PairingGate.Decision.ALLOWED -> { crypto.extend(); sendPairingConfirmed(); false }
                                    PairingGate.Decision.DENIED -> { sendEncryptedStatus("error_pairing_rejected"); close(); true }
                                    PairingGate.Decision.STALE -> false
                                }
                            }
                            if (reject) onRejected()
                        }
                    }
                } else sendPairingConfirmed()
            } else resetWithError()
            "wifi_scan" -> if (crypto.confirmed && (gadget != null || gate.isApproved())) sendEncrypted(JSONObject().put("type", "wifi_scan_result").put("networks",
                if (online()) JSONArray().put(JSONObject().put("ssid", "Current connection").put("rssi", -30).put("auth", "open")) else JSONArray()))
            "provision_v2" -> if (crypto.confirmed && (gadget != null || gate.isApproved())) provision(command) else sendEncryptedStatus("error_pairing_confirm_required")
            else -> sendEncryptedStatus("error_unknown_action")
        }
    }

    @Synchronized private fun provision(command: JSONObject) {
        if (provisioning) { sendEncryptedStatus("error_operation_in_progress"); return }
        val access = command.optString("access_token"); val refresh = command.optString("refresh_token")
        val api = command.optString("api_url_v2").ifBlank { "https://api.muse.ai" }.trimEnd('/')
        val noise = command.optString("noise_host").ifBlank { "hatch.metaaivm.com" }
        if (command.optString("token_type") != "device" || access.isBlank() || refresh.isBlank() ||
            !firstPartyApi(api) || !firstPartyNoise(noise)) { sendEncryptedStatus("error_missing_credentials"); return }
        val credentials = DeviceCredentials(identity.deviceId, access, refresh, api, noise)
        when (ProvisioningMode.select(command, allowTokenOnly = gadget != null)) {
            ProvisioningMode.INVALID_WIFI -> {
                sendEncryptedStatus("error_missing_credentials")
                return
            }
            ProvisioningMode.TOKEN_ONLY -> {
                android.util.Log.i("Gadget", "setup: token_only_requested")
                crypto.extend()
                provisioning = true
                val stamp = generation
                scope.launch {
                    try {
                        gadget?.reset()
                        synchronized(this@PairingServer) {
                            if (stamp != generation || !running || !crypto.confirmed) return@launch
                            if (!commitCredentials(credentials, tokenOnly = true)) {
                                sendEncryptedStatus("error_storage")
                                return@launch
                            }
                            android.util.Log.i("Gadget", "setup: token_only_provisioned")
                            finishProvisioning()
                        }
                    } finally {
                        synchronized(this@PairingServer) { if (stamp == generation) provisioning = false }
                    }
                }
                return
            }
            ProvisioningMode.CURRENT_CONNECTION -> Unit
        }
        crypto.extend()
        provisioning = true
        val stamp = generation
        scope.launch {
            try {
                synchronized(this@PairingServer) {
                    if (stamp != generation) return@launch
                    sendEncryptedStatus("wifi_connecting")
                    if (!online()) { sendEncryptedStatus("wifi_failed"); return@launch }
                    sendEncryptedStatus("wifi_connected")
                }
                val valid = verify(credentials)
                if (valid) gadget?.reset()
                synchronized(this@PairingServer) {
                    if (stamp != generation || !running || !crypto.confirmed) return@launch
                    if (!valid) { sendEncryptedStatus("auth_failed"); return@launch }
                    if (!commitCredentials(credentials, tokenOnly = false)) { sendEncryptedStatus("error_storage"); return@launch }
                    android.util.Log.i("Gadget", "setup: provisioned")
                    finishProvisioning()
                }
            } finally { synchronized(this@PairingServer) { if (stamp == generation) provisioning = false } }
        }
    }

    @Synchronized private fun sendPairingConfirmed() {
        val status = JSONObject().put("type", "status").put("status", "pairing_confirmed")
        sdkTokenProvider()?.takeIf { it.isNotBlank() }?.let { status.put("sdk_token", it) }
        sendEncrypted(status)
    }
    private fun commitCredentials(credentials: DeviceCredentials, tokenOnly: Boolean): Boolean {
        val proofKey = if (gadget != null) GadgetSession.proofKey(credentials.accessToken, identity.nodeId) else null
        return try {
            if (gadget != null && saveGadget != null && proofKey != null) {
                saveGadget.invoke(credentials, proofKey, tokenOnly)
            } else {
                if (!onProvisioned(credentials)) return false
                if (proofKey != null) saveGadgetKey(proofKey)
                true
            }
        } finally {
            proofKey?.fill(0)
        }
    }

    private fun finishProvisioning() {
        sendEncrypted(JSONObject().put("type", "status").put("status", "auth_ok"))
        if (gadget != null) {
            authOkPending = true
        } else {
            closeAfterDrain = true
        }
        notifyNext()
    }

    private fun verify(value: DeviceCredentials): Boolean = try {
        val response = OkHttpClient.Builder().followRedirects(false).callTimeout(java.time.Duration.ofSeconds(15)).build().newCall(
            Request.Builder().url("${value.apiUrlV2}/fetch_vms").header("Authorization", "Bearer ${value.accessToken}")
                .header("X-API-Version", "1.0.0").get().build()).execute()
        response.use { it.isSuccessful && (JSONObject(it.body?.string().orEmpty()).optJSONArray("vm_list")?.length() ?: 0) > 0 }
    } catch (_: Exception) { false }
    private fun firstPartyApi(value: String) = try { java.net.URI(value).let { uri ->
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return@let false
        // The same rules MuseConnection enforces at connect time: https, no userinfo, standard port.
        uri.scheme.equals("https", true) && uri.userInfo == null && (uri.port == -1 || uri.port == 443) && (host == "api.muse.ai" || host.endsWith(".api.muse.ai"))
    } } catch (_: Exception) { false }
    private fun firstPartyNoise(value: String) = value.lowercase().trimEnd('.').let { host -> host == "metaaivm.com" || host.endsWith(".metaaivm.com") || host == "muse.ai" || host.endsWith(".muse.ai") }
    private fun online(): Boolean = context.getSystemService(ConnectivityManager::class.java).let { cm -> cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true }
    private fun resetWithError() {
        crypto.reset()
        pressQueued = false
        pressArmed = false
        sendPlain("error_pairing_decrypt")
        peer?.let { server?.cancelConnection(it) }
    }
    private fun sendEncryptedStatus(status: String) { onStatus(status); sendEncrypted(JSONObject().put("type", "status").put("status", status)) }
    @Synchronized private fun sendEncrypted(value: JSONObject) { crypto.encrypt(value)?.let { lastStatus = "encrypted_status"; send(it) } }
    private fun sendPlain(value: String) { lastStatus = value.take(31); if (gadget != null && dev.cameronpak.muser1.BuildConfig.DEBUG) android.util.Log.i("Gadget", "setup > $value"); queue(value.toByteArray(UTF_8)) }
    private fun send(value: JSONObject) = queue(value.toString().toByteArray(UTF_8))
    @Synchronized private fun queue(value: ByteArray) { val target = tx ?: return; BleFraming.chunks(value, mtu).forEach { outgoing.add(target to it) }; notifyNext() }
    @Synchronized private fun notifyNext() {
        if (notifying) return
        val next = outgoing.poll()
        if (next == null) {
            if (pressQueued) {
                pressQueued = false
                pressArmed = true
                android.util.Log.i("Gadget", "setup: confirm_press_ready")
                onStatus("confirm_required")
            }
            if (authOkPending) {
                authOkPending = false
                crypto.reset()
                pressQueued = false
                pressArmed = false
                android.util.Log.i("Gadget", "setup: auth_ok_drained")
                onStatus("auth_ok")
                try {
                    activeSet?.setAdvertisingData(advertisement(setup = false))
                } catch (_: Exception) {}
                if (peer == null) activeSet?.let { startRotation(it) }
            }
            if (closeAfterDrain) close()
            return
        }
        val device = peer ?: return; val characteristic = next.first; val packet = next.second
        notifying = true
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            server?.notifyCharacteristicChanged(device, characteristic, false, packet) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            characteristic.value = packet
            @Suppress("DEPRECATION")
            server?.notifyCharacteristicChanged(device, characteristic, false) == true
        }
        if (!ok) {
            notificationFailedLocked(null)
            scope.launch { gadget?.reset() }
        }
    }

    private fun notificationFailedLocked(status: Int?) {
        notifying = false
        android.util.Log.i("Gadget", "bluetooth: notification_failed" + (status?.let { " status=$it" } ?: ""))
        peer?.let {
            connectedMtu.remove(it)
            try { server?.cancelConnection(it) } catch (_: Exception) {}
        }
        clearSessionLocked()
        if (gadget != null && running) readvertise()
    }

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("7fdd3d1c-38ea-46cf-8b46-314ecf5f240c")
        val RX_UUID: UUID = UUID.fromString("4d593029-28a2-4a6e-a1f0-3c2d5e8f9b01")
        val TX_UUID: UUID = UUID.fromString("d75dc4ca-7b2b-4e9c-8f0a-1d2e3f4a5b6c")
        private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val MG_SERVICE: UUID = UUID.fromString("65E6635D-174A-4AF0-805E-D1EDED7C2A63")
        val MG_CONTROL: UUID = UUID.fromString("732CE4AB-9F36-4F11-9147-0BAC4FCE97C4")
        val MG_DATA: UUID = UUID.fromString("5B84AFDF-3B31-4FEF-89E6-514A4A97ABB3")
        private val NUS: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
        private val NUS_RX: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
        private val NUS_TX: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
    }
}
