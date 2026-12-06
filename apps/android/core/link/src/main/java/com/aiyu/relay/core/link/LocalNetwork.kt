package com.aiyu.relay.core.link

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import androidx.core.content.ContextCompat

/**
 * Android 17 (API 37) local network permission helpers.
 *
 * *verify* (S7): With targetSdk 37, `android.permission.ACCESS_LOCAL_NETWORK` gates NSD/mDNS
 * discovery and LAN socket connections, while loopback (`127.0.0.1`) remains unrestricted.
 * Exact enforcement and errno behavior must be confirmed on a real Android 17 device over Wi-Fi.
 */
const val LOCAL_NETWORK_API: Int = 37
const val ACCESS_LOCAL_NETWORK_PERMISSION: String = Manifest.permission.ACCESS_LOCAL_NETWORK

fun Context.hasLocalNetworkPermission(): Boolean =
    Build.VERSION.SDK_INT < LOCAL_NETWORK_API ||
        ContextCompat.checkSelfPermission(this, ACCESS_LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

/** Loopback hosts (used by emulator `adb reverse`) are not gated by `ACCESS_LOCAL_NETWORK` (*verify*, S7). */
fun isLoopbackAddress(host: String): Boolean {
    val clean = host.trim().removePrefix("[").removeSuffix("]").lowercase()
    return clean == "localhost" ||
        clean == "::1" ||
        clean == "0:0:0:0:0:0:0:1" ||
        clean.startsWith("127.")
}

/**
 * Returns true if [t] or any cause indicates local-network permission denial
 * (`SecurityException`, `EACCES`, or `EPERM`; *verify* exact Android 17 failure errno, S7).
 */
fun isLocalNetworkPermissionError(t: Throwable): Boolean =
    generateSequence(t) { it.cause }.any { e ->
        when {
            e is SecurityException -> true
            e is ErrnoException && (e.errno == OsConstants.EACCES || e.errno == OsConstants.EPERM) -> true
            else -> e.message?.let { m -> m.contains("EACCES") || m.contains("EPERM") } == true
        }
    }
