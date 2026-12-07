package com.aiyu.relay.feature.screen

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

/** What the computer asked for, shared by the handler, the consent activity and the capture service. */
internal object Session {
    /** The computer being shown the screen (or asking to be). One at a time. */
    @Volatile var link: FeatureLink? = null
    @Volatile var max: Int = 1280
    /** An app to open once sharing starts (the desktop Apps page). */
    @Volatile var pkg: String? = null
    @Volatile var size: Pair<Int, Int>? = null

    fun stopped(reason: String) {
        val l = link ?: return
        link = null
        size = null
        l.send(frame("screen.stopped", JsonObject(mapOf("reason" to JsonPrimitive(reason)))))
    }

    fun started(w: Int, h: Int) {
        size = w to h
        link?.send(frame("screen.started", JsonObject(mapOf("w" to JsonPrimitive(w), "h" to JsonPrimitive(h)))))
    }
}

/**
 * `screen.*` (doc 05, D12): the computer asks to see this phone's screen. Android
 * asks the person every time (MediaProjection consent); this only brings that
 * dialog up, directly when "Display over other apps" allows a background start,
 * else through a notification. View only: nothing here injects input.
 */
@Singleton
class ScreenHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "screen"

    override fun onFrame(link: FeatureLink, frame: Frame) {
        when (frame.t) {
            "screen.start" -> start(link, frame)
            "screen.stop" -> if (Session.link?.computerId == link.computerId) MirrorService.stop(context)
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        if (Session.link === link) {
            Session.link = null
            MirrorService.stop(context)
        }
    }

    private fun start(link: FeatureLink, frame: Frame) {
        val cur = Session.link
        if (cur != null && cur.computerId != link.computerId) {
            link.send(frame("screen.stopped", JsonObject(mapOf("reason" to JsonPrimitive("busy")))))
            return
        }
        Session.link = link
        Session.max = (frame.b["max"]?.jsonPrimitive?.intOrNull ?: 1280).coerceIn(320, 1920)
        val pkg = frame.b["pkg"]?.jsonPrimitive?.contentOrNull
        val size = Session.size
        if (MirrorService.running && size != null) {
            // Already sharing with this computer: say so again and just open the app.
            Session.started(size.first, size.second)
            pkg?.let { openApp(context, it) }
            return
        }
        Session.pkg = pkg
        prompt(link.computerName)
    }

    private fun prompt(computer: String) {
        val intent = Intent(context, ShareScreenActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Settings.canDrawOverlays(context) && runCatching { context.startActivity(intent) }.isSuccess) return
        val nm = context.getSystemService(NotificationManager::class.java)
        channel(context)
        val tap = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(L.drawable.ic_stat_relay)
            .setContentTitle(context.getString(S.string.screen_prompt_title, computer))
            .setContentText(context.getString(S.string.screen_prompt_text))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(PROMPT_ID, n) }
    }

    companion object {
        internal const val CHANNEL = "screen"
        /** The ongoing "Showing your screen" notification: silent, never a heads-up over what is shared. */
        internal const val CHANNEL_ON = "screen.on"
        internal const val PROMPT_ID = 0x5c4ee

        internal fun channel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(S.string.channel_screen), NotificationManager.IMPORTANCE_HIGH)
                    .apply { setSound(null, null) },
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ON, context.getString(S.string.channel_screen_on), NotificationManager.IMPORTANCE_LOW),
            )
        }

        /** Opens a launcher app; only packages that have a launcher entry can be named. */
        internal fun openApp(context: Context, pkg: String) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)) }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ScreenModule {
    @Binds @IntoSet
    abstract fun handler(h: ScreenHandler): FeatureHandler
}
