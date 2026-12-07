package com.aiyu.relay.feature.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.provider.CallLog
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import com.aiyu.relay.core.listener.Listener
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `calls.recent` (doc 05): the last [LIMIT] calls, sent on connect and again
 * whenever the call log changes (debounced, no polling). `calls.dial` places a
 * call on this phone; the audio stays here (hard rule 1).
 */
@Singleton
class CallsHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "calls"
    override val permissions = listOf(
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.CALL_PHONE,
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.ANSWER_PHONE_CALLS,
        // Bonding with the computer and telling it this phone's Bluetooth name (calls.bt).
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val thread = HandlerThread("relay-calls").apply { start() }
    private val handler = Handler(thread.looper)
    private val sendAll = Runnable { val f = snapshot(); links.values.forEach { it.send(f) } }
    private val observer = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            handler.removeCallbacks(sendAll)
            handler.postDelayed(sendAll, DEBOUNCE_MS)
        }
    }
    @Volatile private var observing = false
    private val sendState: (JsonObject) -> Unit = { body -> val f = frame("calls.state", body); links.values.forEach { it.send(f) } }
    private val ongoing = OngoingCall(context)
    private val live = LiveCall(context, handler) { body ->
        sendState(body)
        updateOngoing()
    }
    // A cellular call wins: some OEM in-call UIs post their call notification from a package that is not the
    // default dialer, which would otherwise report the same call twice.
    private val app = AppCall(context, handler) { body -> if (live.current()["state"] == JsonPrimitive("idle")) sendState(body) }
    private val bt = BtBond(context)

    /** A cellular call wins over an app call; with neither, the cellular listener's `idle`. */
    private fun state() = live.current().takeIf { it["state"] != JsonPrimitive("idle") || !app.active } ?: app.current()

    /** A cellular call on this phone while a computer is online: offer to move it there. */
    private fun updateOngoing() {
        val computer = links.values.firstOrNull()
        if (computer != null && live.current()["state"] == JsonPrimitive("offhook")) ongoing.show(computer.computerName) else ongoing.hide()
    }

    /** "Continue on computer": the computers open Bluetooth audio; the phone cannot move it itself (doc 07 §4). */
    fun handoff() = handler.post {
        val f = frame(HANDOFF, JsonObject(mapOf("to" to JsonPrimitive("desktop"))))
        links.values.forEach { it.send(f) }
    }

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
        handler.post {
            updateOngoing()
            observe()
            live.start()
            if (Listener.add(app)) app.onListenerConnected()
            link.send(snapshot())
            link.send(frame("calls.state", state()))
        }
    }

    override fun onDisconnected(link: FeatureLink) {
        bt.forget(link)
        val removed = links.remove(link.computerId, link)
        if (removed) handler.post { updateOngoing() }
        if (removed && links.isEmpty()) {
            handler.post {
                unobserve()
                live.stop()
                Listener.remove(app)
            }
        }
    }

    override fun onAppForeground() {
        if (links.isEmpty()) return
        handler.post {
            observe()
            live.start()
            sendAll.run()
            bt.refresh()
        }
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        when (frame.t) {
            "calls.dial" -> {
                val number = frame.b["number"]?.jsonPrimitive?.contentOrNull ?: return
                handler.post { dial(number) }
            }
            "calls.cmd" -> {
                val cmd = frame.b["cmd"]?.jsonPrimitive?.contentOrNull ?: return
                // The computer's call window acts on whichever call it shows: an app call when no cellular call is up.
                handler.post { if (live.current()["state"] != JsonPrimitive("idle") || !app.command(cmd)) live.command(cmd) }
            }
            "calls.bt" -> {
                val mac = frame.b["mac"]?.jsonPrimitive?.contentOrNull ?: return
                val bond = frame.b["bond"]?.jsonPrimitive?.booleanOrNull == true
                handler.post { bt.handle(link, mac, bond) }
            }
        }
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    private fun observe() {
        if (observing || !granted(Manifest.permission.READ_CALL_LOG)) return
        observing = runCatching { context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, observer) }.isSuccess
    }

    private fun unobserve() {
        if (!observing) return
        runCatching { context.contentResolver.unregisterContentObserver(observer) }
        observing = false
    }

    private fun snapshot(): Frame {
        if (!granted(Manifest.permission.READ_CALL_LOG)) {
            return frame("calls.recent", JsonObject(mapOf("calls" to JsonArray(emptyList()), "denied" to JsonPrimitive(true))))
        }
        val calls = mutableListOf<JsonObject>()
        val args = Bundle().apply {
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(CallLog.Calls.DATE))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, LIMIT)
        }
        val cols = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)
        runCatching {
            context.contentResolver.query(CallLog.Calls.CONTENT_URI, cols, args, null)?.use { c ->
                while (c.moveToNext()) {
                    calls += JsonObject(
                        mapOf(
                            "number" to JsonPrimitive(c.getString(0).orEmpty()),
                            "name" to JsonPrimitive(c.getString(1).orEmpty()),
                            "kind" to JsonPrimitive(kind(c.getInt(2))),
                            "time" to JsonPrimitive(c.getLong(3)),
                            "dur" to JsonPrimitive(c.getLong(4)),
                        ),
                    )
                }
            }
        }
        return frame("calls.recent", JsonObject(mapOf("calls" to JsonArray(calls), "denied" to JsonPrimitive(false))))
    }

    @SuppressLint("MissingPermission")
    private fun dial(raw: String) {
        // The computer is trusted for state, not for commands: rebuild the number here.
        val number = dialable(raw) ?: return
        if (!granted(Manifest.permission.CALL_PHONE)) return
        // *verify* (S8): placeCall from a connectedDevice FGS with the app swiped away shows the in-call UI.
        runCatching {
            context.getSystemService(TelecomManager::class.java)?.placeCall(Uri.fromParts("tel", number, null), Bundle())
        }
    }

    internal companion object {
        const val HANDOFF = "calls.handoff"
        const val LIMIT = 50
        const val DEBOUNCE_MS = 500L

        fun kind(type: Int) = when (type) {
            CallLog.Calls.OUTGOING_TYPE -> "out"
            CallLog.Calls.MISSED_TYPE -> "missed"
            CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> "rejected"
            else -> "in"
        }

        /** Digits with an optional leading `+`; never `*` or `#` (no MMI/USSD codes from a computer). */
        fun dialable(raw: String): String? {
            val n = raw.filterNot { it in " -().".toSet() }
            return n.takeIf { Regex("""\+?[0-9]{1,20}""").matches(it) }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class CallsModule {
    @Binds @IntoSet
    abstract fun handler(h: CallsHandler): FeatureHandler
}
