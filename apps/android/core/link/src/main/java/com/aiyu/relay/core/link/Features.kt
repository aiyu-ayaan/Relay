package com.aiyu.relay.core.link

import kotlinx.serialization.json.JsonObject

/** What a feature may do with one connected computer. */
interface FeatureLink {
    val computerId: String
    /** The computer's name as the person knows it. */
    val computerName: String get() = ""
    fun send(frame: Frame): Boolean
    /** Sends the first [len] bytes of [data] as a sealed binary chunk (doc 05 §3). */
    fun sendChunk(kind: Int, xfer: ByteArray, offset: Long, data: ByteArray, len: Int): Boolean = false
    /** Bytes waiting in the socket's send queue: large senders wait while it is high (OkHttp closes past 16 MiB). */
    val queuedBytes: Long get() = 0
}

/**
 * One Relay feature on the phone (D10), contributed by its `:feature:<name>`
 * module through a Hilt `@IntoSet` binding. Active only when the computer
 * announces the same [cap]. Callbacks run off the main thread.
 */
interface FeatureHandler {
    val cap: String
    /** Runtime permissions this feature needs; asked together right after pairing. */
    val permissions: List<String> get() = emptyList()
    fun onConnected(link: FeatureLink) {}
    /** Relay came to the foreground: permissions may have changed, resend what depends on them. */
    fun onAppForeground() {}
    fun onFrame(link: FeatureLink, frame: Frame) {}
    /** The binary chunk kind this feature owns, if any. */
    val chunkKind: Int? get() = null
    fun onChunk(link: FeatureLink, chunk: Chunk) {}
    /** [link] closed. A newer link to the same computer may already be connected: forget only this one. */
    fun onDisconnected(link: FeatureLink) {}
}

fun frame(t: String, body: JsonObject) = Frame(t, body)
