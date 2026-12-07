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
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

internal sealed interface ScreenInput {
    data class Tap(val x: Float, val y: Float, val ms: Long) : ScreenInput
    data class Drag(val x: Float, val y: Float, val x2: Float, val y2: Float, val ms: Long) : ScreenInput
    data class Scroll(val x: Float, val y: Float, val dx: Float, val dy: Float) : ScreenInput
    data class Nav(val action: String) : ScreenInput
    data class Text(val text: String) : ScreenInput
    data class Key(val key: String) : ScreenInput

    companion object {
        private const val MAX_TEXT = 1024

        private fun norm(b: JsonObject, key: String): Float? =
            b[key]?.jsonPrimitive?.floatOrNull?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)

        private fun delta(b: JsonObject, key: String): Float? =
            b[key]?.jsonPrimitive?.floatOrNull?.takeIf { it.isFinite() }?.coerceIn(-0.8f, 0.8f)

        fun parse(body: JsonObject): ScreenInput? = when (body["kind"]?.jsonPrimitive?.contentOrNull) {
            "tap" -> {
                val x = norm(body, "x") ?: return null
                val y = norm(body, "y") ?: return null
                val ms = (body["ms"]?.jsonPrimitive?.longOrNull ?: 50L).coerceIn(10L, 2000L)
                Tap(x, y, ms)
            }
            "drag" -> {
                val x = norm(body, "x") ?: return null
                val y = norm(body, "y") ?: return null
                val x2 = norm(body, "x2") ?: return null
                val y2 = norm(body, "y2") ?: return null
                val ms = (body["ms"]?.jsonPrimitive?.longOrNull ?: 250L).coerceIn(30L, 2000L)
                Drag(x, y, x2, y2, ms)
            }
            "scroll" -> {
                val x = norm(body, "x") ?: return null
                val y = norm(body, "y") ?: return null
                val dx = delta(body, "dx") ?: 0f
                val dy = delta(body, "dy") ?: 0f
                if (dx == 0f && dy == 0f) null else Scroll(x, y, dx, dy)
            }
            "nav" -> when (val a = body["action"]?.jsonPrimitive?.contentOrNull) {
                "back", "home", "recents" -> Nav(a)
                else -> null
            }
            "text" -> {
                val raw = body["text"]?.jsonPrimitive?.contentOrNull ?: return null
                val cleaned = raw.filter { it == '\n' || !it.isISOControl() }.take(MAX_TEXT)
                if (cleaned.isEmpty()) null else Text(cleaned)
            }
            "key" -> when (val k = body["key"]?.jsonPrimitive?.contentOrNull) {
                "backspace", "enter" -> Key(k)
                else -> null
            }
            else -> null
        }
    }
}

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
        link?.send(
            frame(
                "screen.started",
                JsonObject(
                    mapOf(
                        "w" to JsonPrimitive(w),
                        "h" to JsonPrimitive(h),
                        "control" to JsonPrimitive(RelayControlService.active),
                    ),
                ),
            ),
        )
    }

    fun controlChanged(enabled: Boolean) {
        if (!MirrorService.running) return
        link?.send(frame("screen.control", JsonObject(mapOf("enabled" to JsonPrimitive(enabled)))))
    }
}

/**
 * `screen.*` (doc 05, D12): the computer asks to see this phone's screen. Android
 * asks the person every time (MediaProjection consent); this only brings that
 * dialog up, directly when "Display over other apps" allows a background start,
 * else through a notification. Optional input control is handled only when the
 * user has explicitly enabled [RelayControlService] (off by default, hard rule 4).
 */
@Singleton
class ScreenHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "screen"

    override fun onFrame(link: FeatureLink, frame: Frame) {
        when (frame.t) {
            "screen.start" -> start(link, frame)
            "screen.stop" -> if (Session.link?.computerId == link.computerId) MirrorService.stop(context)
            "screen.input" -> handleInput(link, frame)
        }
    }

    private fun handleInput(link: FeatureLink, frame: Frame) {
        if (!MirrorService.running || Session.link?.computerId != link.computerId) return
        val service = RelayControlService.instance ?: return
        val input = ScreenInput.parse(frame.b) ?: return
        service.dispatch(input)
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
