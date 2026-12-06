package com.aiyu.relay.core.link

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.provider.Settings
import com.aiyu.relay.core.NativeCore
import com.aiyu.relay.core.data.B64
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.data.PROTOCOL_VERSION
import com.aiyu.relay.core.data.cleanName
import com.aiyu.relay.core.data.fingerprint
import com.aiyu.relay.core.data.plausibleHost
import com.aiyu.relay.core.model.AppEnv
import com.aiyu.relay.core.model.Computer
import com.aiyu.relay.core.model.ComputerView
import com.aiyu.relay.core.model.LinkState
import com.aiyu.relay.core.model.PairError
import com.aiyu.relay.core.model.PairSecret
import com.aiyu.relay.core.model.PairTarget
import com.aiyu.relay.core.model.RefuseReason
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

sealed interface PairResult {
    /** [phoneFingerprint] is what the computer shows; [computerFingerprint] is in its Settings. */
    data class Paired(val name: String, val phoneFingerprint: String, val computerFingerprint: String) : PairResult
    data class Failed(val error: PairError) : PairResult
}

sealed interface ProbeResult {
    data class Found(val target: PairTarget) : ProbeResult
    data object Unreachable : ProbeResult
    data object LocalNetworkDenied : ProbeResult
}

/**
 * Every computer link on this phone. [start] and [stop] follow `RelayService`;
 * pairing works whether or not it runs.
 */
@Singleton
class LinkManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: Vault,
    private val handlers: Set<@JvmSuppressWildcards FeatureHandler>,
    private val discovery: Discovery,
    private val env: AppEnv,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val links = ConcurrentHashMap<String, DeviceLink>()
    private val watchers = ConcurrentHashMap<String, Job>()
    private val states = MutableStateFlow<Map<String, LinkState>>(emptyMap())
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private val _pings = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Computer names that sent a user-initiated ping (`{"user":true}`). */
    val pings: SharedFlow<String> = _pings.asSharedFlow()
    private var discoveryWatch: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Paired computers with their link state; null until the vault has loaded. */
    val computers: StateFlow<List<ComputerView>?> = combine(vault.data, states) { d, s ->
        d?.computers?.map { ComputerView(it, s[it.id] ?: LinkState.Offline) }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    val deviceName: String by lazy {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    private val appVersion: String by lazy {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()
    }

    /** This phone's key fingerprint, as computers show it. */
    suspend fun phoneFingerprint(): String = withContext(Dispatchers.Default) {
        val sk = B64.decode(vault.ready().identity.secretKey) ?: return@withContext "—"
        NativeCore.publicKey(sk)?.let(::fingerprint) ?: "—"
    }

    /** The port a computer listens on unless told otherwise (9438 in the dev flavor, the desktop's dev profile). */
    val defaultPort: Int = env.defaultPort

    /** The dev flavor prefills loopback (`adb reverse`) in the manual address input; prod starts empty. */
    val defaultManualAddress: String = if (env.dev) "127.0.0.1" else ""

    /**
     * Asks a computer at [addr] who it is (`GET /info`), for pairing by typed code
     * when mDNS cannot see it. The answer is unauthenticated; the code is mixed into
     * the keys, so a forged key cannot pair (doc 06 §2).
     */
    suspend fun probe(addr: String, port: Int): ProbeResult = withContext(Dispatchers.IO) {
        if (!plausibleHost(addr)) return@withContext ProbeResult.Unreachable
        try {
            val found = relayHttp.newBuilder().readTimeout(5, java.util.concurrent.TimeUnit.SECONDS).build().newCall(Request.Builder().url("https://${hostPort(addr, port)}/info").build()).execute().use { r ->
                val o = WireJson.parseToJsonElement(r.body!!.string().take(4096)).jsonObject
                val id = o.str("id")?.takeIf { it.isNotBlank() && it.length <= 64 } ?: return@use null
                val k = o.str("k")?.takeIf { B64.decode(it)?.size == 32 } ?: return@use null
                if (o.str("v") != PROTOCOL_VERSION.toString()) return@use null
                PairTarget(id, cleanName(o.str("n")), k, listOf(addr), port)
            }
            if (found != null) ProbeResult.Found(found) else ProbeResult.Unreachable
        } catch (t: Throwable) {
            // *verify* (S7): LAN probe fails without ACCESS_LOCAL_NETWORK on Android 17 (loopback stays allowed).
            val denied = isLocalNetworkPermissionError(t) ||
                (Build.VERSION.SDK_INT >= LOCAL_NETWORK_API && !context.hasLocalNetworkPermission() && !isLoopbackAddress(addr))
            if (denied) ProbeResult.LocalNetworkDenied else ProbeResult.Unreachable
        }
    }

    @Synchronized
    fun start() {
        if (_running.value) return
        _running.value = true
        scope.launch { vault.ready().computers.forEach(::open) }
        discovery.acquire()
        // A computer that moved to a new address or woke up is found again by mDNS.
        discoveryWatch = scope.launch {
            discovery.found.collect { found ->
                val known = vault.ready().computers
                found.values.forEach { t ->
                    val c = known.firstOrNull { it.id == t.id && it.pk == t.pk } ?: return@forEach
                    val addrs = (t.addrs + c.addrs).distinct().take(8)
                    val changed = addrs != c.addrs || t.port != c.port
                    if (changed) {
                        vault.update { d -> d.copy(computers = d.computers.map { if (it.id == c.id) it.copy(addrs = addrs, port = t.port) else it }) }
                    }
                    links[c.id]?.let { link ->
                        if (changed) link.updateAddresses(addrs, t.port)
                        val s = link.state.value
                        if (s !is LinkState.Online && s !is LinkState.Refused) link.retry()
                    }
                }
            }
        }
        // Reset reconnect backoff immediately when Wi-Fi / network changes (doc 05 §2).
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm != null) {
            var seenInitial = false
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (!seenInitial) {
                        seenInitial = true
                        return
                    }
                    reconnectOffline()
                }
            }
            val req = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            if (runCatching { cm.registerNetworkCallback(req, cb) }.isSuccess) {
                networkCallback = cb
            }
        }
    }

    @Synchronized
    fun stop() {
        if (!_running.value) return
        _running.value = false
        discoveryWatch?.cancel()
        networkCallback?.let { cb ->
            runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        discovery.release()
        links.values.forEach(DeviceLink::stop)
        links.clear()
        watchers.values.forEach(Job::cancel)
        watchers.clear()
        states.value = emptyMap()
    }

    fun reconnect(id: String) {
        links[id]?.retry()
    }

    /** Every runtime permission the installed features ask for, in a stable order. */
    val featurePermissions: List<String> by lazy { handlers.flatMap { it.permissions }.distinct().sorted() }

    /** App resume: reset backoff and let features resend permission-dependent data. */
    fun onAppForeground() {
        reconnectOffline()
        scope.launch { handlers.forEach { runCatching { it.onAppForeground() } } }
    }

    /** Retry any offline/paused links immediately (on app resume or network change, doc 05 §2). */
    fun reconnectOffline() {
        if (!_running.value) return
        discovery.refreshPermission()
        links.values.forEach { link ->
            val s = link.state.value
            if (s is LinkState.Offline || s is LinkState.Paused) link.retry()
        }
    }

    /** Send a user-initiated ping to a connected computer; returns round-trip time in ms, or null. */
    suspend fun ping(id: String): Long? = links[id]?.ping()

    /** Re-check `ACCESS_LOCAL_NETWORK` after a permission prompt; restarts discovery and blocked links (*verify*, S7). */
    fun onLocalNetworkPermissionChanged() {
        discovery.refreshPermission()
        if (context.hasLocalNetworkPermission()) {
            links.values.filter { it.state.value == LinkState.Refused(RefuseReason.LocalNetwork) }.forEach(DeviceLink::retry)
        }
    }

    /** Forget a computer: tell it, if it is online, then drop the link and the pinned key. */
    fun forget(id: String) {
        links.remove(id)?.unpair()
        watchers.remove(id)?.cancel()
        states.update { it - id }
        vault.update { d -> d.copy(computers = d.computers.filterNot { it.id == id }) }
    }

    /** First contact with [target] using a one-time [secret]; the computer must be showing its pairing code. */
    suspend fun pair(target: PairTarget, secret: PairSecret): PairResult {
        val identity = vault.ready().identity
        val result = CompletableDeferred<PairResult>()
        lateinit var link: DeviceLink
        link = DeviceLink(target, identity, deviceName, appVersion, scope, handlers, secret, { context.hasLocalNetworkPermission() }) { ev ->
            when (ev) {
                is LinkEvent.Welcome -> scope.launch {
                    val c = Computer(target.id, target.name, target.pk, listOf(ev.addr) + (target.addrs - ev.addr), target.port, lastSeen = now())
                    vault.update { d -> d.copy(computers = d.computers.filterNot { it.id == c.id } + c) }
                    result.complete(PairResult.Paired(target.name, phoneFingerprint(), fingerprint(target.pk)))
                    adopt(link)
                }
                is LinkEvent.PairFailed -> result.complete(PairResult.Failed(ev.error))
                LinkEvent.Revoked -> result.complete(PairResult.Failed(PairError.WrongCode))
                is LinkEvent.Pinged -> _pings.tryEmit(ev.hostName)
            }
        }
        link.start()
        return result.await()
    }

    /** A freshly paired link stays up when the service runs; otherwise the service opens its own later. */
    @Synchronized
    private fun adopt(link: DeviceLink) {
        if (!_running.value) {
            link.stop()
            return
        }
        links.remove(link.computerId)?.stop()
        links[link.computerId] = link
        watch(link)
    }

    @Synchronized
    private fun open(c: Computer) {
        if (!_running.value || links.containsKey(c.id)) return
        scope.launch {
            val identity = vault.ready().identity
            val link = DeviceLink(PairTarget(c.id, c.name, c.pk, c.addrs, c.port), identity, deviceName, appVersion, scope, handlers, hasLocalNetworkPermission = { context.hasLocalNetworkPermission() }) { ev ->
                when (ev) {
                    is LinkEvent.Welcome -> vault.update { d ->
                        d.copy(computers = d.computers.map { if (it.id == c.id) it.copy(addrs = listOf(ev.addr) + (it.addrs - ev.addr), lastSeen = now()) else it })
                    }
                    // The computer forgot this phone: keep the card so the person sees why, marked not trusted.
                    LinkEvent.Revoked -> {}
                    is LinkEvent.PairFailed -> {}
                    is LinkEvent.Pinged -> _pings.tryEmit(ev.hostName)
                }
            }
            synchronized(this@LinkManager) {
                if (!_running.value || links.putIfAbsent(c.id, link) != null) return@launch
            }
            watch(link)
            link.start()
        }
    }

    private fun watch(link: DeviceLink) {
        watchers.remove(link.computerId)?.cancel()
        watchers[link.computerId] = scope.launch {
            var was: LinkState? = null
            link.state.collect { s ->
                states.update { it + (link.computerId to s) }
                // Last seen is "now" while online; stamp it at the moment the link drops.
                if (was is LinkState.Online && s !is LinkState.Online) {
                    val id = link.computerId
                    vault.update { d -> d.copy(computers = d.computers.map { if (it.id == id) it.copy(lastSeen = now()) else it }) }
                }
                was = s
            }
        }
    }

    private fun now() = System.currentTimeMillis()
}
