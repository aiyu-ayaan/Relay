package com.aiyu.relay

import android.app.PendingIntent
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.aiyu.relay.core.data.Vault
import com.aiyu.relay.core.link.LinkManager
import com.aiyu.relay.core.link.RelayService
import com.aiyu.relay.core.model.LinkState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject
import com.aiyu.relay.core.strings.R as S

/** Quick Settings tile: the same switch as the app's Relay is on card (doc 08 §6). */
@AndroidEntryPoint
class RelayTile : TileService() {
    @Inject lateinit var vault: Vault
    @Inject lateinit var links: LinkManager
    private var scope: CoroutineScope? = null

    override fun onStartListening() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope = it }
        s.launch {
            combine(vault.data, links.computers) { d, cs -> d to cs.orEmpty() }.collect { (d, cs) ->
                val tile = qsTile ?: return@collect
                val on = d?.enabled ?: false
                val online = cs.filter { it.state is LinkState.Online }
                tile.state = when {
                    d == null -> Tile.STATE_UNAVAILABLE
                    on && cs.isNotEmpty() -> Tile.STATE_ACTIVE
                    else -> Tile.STATE_INACTIVE
                }
                tile.subtitle = when {
                    d == null -> null
                    cs.isEmpty() -> getString(S.string.tile_add)
                    !on -> getString(S.string.tile_off)
                    online.size == 1 -> online[0].computer.name
                    online.size > 1 -> resources.getQuantityString(S.plurals.tile_connected_many, online.size, online.size)
                    else -> getString(S.string.tile_searching)
                }
                tile.updateTile()
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onClick() {
        val d = vault.data.value ?: return
        if (d.computers.isEmpty()) {
            val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            return
        }
        val on = !d.enabled
        vault.update { it.copy(enabled = on) }
        if (on) RelayService.start(this) else RelayService.stop(this)
    }
}
