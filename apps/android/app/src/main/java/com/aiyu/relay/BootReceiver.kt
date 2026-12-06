package com.aiyu.relay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.link.RelayService
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Restarts the service after boot or an update when Relay is on.
 * *verify* (S3): Android 15+ allows BOOT_COMPLETED to start a connectedDevice FGS (doc 13, spike S3).
 */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var vault: Vault

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                val d = vault.ready()
                if (d.enabled && d.computers.isNotEmpty()) runCatching { RelayService.start(context.applicationContext) }
            } finally {
                pending.finish()
            }
        }
    }
}
