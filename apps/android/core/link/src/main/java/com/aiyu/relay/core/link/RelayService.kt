package com.aiyu.relay.core.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.model.LinkState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

/**
 * Keeps computer links up while Relay is on (doc 08 §1). Foreground type
 * `connectedDevice`; its silent notification says who is connected.
 */
@AndroidEntryPoint
class RelayService : Service() {
    @Inject lateinit var links: LinkManager
    @Inject lateinit var vault: Vault
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(S.string.channel_service), NotificationManager.IMPORTANCE_MIN)
                .apply { description = getString(S.string.channel_service_detail); setShowBadge(false) },
        )
        startForeground(ID, notification(emptyList()), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        links.start()
        scope.launch {
            links.computers.filterNotNull()
                .map { list -> list.filter { it.state is LinkState.Online }.map { it.computer.name } }
                .distinctUntilChanged()
                .collect { nm.notify(ID, notification(it)) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TURN_OFF) {
            vault.update { it.copy(enabled = false) }
            stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        links.stop()
        super.onDestroy()
    }

    private fun notification(online: List<String>): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val off = PendingIntent.getService(this, 1, Intent(this, RelayService::class.java).setAction(ACTION_TURN_OFF), PendingIntent.FLAG_IMMUTABLE)
        val title = when (online.size) {
            0 -> getString(S.string.notif_searching)
            1 -> getString(S.string.notif_connected, online[0])
            else -> resources.getQuantityString(S.plurals.notif_connected_many, online.size, online.size)
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(S.string.notif_pause), off)
            .build()
    }

    companion object {
        private const val CHANNEL = "relay.service"
        private const val ID = 1
        private const val ACTION_TURN_OFF = "com.aiyu.relay.TURN_OFF"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, RelayService::class.java))
    }
}
