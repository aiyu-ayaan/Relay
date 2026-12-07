package com.aiyu.relay.feature.calls

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.frame
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

/**
 * Bluetooth bonding for calls (doc 06 §4). The computer sends `calls.bt {mac, name, bond}` when this phone comes
 * online; the phone answers `calls.bt_status {bonded, name}` with its own Bluetooth name, and the computer then
 * connects the hands-free profile itself, so the user never opens Bluetooth settings. `bond` (the user pressed
 * Set up on the computer) starts bonding; both OSes then show their own numeric comparison, which Relay never
 * confirms for the user.
 */
internal class BtBond(private val context: Context) {
    /** Computer id to the link and the computer's Bluetooth address. */
    private val computers = ConcurrentHashMap<String, Pair<FeatureLink, String>>()
    @Volatile private var watching = false

    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private val bondChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) != BluetoothDevice.BOND_BONDED) return
            val dev = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            computers.values.filter { it.second == dev.address }.forEach { (link, mac) -> link.send(status(mac)) }
        }
    }

    private fun granted() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** `calls.bt` from a computer. The address comes from the peer: validated before any Bluetooth call. */
    @SuppressLint("MissingPermission")
    fun handle(link: FeatureLink, rawMac: String, bond: Boolean) {
        val mac = rawMac.uppercase()
        if (!BluetoothAdapter.checkBluetoothAddress(mac)) return
        computers[link.computerId] = link to mac
        watch()
        val status = status(mac)
        link.send(status)
        val a = adapter ?: return
        if (bond && granted() && a.isEnabled && status.b["bonded"] == JsonPrimitive(false)) {
            runCatching { a.getRemoteDevice(mac).createBond() }
        }
    }

    /** Permissions may have changed (Relay came back to the foreground): tell every computer again. */
    fun refresh() = computers.values.forEach { (link, mac) -> link.send(status(mac)) }

    fun forget(link: FeatureLink) {
        computers[link.computerId]?.let { if (it.first === link) computers.remove(link.computerId, it) }
        if (computers.isEmpty() && watching) {
            runCatching { context.unregisterReceiver(bondChanged) }
            watching = false
        }
    }

    private fun watch() {
        if (watching) return
        watching = runCatching {
            ContextCompat.registerReceiver(
                context,
                bondChanged,
                IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }.isSuccess
    }

    @SuppressLint("MissingPermission")
    private fun status(mac: String) = frame(
        "calls.bt_status",
        JsonObject(
            if (!granted()) {
                mapOf("bonded" to JsonPrimitive(false), "name" to JsonPrimitive(""))
            } else {
                val a = adapter
                mapOf(
                    "bonded" to JsonPrimitive(runCatching { a?.bondedDevices?.any { it.address == mac } }.getOrNull() == true),
                    "name" to JsonPrimitive(runCatching { a?.name }.getOrNull().orEmpty()),
                )
            },
        ),
    )
}
