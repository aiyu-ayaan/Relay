package com.aiyu.relay.core.link

import kotlinx.serialization.json.JsonObject

/** What a feature may do with one connected computer. */
interface FeatureLink {
    val computerId: String
    fun send(frame: Frame): Boolean
}

/**
 * One Relay feature on the phone (D10), contributed by its `:feature:<name>`
 * module through a Hilt `@IntoSet` binding. Active only when the computer
 * announces the same [cap]. Callbacks run off the main thread.
 */
interface FeatureHandler {
    val cap: String
    fun onConnected(link: FeatureLink) {}
    fun onFrame(link: FeatureLink, frame: Frame) {}
    fun onDisconnected(computerId: String) {}
}

fun frame(t: String, body: JsonObject) = Frame(t, body)
