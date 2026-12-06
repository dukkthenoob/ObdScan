package com.example.obdscan.ble

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.BluetoothGattCharacteristic.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import com.example.obdscan.obd.ObdTransport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID

/** BLE link to the adapter. Finds the notify + write characteristics itself, so no UUIDs are hard-coded. */
@SuppressLint("MissingPermission") // permissions are requested in MainActivity before any call here
class BleTransport(private val context: Context) : ObdTransport {
    override var incoming: Channel<String> = Channel(Channel.UNLIMITED)
    var onLog: (String) -> Unit = {}
    var onDisconnected: () -> Unit = {}

    private var gatt: BluetoothGatt? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var ready = CompletableDeferred<Unit>()
    private val cccd = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    private var scanCallback: ScanCallback? = null

    fun startScan(onFound: (BluetoothDevice) -> Unit) {
        val scanner = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter.bluetoothLeScanner
        scanCallback = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { onFound(r.device) }
        }
        scanner.startScan(scanCallback)
    }

    fun stopScan() {
        val scanner = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager)
            .adapter.bluetoothLeScanner
        scanCallback?.let { scanner.stopScan(it) }
        scanCallback = null
    }

    suspend fun connect(device: BluetoothDevice) {
        ready = CompletableDeferred()
        // Fresh channel on every (re)connect attempt: a brief radio hiccup (e.g. the phone
        // switching networks) can leave stale or duplicated BLE notifications queued from the
        // old link. Without this, those leftover bytes get read as part of the NEXT command's
        // reply once reconnected, silently corrupting it (garbled live-data values) until the
        // backlog happens to drain on its own.
        incoming = Channel(Channel.UNLIMITED)
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        try { withTimeout(15_000) { ready.await() } }
        catch (e: TimeoutCancellationException) { throw IOException("Timed out connecting to the adapter") }
    }

    override fun write(text: String) {
        val c = tx ?: error("Not connected")
        val type = if (c.properties and PROPERTY_WRITE_NO_RESPONSE != 0) WRITE_TYPE_NO_RESPONSE else WRITE_TYPE_DEFAULT
        gatt?.writeCharacteristic(c, text.toByteArray(Charsets.US_ASCII), type)
    }

    fun close() { gatt?.disconnect(); gatt?.close(); gatt = null; tx = null }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices()
            else { ready.completeExceptionally(IllegalStateException("Disconnected (status $status)")); g.close(); onDisconnected() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) // shorter BLE interval = lower latency
            for (s in g.services) {
                val id = s.uuid.toString()
                if (id.startsWith("00001800") || id.startsWith("00001801")) continue // generic GATT services
                val notify = s.characteristics.firstOrNull { it.properties and (PROPERTY_NOTIFY or PROPERTY_INDICATE) != 0 }
                val write = s.characteristics.firstOrNull { it.properties and (PROPERTY_WRITE or PROPERTY_WRITE_NO_RESPONSE) != 0 }
                if (notify != null && write != null) {
                    onLog("BLE service $id  notify=${notify.uuid}  write=${write.uuid}")
                    tx = write
                    g.setCharacteristicNotification(notify, true)
                    val value = if (notify.properties and PROPERTY_NOTIFY != 0)
                        BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    g.writeDescriptor(notify.getDescriptor(cccd), value)
                    return
                }
            }
            ready.completeExceptionally(IllegalStateException("No usable serial characteristics found"))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) ready.complete(Unit)
            else ready.completeExceptionally(IllegalStateException("Could not enable notifications ($status)"))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(String(value, Charsets.US_ASCII))
        }
    }
}
