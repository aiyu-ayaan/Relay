package com.aiyu.relay.feature.devices

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.data.fingerprint
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.RelayService
import com.aiyu.relay.core.model.ComputerView
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface DeviceEvent {
    data class PingOk(val name: String, val rttMs: Long) : DeviceEvent
    data class PingFailed(val name: String) : DeviceEvent
    data class IncomingPing(val name: String) : DeviceEvent
}

@HiltViewModel
class DevicesViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vault: Vault,
    private val links: LinkManager,
) : ViewModel() {
    val computers: StateFlow<List<ComputerView>?> = links.computers
    val enabled: StateFlow<Boolean> = vault.data.map { it?.enabled ?: true }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)
    val phoneFingerprint = MutableStateFlow("")

    private val _pinging = MutableStateFlow<Set<String>>(emptySet())
    val pinging: StateFlow<Set<String>> = _pinging.asStateFlow()

    private val _events = MutableSharedFlow<DeviceEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<DeviceEvent> = _events.asSharedFlow()

    init {
        viewModelScope.launch { phoneFingerprint.value = links.phoneFingerprint() }
        viewModelScope.launch {
            links.pings.collect { name -> _events.tryEmit(DeviceEvent.IncomingPing(name)) }
        }
    }

    fun computerFingerprint(c: ComputerView) = fingerprint(c.computer.pk)

    /** The same switch as the Quick Settings tile: starts or stops the service. */
    fun setEnabled(on: Boolean) {
        vault.update { it.copy(enabled = on) }
        if (on) RelayService.start(context) else RelayService.stop(context)
        RelayService.requestTileUpdate(context)
    }

    fun forget(id: String) = links.forget(id)

    fun reconnect(id: String) = links.reconnect(id)

    fun ping(id: String, name: String) {
        if (id in _pinging.value) return
        _pinging.update { it + id }
        viewModelScope.launch {
            try {
                val rtt = links.ping(id)
                _events.tryEmit(if (rtt != null) DeviceEvent.PingOk(name, rtt) else DeviceEvent.PingFailed(name))
            } finally {
                _pinging.update { it - id }
            }
        }
    }

    fun onLocalNetworkPermissionResult() = links.onLocalNetworkPermissionChanged()
}
