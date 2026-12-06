package com.aiyu.relay.feature.calls

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * The phone's call state, live (`calls.state`), and the commands a computer may
 * send about the current call. The audio never leaves the phone this way: moving
 * it to the computer is Bluetooth HFP's job (hard rule 1, doc 07).
 */
internal class LiveCall(private val context: Context, private val handler: Handler, private val onState: (JsonObject) -> Unit) {
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val telecom = context.getSystemService(TelecomManager::class.java)
    private var listening = false
    private var state = "idle"
    private var number = ""
    private var dir = "in"

    // shortcut: the deprecated PhoneStateListener is the only call-state API that still hands a non-dialer app the
    // number (with READ_CALL_LOG); TelephonyCallback does not. Upgrade if Android removes it.
    @Suppress("DEPRECATION")
    private val listener = object : PhoneStateListener(handler::post) {
        @Deprecated("Deprecated in Java")
        override fun onCallStateChanged(s: Int, phoneNumber: String?) = update(s, phoneNumber.orEmpty())
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    fun start() {
        if (listening || !granted(Manifest.permission.READ_PHONE_STATE)) return
        listening = runCatching { telephony.listen(listener, PhoneStateListener.LISTEN_CALL_STATE) }.isSuccess
    }

    @Suppress("DEPRECATION")
    fun stop() {
        if (!listening) return
        runCatching { telephony.listen(listener, PhoneStateListener.LISTEN_NONE) }
        listening = false
    }

    /** The state now, for a computer that just connected. */
    fun current() = body()

    private fun update(s: Int, phoneNumber: String) {
        val next = when (s) {
            TelephonyManager.CALL_STATE_RINGING -> "ringing"
            TelephonyManager.CALL_STATE_OFFHOOK -> "offhook"
            else -> "idle"
        }
        if (next == "ringing") dir = "in" else if (next == "offhook" && state == "idle") dir = "out"
        if (phoneNumber.isNotEmpty()) number = phoneNumber
        if (next == state && phoneNumber.isEmpty()) return
        state = next
        onState(body())
        if (next == "idle") number = ""
    }

    private fun body() = JsonObject(
        mapOf(
            "state" to JsonPrimitive(state),
            "number" to JsonPrimitive(number),
            "name" to JsonPrimitive(name(number)),
            "dir" to JsonPrimitive(dir),
        ),
    )

    private fun name(number: String): String {
        if (number.isEmpty() || !granted(Manifest.permission.READ_CONTACTS)) return ""
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return runCatching {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull().orEmpty()
    }

    /** `answer` (on the phone), `decline` or `hangup`. Needs ANSWER_PHONE_CALLS; otherwise nothing happens. */
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun command(cmd: String) {
        if (!granted(Manifest.permission.ANSWER_PHONE_CALLS)) return
        // *verify* (S10): acceptRingingCall/endCall are deprecated for non-dialers but still honoured on API 37.
        runCatching {
            when (cmd) {
                "answer" -> if (state == "ringing") telecom.acceptRingingCall()
                "decline", "hangup" -> if (state != "idle") telecom.endCall()
            }
        }
    }
}
