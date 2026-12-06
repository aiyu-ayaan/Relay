package com.aiyu.relay.feature.battery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.frame
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * `battery.state` (doc 05): sends level and charging to every connected
 * computer on connect and whenever either changes. Listens to the battery only
 * while at least one computer is connected.
 */
@Singleton
class BatteryHandler @Inject constructor(@ApplicationContext private val context: Context) : FeatureHandler {
    override val cap = "battery"
    private val links = ConcurrentHashMap<String, FeatureLink>()
    @Volatile private var last: Pair<Int, Boolean>? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val now = read(intent) ?: return
            if (now == last) return
            last = now
            links.values.forEach { send(it, now) }
        }
    }

    override fun onConnected(link: FeatureLink) {
        val first = synchronized(this) { links.isEmpty().also { links[link.computerId] = link } }
        // The battery broadcast is sticky: registering returns the current state at once.
        val sticky = if (first) {
            context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }
        sticky?.let(::read)?.let { last = it; send(link, it) }
    }

    override fun onDisconnected(link: FeatureLink) {
        synchronized(this) {
            if (links.remove(link.computerId, link) && links.isEmpty()) runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private fun read(i: Intent): Pair<Int, Boolean>? {
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return null
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return (level * 100 / scale).coerceIn(0, 100) to charging
    }

    private fun send(link: FeatureLink, s: Pair<Int, Boolean>) {
        val (level, charging) = s
        link.send(
            frame(
                "battery.state",
                JsonObject(mapOf("level" to JsonPrimitive(level), "charging" to JsonPrimitive(charging), "low" to JsonPrimitive(level <= LOW && !charging))),
            ),
        )
    }

    private companion object {
        const val LOW = 15
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class BatteryModule {
    @Binds @IntoSet
    abstract fun handler(h: BatteryHandler): FeatureHandler
}
