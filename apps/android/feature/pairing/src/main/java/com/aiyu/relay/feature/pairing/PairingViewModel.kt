package com.aiyu.relay.feature.pairing

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.data.PairOffer
import com.aiyu.relay.core.data.normaliseCode
import com.aiyu.relay.core.data.CODE_LENGTH
import com.aiyu.relay.core.link.Discovery
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.PairResult
import com.aiyu.relay.core.link.ProbeResult
import com.aiyu.relay.core.model.PairError
import com.aiyu.relay.core.model.PairSecret
import com.aiyu.relay.core.model.PairTarget
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface Step {
    data object Add : Step
    data object Scan : Step
    data class Code(val target: PairTarget?) : Step
    data class Working(val name: String) : Step
    data class Done(val result: PairResult.Paired) : Step
    /** Right after pairing: ask once for everything the features need (like Phone Link). */
    data class Permissions(val computer: String) : Step
    data class Failed(val error: PairError, val name: String, val back: Step) : Step
}

@HiltViewModel
class PairingViewModel @Inject constructor(private val links: LinkManager, private val discovery: Discovery) : ViewModel() {
    var step by mutableStateOf<Step>(Step.Add)
        private set

    /** Computers announcing Relay that this phone has not paired yet. */
    val nearby: StateFlow<List<PairTarget>> = combine(discovery.found, links.computers) { found, paired ->
        val known = paired.orEmpty().map { it.computer.id }.toSet()
        found.values.filter { it.id !in known }.sortedBy { it.name.lowercase() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Whether NSD/local network discovery is permitted (*verify*, S7). */
    val localNetworkPermitted: StateFlow<Boolean> = discovery.permitted

    val defaultPort get() = links.defaultPort

    /** Runtime permissions the installed features need. */
    val featurePermissions: List<String> get() = links.featurePermissions

    /** Debug builds prefill loopback (`127.0.0.1`); release builds start blank. */
    val defaultManualAddress: String get() = links.defaultManualAddress

    init {
        discovery.acquire()
    }

    override fun onCleared() {
        discovery.release()
    }

    fun onLocalNetworkPermissionResult() = links.onLocalNetworkPermissionChanged()

    fun go(s: Step) {
        step = s
    }

    /** Back within the flow; false when there is nowhere left to go. */
    fun back(): Boolean = when (val s = step) {
        Step.Add -> false
        is Step.Working, is Step.Done, is Step.Permissions -> false
        is Step.Failed -> { step = s.back; true }
        else -> { step = Step.Add; true }
    }

    fun pair(offer: PairOffer) = run(offer.target, offer.secret, Step.Scan)

    /** [address] is used only when no discovered computer was chosen. */
    fun pairWithCode(target: PairTarget?, address: String, code: String) {
        val norm = normaliseCode(code)
        if (norm.length != CODE_LENGTH) return
        val back = Step.Code(target)
        step = Step.Working(target?.name ?: address)
        viewModelScope.launch {
            val t = if (target != null) {
                target
            } else {
                val parsed = parseAddress(address)
                if (parsed == null) {
                    step = Step.Failed(PairError.Unreachable, address, back)
                    return@launch
                }
                when (val probed = links.probe(parsed.first, parsed.second)) {
                    is ProbeResult.Found -> probed.target
                    ProbeResult.LocalNetworkDenied -> {
                        step = Step.Failed(PairError.LocalNetworkDenied, address, back)
                        return@launch
                    }
                    ProbeResult.Unreachable -> {
                        step = Step.Failed(PairError.Unreachable, address, back)
                        return@launch
                    }
                }
            }
            run(t, PairSecret.Code(norm), back)
        }
    }

    private fun run(target: PairTarget, secret: PairSecret, back: Step) {
        step = Step.Working(target.name)
        viewModelScope.launch {
            step = when (val r = links.pair(target, secret)) {
                is PairResult.Paired -> Step.Done(r)
                is PairResult.Failed -> Step.Failed(r.error, target.name, back)
            }
        }
    }

    /** `192.168.1.20`, `192.168.1.20:9437`, `pc.local` or `[fe80::1]:9437`. */
    private fun parseAddress(raw: String): Pair<String, Int>? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val bracket = Regex("""^\[([0-9a-fA-F:]+)](?::(\d+))?$""").find(s)
        if (bracket != null) return bracket.groupValues[1] to (bracket.groupValues[2].toIntOrNull() ?: defaultPort)
        if (s.count { it == ':' } == 1) {
            val port = s.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return s.substringBefore(':') to port
        }
        return s to defaultPort
    }
}
