package com.aiyu.relay.feature.screen

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle

/**
 * Invisible: shows Android's "Share your screen" dialog (whole screen only), then hands the grant to [MirrorService]. Opening the
 * requested app happens here, while this activity is in the foreground.
 */
class ShareScreenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        getSystemService(NotificationManager::class.java).cancel(ScreenHandler.PROMPT_ID)
        if (savedInstanceState != null) return
        if (Session.link == null) return finish()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        // Whole screen only: apps opened from the computer must show in its window, and one-app
        // sharing goes black whenever that app leaves the screen. Android 14+ offers the choice.
        val ask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        @Suppress("DEPRECATION")
        startActivityForResult(ask, REQUEST)
    }

    @Deprecated("Activity result API needs androidx.activity; this one-shot screen does not")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST) return
        if (resultCode == RESULT_OK && data != null && Session.link != null) {
            startForegroundService(MirrorService.intent(this, resultCode, data))
            Session.pkg?.let { ScreenHandler.openApp(this, it) }
        } else {
            Session.stopped("denied")
        }
        Session.pkg = null
        finish()
    }

    private companion object {
        const val REQUEST = 1
    }
}
