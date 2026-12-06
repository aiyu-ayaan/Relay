package com.aiyu.relay.core.link

import android.os.Build
import android.os.SystemClock
import com.aiyu.relay.core.NativeCore
import com.aiyu.relay.core.data.B64
import com.aiyu.relay.core.data.Identity
import com.aiyu.relay.core.data.PROTOCOL_VERSION
import com.aiyu.relay.core.model.LinkState
import com.aiyu.relay.core.model.PairError
import com.aiyu.relay.core.model.PairSecret
import com.aiyu.relay.core.model.PairTarget
import com.aiyu.relay.core.model.RefuseReason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** What a link reports to its manager besides its [DeviceLink.state]. */
internal sealed interface LinkEvent {
    /** The computer proved its key; [addr] is the address that worked. */
    data class Welcome(val hostName: String, val addr: String) : LinkEvent
    data object Revoked : LinkEvent
    data class PairFailed(val error: PairError) : LinkEvent
    /** The computer sent a user-initiated ping (`{"user":true}`). */
    data class Pinged(val hostName: String) : LinkEvent
}

/**
 * One phone-to-computer link (doc 05 §3, doc 06 §3). Tries each known address
 * in turn and reconnects with backoff until [stop]. With a [pairing] secret it
 * pairs on first contact, and gives up instead of retrying when that fails.
 */
internal class DeviceLink(
    target: PairTarget,
    private val identity: Identity,
    private val deviceName: String,
    private val appVersion: String,
    private val scope: CoroutineScope,
    private val handlers: Collection<FeatureHandler>,
    private var pairing: PairSecret? = null,
    private val hasLocalNetworkPermission: () -> Boolean = { true },
    private val onEvent: (LinkEvent) -> Unit,
) : FeatureLink {
    @Volatile var target: PairTarget = target
        private set
    override val computerId: String get() = target.id

    private val _state = MutableStateFlow<LinkState>(LinkState.Offline)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private var ws: WebSocket? = null
    /** Native session handle; only touched under [lock] so it is never used after free. */
    private var session = 0L
    private val lock = Any()
    private var loop: Job? = null
    @Volatile private var stopped = true
    private var active: List<FeatureHandler> = emptyList()
    private val nextReqId = AtomicLong(1)
    private val pendingPings = ConcurrentHashMap<Long, CompletableDeferred<Unit>>()

    fun updateAddresses(addrs: List<String>, port: Int) {
        target = target.copy(addrs = addrs, port = port)
    }

    @Synchronized
    fun start() {
        if (!stopped) return
        stopped = false
        loop = scope.launch { run() }
    }

    @Synchronized
    fun stop() {
        stopped = true
        loop?.cancel()
        ws?.close(1000, null)
        cleanup(LinkState.Offline)
    }

    /** Reconnect now instead of waiting out the backoff. */
    fun retry() {
        stop()
        start()
    }

    private suspend fun run() {
        var backoff = 1_000L
        while (!stopped) {
            var reachedAny = false
            var permissionDenied = false
            for (addr in target.addrs.distinct()) {
                if (stopped) return
                when (attempt(addr)) {
                    Attempt.Final -> return
                    Attempt.WasOnline -> { backoff = 1_000L; reachedAny = true }
                    Attempt.Reached -> reachedAny = true
                    Attempt.LocalNetworkDenied -> permissionDenied = true
                    Attempt.Unreachable -> {}
                }
            }
            if (!reachedAny && permissionDenied) {
                // *verify* (S7): stop reconnecting when LAN access is blocked by ACCESS_LOCAL_NETWORK denial.
                if (pairing != null) {
                    onEvent(LinkEvent.PairFailed(PairError.LocalNetworkDenied))
                } else {
                    _state.value = LinkState.Refused(RefuseReason.LocalNetwork)
                }
                stopped = true
                return
            }
            if (pairing != null) {
                // A pairing attempt is one shot: report and stop.
                if (!reachedAny) onEvent(LinkEvent.PairFailed(PairError.Unreachable))
                stopped = true
                return
            }
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(if (_state.value == LinkState.Paused) 60_000L else 30_000L)
        }
    }

    private enum class Attempt { Unreachable, Reached, WasOnline, LocalNetworkDenied, Final }

    /** One connection to one address; returns when it closes. */
    private suspend fun attempt(addr: String): Attempt {
        if (_state.value !is LinkState.Paused) _state.value = LinkState.Connecting
        val done = CompletableDeferred<Attempt>()
        val req = runCatching { Request.Builder().url("wss://${hostPort(addr, target.port)}/ws").build() }.getOrNull()
            ?: return Attempt.Unreachable
        val eph = NativeCore.keypair()
        val staticSk = B64.decode(identity.secretKey) ?: return Attempt.Final
        val staticPk = NativeCore.publicKey(staticSk) ?: return Attempt.Final
        var helloText = ""
        var accepted = false
        var online = false

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val mode = when (pairing) {
                    is PairSecret.Token -> "pair_qr"
                    is PairSecret.Code -> "pair_code"
                    null -> "resume"
                }
                helloText = WireJson.encodeToString(
                    ClientHello.serializer(),
                    ClientHello(PROTOCOL_VERSION, mode, identity.deviceId, deviceName, B64.encode(staticPk), B64.encode(eph.copyOfRange(32, 64))),
                )
                webSocket.send(helloText)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                when (val sh = parseServerHello(text)) {
                    is ServerHello.Reject -> {
                        refused(sh.reason)
                        done.complete(if (sh.reason == "paused" && pairing == null) Attempt.Reached else Attempt.Final)
                        webSocket.close(1000, null)
                    }
                    is ServerHello.Accept -> {
                        // Another computer now answers this address (reinstall, DHCP reuse): not ours, try the next.
                        if (pairing == null && sh.hostId != target.id) {
                            done.complete(Attempt.Unreachable)
                            webSocket.close(1000, null)
                            return
                        }
                        accepted = true
                        val psk = when (val p = pairing) {
                            is PairSecret.Token -> p.bytes
                            is PairSecret.Code -> NativeCore.codePsk(p.code)
                            null -> ByteArray(32)
                        }
                        val t = NativeCore.transcript(helloText.encodeToByteArray(), text.encodeToByteArray())
                        val remoteEph = B64.decode(sh.ephPk) ?: ByteArray(0)
                        val pinned = B64.decode(target.pk) ?: ByteArray(0)
                        val h = NativeCore.sessionNew(staticSk, eph.copyOfRange(0, 32), pinned, remoteEph, psk, t)
                        eph.fill(0)
                        synchronized(lock) { session = h }
                        if (h == 0L) {
                            webSocket.close(1002, null)
                            return
                        }
                        val caps = JsonArray(handlers.map { JsonPrimitive(it.cap) })
                        sendFrame(
                            webSocket,
                            Frame(
                                T.HELLO,
                                JsonObject(
                                    mapOf(
                                        "proto" to JsonPrimitive(PROTOCOL_VERSION),
                                        "app" to JsonPrimitive("relay-android/$appVersion"),
                                        "os" to JsonPrimitive("android-${Build.VERSION.RELEASE}"),
                                        "caps" to caps,
                                    ),
                                ),
                            ),
                        )
                    }
                    null -> webSocket.close(1002, null)
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val pt = synchronized(lock) { if (session == 0L) null else NativeCore.open(session, bytes.toByteArray()) }
                // Authenticated cleartext that is not JSON is a binary chunk for the feature owning its kind.
                val chunk = if (online) pt?.let(Chunk::decode) else null
                if (chunk != null) {
                    active.firstOrNull { it.chunkKind == chunk.kind }?.let { runCatching { it.onChunk(this@DeviceLink, chunk) } }
                    return
                }
                val f = pt?.let(Frame::decode)
                if (f == null) {
                    webSocket.close(1002, null)
                    return
                }
                when (f.t) {
                    T.HELLO -> {
                        online = true
                        pairing = null // from now on this phone is known: reconnects resume
                        val hostCaps = f.b["caps"]?.let { runCatching { it.jsonArray.map { c -> c.jsonPrimitive.content } }.getOrNull() }.orEmpty()
                        active = handlers.filter { it.cap in hostCaps }
                        _state.value = LinkState.Online(f.b.str("os").orEmpty())
                        onEvent(LinkEvent.Welcome(target.name, addr))
                        active.forEach { runCatching { it.onConnected(this@DeviceLink) } }
                    }
                    T.PING -> {
                        f.id?.let { sendFrame(webSocket, Frame(T.PONG, re = it)) }
                        if (f.b["user"]?.jsonPrimitive?.booleanOrNull == true) {
                            onEvent(LinkEvent.Pinged(target.name))
                        }
                    }
                    T.PONG -> f.re?.let { pendingPings.remove(it)?.complete(Unit) }
                    T.REVOKED -> {
                        _state.value = LinkState.Refused(RefuseReason.Forgotten)
                        onEvent(LinkEvent.Revoked)
                        done.complete(Attempt.Final)
                    }
                    T.PAUSED -> {
                        _state.value = LinkState.Paused
                        done.complete(Attempt.Reached)
                    }
                    else -> active.firstOrNull { it.cap == namespace(f.t) }?.let { runCatching { it.onFrame(this@DeviceLink, f) } }
                }
            }

            // The computer closes first (wrong secret, forget, pause); answer so the socket ends now, not at the timeout.
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                finish()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finish()

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                // *verify* (S7): Android 17 rejects LAN connects without ACCESS_LOCAL_NETWORK (SecurityException / EACCES / EPERM).
                val denied = !accepted && !online && (
                    isLocalNetworkPermissionError(t) ||
                        (Build.VERSION.SDK_INT >= LOCAL_NETWORK_API && !hasLocalNetworkPermission() && !isLoopbackAddress(addr))
                    )
                if (denied) {
                    done.complete(Attempt.LocalNetworkDenied)
                    return
                }
                finish()
            }

            private fun finish() {
                // Accepted but never online while pairing: the computer could not open our hello, so the secret was wrong.
                if (accepted && !online && pairing != null) {
                    onEvent(LinkEvent.PairFailed(PairError.WrongCode))
                    done.complete(Attempt.Final)
                }
                done.complete(
                    when {
                        online -> Attempt.WasOnline
                        accepted -> Attempt.Reached
                        else -> Attempt.Unreachable
                    },
                )
            }
        }

        val socket = relayHttp.newWebSocket(req, listener)
        ws = socket
        // A computer that accepted TCP but never answered the hello is dead to us.
        withTimeoutOrNull(if (pairing != null) 15_000 else 8_000) {
            while (!online && !done.isCompleted) delay(50)
        }
        if (!online && !done.isCompleted) {
            socket.cancel()
            done.complete(Attempt.Unreachable)
        }
        val ended = done.await()
        cleanup(null)
        return ended
    }

    private fun refused(reason: String) {
        if (pairing != null) {
            onEvent(
                LinkEvent.PairFailed(
                    when (reason) {
                        "not_pairing" -> PairError.NotPairing
                        "version" -> PairError.Version
                        "paused" -> PairError.Paused
                        else -> PairError.WrongCode
                    },
                ),
            )
            return
        }
        _state.value = when (reason) {
            "paused" -> LinkState.Paused
            "version" -> LinkState.Refused(RefuseReason.Version)
            else -> LinkState.Refused(RefuseReason.Forgotten)
        }
        if (reason == "unknown") onEvent(LinkEvent.Revoked)
    }

    private fun cleanup(next: LinkState?) {
        ws = null
        pendingPings.values.forEach { it.cancel() }
        pendingPings.clear()
        val was = active
        active = emptyList()
        was.forEach { runCatching { it.onDisconnected(this) } }
        synchronized(lock) {
            if (session != 0L) NativeCore.sessionFree(session)
            session = 0
        }
        val s = _state.value
        when {
            next != null && s !is LinkState.Refused -> _state.value = next
            s is LinkState.Online || s is LinkState.Connecting -> _state.value = LinkState.Offline
        }
    }

    /** Seal and send under one lock so frames leave in counter order. */
    private fun sendFrame(socket: WebSocket, f: Frame): Boolean = sendSealed(socket, f.encode())

    private fun sendSealed(socket: WebSocket, pt: ByteArray): Boolean = synchronized(lock) {
        if (session == 0L) return false
        val ct = NativeCore.seal(session, pt) ?: return false
        socket.send(ct.toByteString())
    }

    override val computerName: String get() = target.name

    override fun sendChunk(kind: Int, xfer: ByteArray, offset: Long, data: ByteArray, len: Int): Boolean {
        val socket = ws ?: return false
        if (_state.value !is LinkState.Online || xfer.size != 16 || len !in 0..Chunk.MAX_CHUNK) return false
        return sendSealed(socket, Chunk(kind, xfer, offset, data).encode(len))
    }

    override val queuedBytes: Long get() = ws?.queueSize() ?: 0

    override fun send(frame: Frame): Boolean {
        val socket = ws ?: return false
        if (_state.value !is LinkState.Online) return false
        return sendFrame(socket, frame)
    }

    /** Sends a user-initiated ping and returns round-trip time in milliseconds, or null on timeout/offline. */
    suspend fun ping(timeoutMs: Long = 5_000L): Long? {
        if (_state.value !is LinkState.Online) return null
        val id = nextReqId.getAndIncrement()
        val wait = CompletableDeferred<Unit>()
        pendingPings[id] = wait
        val start = SystemClock.elapsedRealtime()
        if (!send(Frame(T.PING, JsonObject(mapOf("user" to JsonPrimitive(true))), id = id))) {
            pendingPings.remove(id)
            return null
        }
        val ok = withTimeoutOrNull(timeoutMs) { wait.await() } != null
        pendingPings.remove(id)
        return if (ok) (SystemClock.elapsedRealtime() - start).coerceAtLeast(0L) else null
    }

    /** Tell the computer to forget this phone, then close. */
    fun unpair() {
        ws?.let { sendFrame(it, Frame(T.UNPAIR, id = nextReqId.getAndIncrement())) }
        stop()
    }
}
