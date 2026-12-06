package com.aiyu.relay.feature.remote

import com.aiyu.relay.core.link.FeatureHandler
import com.aiyu.relay.core.link.FeatureLink
import com.aiyu.relay.core.link.Frame
import com.aiyu.relay.core.link.frame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** A command defined on a computer: the phone knows only its id and name (hard rule 4). */
data class RemoteCommand(val id: Long, val name: String)

/** `cmd.list` from the computer, `cmd.run {id}` back (doc 05 §5). */
@Singleton
class CommandsHandler @Inject constructor() : FeatureHandler {
    override val cap = "cmd"
    private val links = ConcurrentHashMap<String, FeatureLink>()
    private val _commands = MutableStateFlow<Map<String, List<RemoteCommand>>>(emptyMap())

    /** Commands per connected computer; absent until its list arrives. */
    val commands: StateFlow<Map<String, List<RemoteCommand>>> = _commands.asStateFlow()

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
    }

    override fun onDisconnected(link: FeatureLink) {
        if (links.remove(link.computerId, link)) _commands.update { it - link.computerId }
    }

    override fun onFrame(link: FeatureLink, frame: Frame) {
        if (frame.t != LIST) return
        _commands.update { it + (link.computerId to parse(frame.b["cmds"] as? JsonArray)) }
    }

    fun run(computerId: String, id: Long): Boolean =
        links[computerId]?.send(frame(RUN, JsonObject(mapOf("id" to JsonPrimitive(id))))) == true

    fun connected(computerId: String) = links.containsKey(computerId)

    fun name(computerId: String) = links[computerId]?.computerName.orEmpty()

    companion object {
        const val LIST = "cmd.list"
        const val RUN = "cmd.run"
        private const val MAX_COMMANDS = 100
        private const val MAX_NAME = 64

        /** The computer is a peer: keep only well-formed entries, names trimmed to length. */
        internal fun parse(cmds: JsonArray?): List<RemoteCommand> = cmds.orEmpty().take(MAX_COMMANDS).mapNotNull {
            runCatching {
                val o = it.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@runCatching null
                val name = o["name"]?.jsonPrimitive?.contentOrNull?.trim()?.take(MAX_NAME)?.takeIf(String::isNotEmpty) ?: return@runCatching null
                RemoteCommand(id, name)
            }.getOrNull()
        }
    }
}

/** `lock.now {}`: lock the computer's session. */
@Singleton
class LockHandler @Inject constructor() : FeatureHandler {
    override val cap = "lock"
    private val links = ConcurrentHashMap<String, FeatureLink>()

    override fun onConnected(link: FeatureLink) {
        links[link.computerId] = link
    }

    override fun onDisconnected(link: FeatureLink) {
        links.remove(link.computerId, link)
    }

    fun lock(computerId: String): Boolean = links[computerId]?.send(frame(NOW, JsonObject(emptyMap()))) == true

    fun available(computerId: String) = links.containsKey(computerId)

    companion object {
        const val NOW = "lock.now"
    }
}
