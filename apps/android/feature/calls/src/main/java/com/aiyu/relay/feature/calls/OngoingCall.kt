package com.aiyu.relay.feature.calls

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

/**
 * Relay's notification during a cellular call while a computer is online, with
 * **Continue on computer** (`calls.handoff`, doc 07 §4). Quiet: the dialer already
 * shows the call; this only adds the way to move it.
 */
internal class OngoingCall(private val context: Context) {
    private val nm = context.getSystemService(NotificationManager::class.java)
    private var shownFor: String? = null

    fun show(computer: String) {
        if (shownFor == computer) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(S.string.channel_calls), NotificationManager.IMPORTANCE_LOW)
                .apply { description = context.getString(S.string.channel_calls_detail) },
        )
        val handoff = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, HandoffReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val action = context.getString(S.string.calls_continue_on_computer)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(L.drawable.ic_stat_relay)
            .setContentTitle(context.getString(S.string.calls_ongoing_title))
            .setContentText(context.getString(S.string.calls_ongoing_text, computer.ifEmpty { action }))
            .setCategory(Notification.CATEGORY_STATUS)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, action, handoff).build())
            .build()
        // Without POST_NOTIFICATIONS this is dropped; the desktop call window still offers Continue here.
        if (runCatching { nm.notify(NOTE_ID, n) }.isSuccess) shownFor = computer
    }

    fun hide() {
        if (shownFor == null) return
        shownFor = null
        nm.cancel(NOTE_ID)
    }

    private companion object {
        const val CHANNEL = "calls"
        const val NOTE_ID = 4200
    }
}

/** The ongoing-call notification's Continue on computer action. */
class HandoffReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EntryPointAccessors.fromApplication(context.applicationContext, CallsEntryPoint::class.java).calls().handoff()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface CallsEntryPoint {
    fun calls(): CallsHandler
}
