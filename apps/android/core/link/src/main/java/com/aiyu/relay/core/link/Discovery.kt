package com.aiyu.relay.core.link

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.aiyu.relay.core.data.B64
import com.aiyu.relay.core.data.cleanName
import com.aiyu.relay.core.data.plausibleHost
import com.aiyu.relay.core.model.PairTarget
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Computers announcing `_relay._tcp` (TXT `v`, `id`, `n`, `k`; doc 05 §1).
 * Reference counted: browsing runs only while someone holds it.
 */
@Singleton
class Discovery @Inject constructor(@ApplicationContext context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
    private var lock: WifiManager.MulticastLock? = null
    private val resolver = Executors.newSingleThreadExecutor()
    private val _found = MutableStateFlow<Map<String, PairTarget>>(emptyMap())
    val found: StateFlow<Map<String, PairTarget>> = _found.asStateFlow()
    private var listener: NsdManager.DiscoveryListener? = null
    private var holders = 0

    @Synchronized
    fun acquire() {
        if (holders++ > 0) return
        lock = wifi?.createMulticastLock("relay")?.apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = resolve(info)
            override fun onServiceLost(info: NsdServiceInfo) {
                _found.update { m -> m.filterValues { it.name != info.serviceName } }
            }
        }
        listener = l
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    @Synchronized
    fun release() {
        if (holders == 0 || --holders > 0) return
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        lock?.release()
        lock = null
        _found.value = emptyMap()
    }

    // shortcut: resolveService is deprecated on API 34+ in favour of registerServiceInfoCallback; it still works on 31-37.
    @Suppress("DEPRECATION")
    private fun resolve(info: NsdServiceInfo) = resolver.execute {
        val done = CountDownLatch(1)
        nsd.resolveService(
            info,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, errorCode: Int) = done.countDown()
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val attr = i.attributes.mapValues { (_, v) -> v?.decodeToString().orEmpty() }
                    val id = attr["id"].orEmpty()
                    val pk = attr["k"].orEmpty()
                    val addrs = (if (Build.VERSION.SDK_INT >= 34) i.hostAddresses.mapNotNull { it.hostAddress } else listOfNotNull(i.host?.hostAddress))
                        .filter { plausibleHost(it) && '%' !in it }
                    if (id.isNotEmpty() && B64.decode(pk)?.size == 32 && addrs.isNotEmpty()) {
                        val t = PairTarget(id, cleanName(attr["n"]?.ifEmpty { null } ?: i.serviceName), pk, addrs.sortedBy { ':' in it }, i.port)
                        _found.update { it + (id to t) }
                    }
                    done.countDown()
                }
            },
        )
        // One resolve at a time: concurrent resolves fail on several OEM builds.
        done.await(5, TimeUnit.SECONDS)
    }

    private companion object {
        const val SERVICE = "_relay._tcp"
    }
}
