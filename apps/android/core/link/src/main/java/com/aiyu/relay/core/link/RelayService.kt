package com.aiyu.relay.core.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.service.quicksettings.TileService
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
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PING, getString(S.string.channel_ping), NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = getString(S.string.channel_ping_detail) },
        )
        startForeground(ID, notification(emptyList()), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        links.start()
        requestTileUpdate(this)
        scope.launch {
            links.computers.filterNotNull()
                .map { list -> list.filter { it.state is LinkState.Online }.map { it.computer.name } }
                .distinctUntilChanged()
                .collect {
                    nm.notify(ID, notification(it))
                    requestTileUpdate(this@RelayService)
                }
        }
        scope.launch {
            links.pings.collect { name ->
                val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
                    PendingIntent.getActivity(this@RelayService, 2, it, PendingIntent.FLAG_IMMUTABLE)
                }
                val pingNotif = NotificationCompat.Builder(this@RelayService, CHANNEL_PING)
                    .setSmallIcon(R.drawable.ic_stat_relay)
                    .setContentTitle(getString(S.string.notif_ping_title, name))
                    .setContentText(getString(S.string.notif_ping_body))
                    .setContentIntent(open)
                    .setAutoCancel(true)
                    .build()
                runCatching { nm.notify(PING_ID, pingNotif) }
            }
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
        requestTileUpdate(this)
        super.onDestroy()
    }

    private fun notification(online: List<String>): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val off = PendingIntent.getService(this, 1, Intent(this, RelayService::class.java).setAction(ACTION_TURN_OFF), PendingIntent.FLAG_IMMUTABLE)
        // In :feature:clipboard, named by class so features stay out of :core:link (Android 14+ drops implicit intents to unexported activities).
        val clip = PendingIntent.getActivity(this, 3, Intent().setClassName(packageName, SEND_CLIPBOARD_ACTIVITY), PendingIntent.FLAG_IMMUTABLE)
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
            .apply { if (online.isNotEmpty()) addAction(0, getString(S.string.notif_send_clipboard), clip) }
            .build()
    }

    companion object {
        private const val CHANNEL = "relay.service"
        private const val CHANNEL_PING = "relay.ping"
        private const val ID = 1
        private const val PING_ID = 2
        private const val ACTION_TURN_OFF = "com.aiyu.relay.TURN_OFF"
        private const val SEND_CLIPBOARD_ACTIVITY = "com.aiyu.relay.feature.clipboard.SendClipboardActivity"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, RelayService::class.java))

        fun stop(context: Context) {
            context.stopService(Intent(context, RelayService::class.java))
            requestTileUpdate(context)
        }

        fun requestTileUpdate(context: Context) {
            runCatching {
                TileService.requestListeningState(context, ComponentName(context.packageName, "com.aiyu.relay.RelayTile"))
            }
        }
    }
}
