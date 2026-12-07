package com.aiyu.relay.feature.screen

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowManager
import androidx.core.content.IntentCompat
import java.security.SecureRandom
import kotlin.math.max
import kotlin.math.roundToInt
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

/**
 * Captures the screen (MediaProjection) into a hardware H.264 encoder and sends
 * each access unit as one binary chunk of kind 2 (doc 05 §3): offset = presentation
 * time in µs, payload = Annex-B, SPS/PPS in front of every key frame. When the
 * socket backs up, frames are dropped until a fresh key frame, so latency stays low.
 * No audio is captured (hard rule 1).
 */
class MirrorService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    @Volatile private var live = false
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish("ended")
            return START_NOT_STICKY
        }
        // Android requires the mediaProjection foreground service before the grant is used.
        startForeground(NOTE_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        running = true
        val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        if (live || data == null || Session.link == null || !start(code, data)) {
            if (!live) finish("error")
        }
        return START_NOT_STICKY
    }

    private fun start(code: Int, data: Intent): Boolean = runCatching {
        val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data) ?: return false
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = finish("ended")
        }, main)
        val (w, h, dpi) = size(Session.max)
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, (w * h * 4).coerceIn(1_000_000, 8_000_000))
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            // Constrained Baseline: what the desktop's OpenH264 decodes.
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codec = c
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = c.createInputSurface()
        c.start()
        display = p.createVirtualDisplay("Relay", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)
        live = true
        Session.started(w, h)
        drain = Thread({ pump(c) }, "relay-screen").apply { start() }
        true
    }.getOrElse { false }

    /** The screen scaled so its long side is at most [max], in multiples of 16 (encoder friendly). */
    private fun size(max: Int): Triple<Int, Int, Int> {
        val d = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val ctx = createDisplayContext(d)
        val b = ctx.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val scale = minOf(1f, max.toFloat() / max(b.width(), b.height()))
        val w = ((b.width() * scale / 16).roundToInt() * 16).coerceAtLeast(16)
        val h = ((b.height() * scale / 16).roundToInt() * 16).coerceAtLeast(16)
        return Triple(w, h, ctx.resources.configuration.densityDpi)
    }

    private fun pump(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val id = ByteArray(16).also { SecureRandom().nextBytes(it) }
        var config: ByteArray? = null
        var needKey = false
        var lastAsk = 0L
        while (live) {
            val i = runCatching { c.dequeueOutputBuffer(info, 100_000) }.getOrElse { break }
            if (i < 0) continue
            val bytes = ByteArray(info.size)
            c.getOutputBuffer(i)?.apply { position(info.offset); get(bytes) }
            runCatching { c.releaseOutputBuffer(i, false) }
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                config = bytes
                continue
            }
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            val unit = if (key && config != null) config + bytes else bytes
            val link = Session.link ?: break
            val backedUp = link.queuedBytes > MAX_QUEUED || unit.size > MAX_UNIT
            if (backedUp || (needKey && !key)) {
                needKey = true
                val now = SystemClock.elapsedRealtime()
                if (!backedUp && now - lastAsk > 500) {
                    lastAsk = now
                    runCatching { c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
                }
                continue
            }
            needKey = false
            if (!link.sendChunk(KIND, id, info.presentationTimeUs, unit, unit.size)) break
        }
        if (live) main.post { finish("ended") }
    }

    private fun finish(reason: String) {
        live = false
        runCatching { display?.release() }
        display = null
        runCatching { drain?.join(500) }
        drain = null
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        codec = null
        val p = projection
        projection = null
        runCatching { p?.stop() }
        Session.stopped(reason)
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (live) finish("ended")
        super.onDestroy()
    }

    private fun notification(): Notification {
        ScreenHandler.channel(this)
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, MirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val computer = Session.link?.computerName.orEmpty()
        return Notification.Builder(this, ScreenHandler.CHANNEL_ON)
            .setSmallIcon(L.drawable.ic_stat_relay)
            .setContentTitle(getString(S.string.screen_sharing_title, computer))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(S.string.screen_stop), stop).build())
            .build()
    }

    companion object {
        private const val KIND = 2
        private const val NOTE_ID = 0x5c4ef
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val ACTION_STOP = "com.aiyu.relay.screen.STOP"
        /** One binary chunk carries at most 256 KiB of payload (doc 05 §3); a bigger unit is dropped. */
        private const val MAX_UNIT = 256 * 1024
        private const val MAX_QUEUED = 1L shl 20

        @Volatile internal var running = false

        internal fun intent(context: Context, code: Int, data: Intent) =
            Intent(context, MirrorService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)

        internal fun stop(context: Context) {
            if (running) context.startService(Intent(context, MirrorService::class.java).setAction(ACTION_STOP))
        }
    }
}
