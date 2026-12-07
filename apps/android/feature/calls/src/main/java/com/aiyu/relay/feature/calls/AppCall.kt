package com.aiyu.relay.feature.calls

import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import androidx.core.os.BundleCompat
import com.aiyu.relay.core.listener.Listener
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * App calls (WhatsApp, Telegram, Signal, Meet...) for `calls.state` (doc 07 §4). `PhoneStateListener` only sees
 * cellular calls, so these come from the call's own notification: apps post a `CallStyle` notification (or one in
 * `CATEGORY_CALL`) while a call rings or runs. Answer, Decline and Hang up fire that notification's own actions;
 * the call and its audio stay in the app on this phone (hard rule 1).
 *
 * *verify* (S15): which apps use `CallStyle` with the answer/decline extras, and whether firing an answer intent
 * that opens an activity is allowed from the background on Android 15+.
 */
internal class AppCall(
    private val context: Context,
    private val handler: Handler,
    private val onState: (JsonObject) -> Unit,
) : Listener.Callback {
    override val unfiltered get() = true

    private class Live(
        val key: String,
        val state: String,
        val name: String,
        val app: String,
        val answer: PendingIntent?,
        val decline: PendingIntent?,
        val hangUp: PendingIntent?,
    )

    @Volatile private var live: Live? = null

    /** An app call is ringing or running now. */
    val active get() = live != null

    fun current(): JsonObject = live.let { body(it?.state ?: "idle", it?.name.orEmpty(), it?.app.orEmpty()) }

    override fun onListenerConnected() {
        handler.post { Listener.active().forEach(::posted) }
    }

    override fun onPosted(sbn: StatusBarNotification) {
        handler.post { posted(sbn) }
    }

    override fun onRemoved(sbn: StatusBarNotification) {
        handler.post {
            if (live?.key == sbn.key) {
                live = null
                onState(current())
            }
        }
    }

    // EXTRA_CALL_TYPE is named in API 34, but CallStyle (API 31) already writes that key; the constant is inlined.
    @SuppressLint("InlinedApi")
    private fun posted(sbn: StatusBarNotification) {
        val n = sbn.notification
        val extras = n.extras
        val callStyle = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name
        if (!callStyle && n.category != Notification.CATEGORY_CALL) return
        // Our own notifications, and cellular calls (the dialer), are covered elsewhere.
        if (sbn.packageName == context.packageName || sbn.packageName == dialer()) return
        val state = when (extras.getInt(Notification.EXTRA_CALL_TYPE)) {
            Notification.CallStyle.CALL_TYPE_INCOMING -> "ringing"
            Notification.CallStyle.CALL_TYPE_ONGOING -> "offhook"
            Notification.CallStyle.CALL_TYPE_SCREENING -> return
            // Apps without CallStyle: a full-screen intent means ringing, an ongoing notification a call in progress.
            else -> when {
                n.fullScreenIntent != null -> "ringing"
                n.flags and Notification.FLAG_ONGOING_EVENT != 0 -> "offhook"
                else -> return
            }
        }
        val person = BundleCompat.getParcelable(extras, Notification.EXTRA_CALL_PERSON, Person::class.java)
        val name = person?.name?.toString() ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val next = Live(
            key = sbn.key,
            state = state,
            name = name,
            app = label(sbn.packageName),
            answer = intent(extras, Notification.EXTRA_ANSWER_INTENT),
            decline = intent(extras, Notification.EXTRA_DECLINE_INTENT),
            hangUp = intent(extras, Notification.EXTRA_HANG_UP_INTENT),
        )
        val prev = live
        live = next
        // Apps repost the same call notification every second for the timer: only changes cross the link.
        if (prev == null || prev.key != next.key || prev.state != next.state || prev.name != next.name) onState(current())
    }

    /** `answer`, `decline` or `hangup` on the app call; false when no app call is live. */
    fun command(cmd: String): Boolean {
        val c = live ?: return false
        val pi = when (cmd) {
            "answer" -> c.answer
            "decline" -> c.decline ?: c.hangUp
            "hangup" -> c.hangUp ?: c.decline
            else -> null
        }
        runCatching { pi?.send() }
        return true
    }

    private fun dialer() = runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()

    private fun label(pkg: String) = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun intent(extras: Bundle, key: String): PendingIntent? = BundleCompat.getParcelable(extras, key, PendingIntent::class.java)

    private fun body(state: String, name: String, app: String) = JsonObject(
        mapOf(
            "state" to JsonPrimitive(state),
            "number" to JsonPrimitive(""),
            "name" to JsonPrimitive(name),
            "dir" to JsonPrimitive("in"),
            "app" to JsonPrimitive(app),
        ),
    )
}
