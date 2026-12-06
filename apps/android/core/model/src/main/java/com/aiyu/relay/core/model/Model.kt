package com.aiyu.relay.core.model

import kotlinx.serialization.Serializable

/** A computer this phone trusts: its pinned key and where it was last reached. */
@Serializable
data class Computer(
    val id: String,
    val name: String,
    /** Base64url X25519 public key, pinned at pairing. */
    val pk: String,
    val addrs: List<String>,
    val port: Int,
    val pairedAt: Long = System.currentTimeMillis(),
    val lastSeen: Long = 0,
)

/** The state of one computer's link, as the UI shows it. */
sealed interface LinkState {
    data object Connecting : LinkState
    /** [os] as the computer announced it, e.g. `linux`, `windows`. */
    data class Online(val os: String) : LinkState
    data object Offline : LinkState
    /** Relay is switched off on the computer; the phone waits quietly. */
    data object Paused : LinkState
    data class Refused(val reason: RefuseReason) : LinkState
}

enum class RefuseReason { Forgotten, Version, LocalNetwork }

data class ComputerView(val computer: Computer, val state: LinkState)

/** Why pairing failed; the UI words each one. */
enum class PairError { WrongCode, NotPairing, Unreachable, Version, Paused, LocalNetworkDenied }

/** What a phone needs to reach a computer it is about to pair with. */
data class PairTarget(val id: String, val name: String, val pk: String, val addrs: List<String>, val port: Int)

sealed interface PairSecret {
    /** 32-byte token from the QR code. */
    class Token(val bytes: ByteArray) : PairSecret
    class Code(val code: String) : PairSecret
}
