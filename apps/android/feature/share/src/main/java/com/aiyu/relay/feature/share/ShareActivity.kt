package com.aiyu.relay.feature.share

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.widget.Toast
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutManagerCompat
import com.aiyu.relay.core.link.FeatureLink
import dagger.hilt.android.EntryPointAccessors
import com.aiyu.relay.core.strings.R as S

/**
 * The share sheet's "Send to computer", "Open on computer" and direct-share
 * entries (doc 08 §6): picks the computer, hands what was shared to
 * [ShareHandler] while the read grant is alive, and closes.
 */
class ShareActivity : Activity() {
    private val handler by lazy { EntryPointAccessors.fromApplication(applicationContext, ShareEntryPoint::class.java).share() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val links = handler.connected().sortedBy { it.computerName }
        if (links.isEmpty()) return close(getString(S.string.share_offline))
        val wanted = intent.getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)?.removePrefix(ShareHandler.SHORTCUT_PREFIX)
        val pick = links.firstOrNull { it.computerId == wanted } ?: links.singleOrNull()
        if (pick != null) return send(pick)
        AlertDialog.Builder(ContextThemeWrapper(this, android.R.style.Theme_DeviceDefault_DayNight))
            .setTitle(S.string.share_pick_computer)
            .setItems(links.map { it.computerName }.toTypedArray()) { _, i -> send(links[i]) }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun send(link: FeatureLink) {
        val uris = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        }
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.takeIf { it.isNotBlank() }
        val name = link.computerName
        val msg = when {
            uris.isNotEmpty() -> if (handler.sendFiles(link, uris) > 0) getString(S.string.share_sending, name) else getString(S.string.share_nothing)
            text != null && webUrl(text) != null -> getString(S.string.share_link_sent, name).takeIf { handler.sendUrl(link, webUrl(text)!!) }
            text != null && text.toByteArray().size <= MAX_TEXT -> getString(S.string.share_text_sent, name).takeIf { handler.sendText(link, text) }
            else -> getString(S.string.share_nothing)
        }
        close(msg ?: getString(S.string.share_offline))
    }

    private fun close(msg: String) {
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        finish()
    }

    private companion object {
        const val MAX_TEXT = 256 * 1024
    }
}
