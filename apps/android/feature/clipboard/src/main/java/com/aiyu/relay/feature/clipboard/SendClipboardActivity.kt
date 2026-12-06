package com.aiyu.relay.feature.clipboard

import android.app.Activity
import android.content.ClipboardManager
import android.widget.Toast
import dagger.hilt.android.EntryPointAccessors
import com.aiyu.relay.core.strings.R as S

/**
 * Invisible for one frame: Android hands the clipboard only to the focused app,
 * so this reads it once the window has focus, sends it and closes (doc 08 §6).
 */
class SendClipboardActivity : Activity() {
    private var done = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || done) return
        done = true
        val handler = EntryPointAccessors.fromApplication(applicationContext, ClipboardEntryPoint::class.java).clipboard()
        val text = getSystemService(ClipboardManager::class.java)?.primaryClip
            ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        val msg = when {
            !handler.connected -> S.string.clip_offline
            text.isEmpty() -> S.string.clip_empty
            !ClipboardHandler.fits(text) -> S.string.clip_too_large
            handler.send(text) == 0 -> S.string.clip_offline
            else -> S.string.clip_sent
        }
        Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
        finish()
    }
}
