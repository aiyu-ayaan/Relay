package com.aiyu.relay.feature.remote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.HandlerThread
import android.os.VibrationEffect
import android.os.VibratorManager
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import dagger.Binds
import dagger.Module
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import com.aiyu.relay.core.link.R as L
import com.aiyu.relay.core.strings.R as S

/**
 * `find.ring` / `find.stop` both ways (doc 05 §5). A computer rings this phone
 * on the alarm stream at full volume, so it sounds on silent and in Do Not
 * Disturb; the phone rings a computer from the Control screen. Whichever side
 * stops first tells the other.
 */
@Singleton
class FindHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "find"
    private val links = ConcurrentHashMap<String, FeatureLink>()
    // Player work (prepare reads the ringtone file) stays off the main thread.
    private val worker = Handler(HandlerThread("relay-find").apply { start() }.looper)
    private val _ringing = MutableStateFlow<Set<String>>(emptySet())

    /** Computers this phone is ringing right now. */
    val ringing: StateFlow<Set<String>> = _ringing.asStateFlow()

    // Touched only on [worker].
    private var player: MediaPlayer? = null
    private var ringer: FeatureLink? = null
    private var savedVolume = -1

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
    }

    override fun onDisconnected(link: FeatureLink) {
        if (links.remove(link.computerId, link)) _ringing.update { it - link.computerId }
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        when (frame.t) {
            RING -> worker.post { startRinging(link) }
            STOP -> {
                _ringing.update { it - link.computerId }
                worker.post { if (ringer?.computerId == link.computerId) stopRinging(tellComputer = false) }
            }
        }
    }

    /** Rings [computerId]; false when it is not connected. */
    fun ring(computerId: String): Boolean {
        val link = links[computerId] ?: return false
        if (!link.send(frame(RING, JsonObject(emptyMap())))) return false
        _ringing.update { it + computerId }
        // The computer gives up after 30 s and says so; this covers a link that drops meanwhile.
        worker.postDelayed({ _ringing.update { it - computerId } }, REMOTE_TIMEOUT_MS)
        return true
    }

    fun stopRemote(computerId: String) {
        links[computerId]?.send(frame(STOP, JsonObject(emptyMap())))
        _ringing.update { it - computerId }
    }

    /** The person found the phone: stop and tell the computer that rang it. */
    fun stopLocal() = worker.post { stopRinging(tellComputer = true) }

    private fun startRinging(link: FeatureLink) {
        ringer = link
        notifyRinging(link.computerName)
        if (player != null) return
        val audio = context.getSystemService(AudioManager::class.java)
        savedVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0) }
        val uri = RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getActualDefaultRingtoneUri(context, RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        player = runCatching {
            MediaPlayer().apply {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
        }.getOrNull()
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
            ?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 800, 600), 0), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        worker.removeCallbacks(autoStop)
        worker.postDelayed(autoStop, LOCAL_TIMEOUT_MS)
    }

    private val autoStop = Runnable { stopRinging(tellComputer = true) }

    private fun stopRinging(tellComputer: Boolean) {
        worker.removeCallbacks(autoStop)
        player?.runCatching { stop(); release() }
        player = null
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.cancel()
        if (savedVolume >= 0) {
            runCatching { context.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, savedVolume, 0) }
            savedVolume = -1
        }
        context.getSystemService(NotificationManager::class.java).cancel(NOTE_ID)
        val link = ringer
        ringer = null
        if (tellComputer) link?.send(frame(STOP, JsonObject(emptyMap())))
    }

    private fun notifyRinging(computer: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(S.string.channel_find), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    description = context.getString(S.string.channel_find_detail)
                    setSound(null, null)
                },
        )
        val stop = PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, StopRingReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(L.drawable.ic_stat_relay)
            .setContentTitle(context.getString(S.string.find_ringing_title))
            .setContentText(context.getString(S.string.find_ringing_text, computer))
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setContentIntent(stop)
            .setDeleteIntent(stop)
            .addAction(Notification.Action.Builder(null, context.getString(S.string.find_stop), stop).build())
            .build()
        runCatching { nm.notify(NOTE_ID, n) }
    }

    companion object {
        const val RING = "find.ring"
        const val STOP = "find.stop"
        private const val CHANNEL = "find"
        private const val NOTE_ID = 4100
        private const val LOCAL_TIMEOUT_MS = 60_000L
        private const val REMOTE_TIMEOUT_MS = 35_000L
    }
}

/** The ringing notification's Stop action, tap and swipe-away. */
class StopRingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        EntryPointAccessors.fromApplication(context.applicationContext, RemoteEntryPoint::class.java).find().stopLocal()
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface RemoteEntryPoint {
    fun find(): FindHandler
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class RemoteModule {
    @Binds @IntoSet
    abstract fun find(h: FindHandler): FeatureHandler

    @Binds @IntoSet
    abstract fun commands(h: CommandsHandler): FeatureHandler

    @Binds @IntoSet
    abstract fun lock(h: LockHandler): FeatureHandler
}
