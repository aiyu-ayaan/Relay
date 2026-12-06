package com.aiyu.relay.core.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-app notification mirroring rules (doc 08 §5, doc 11 §2).
 *
 * Default policy is allow-all with per-app opt-out: any package not present in
 * [blocked] is mirrored, except Relay's own [selfPackage] which is always skipped.
 */
data class NotifRules(val blocked: Set<String> = emptySet()) {
    fun isAllowed(packageName: String, selfPackage: String = ""): Boolean {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return false
        if (selfPackage.isNotEmpty() && pkg == selfPackage) return false
        return pkg !in blocked
    }

    fun setAllowed(packageName: String, allowed: Boolean): NotifRules {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return this
        val next = if (allowed) blocked - pkg else blocked + pkg
        return copy(blocked = next)
    }

    fun allowAll(): NotifRules = if (blocked.isEmpty()) this else copy(blocked = emptySet())

    fun blockAll(packages: Collection<String>): NotifRules {
        val clean = packages.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
        return copy(blocked = blocked + clean)
    }
}

/** Persisted per-app notification rules backed by [Vault] (all disk I/O stays off the main thread). */
@Singleton
class NotifRulesRepository @Inject constructor(private val vault: Vault) {
    /** Emits whenever the persisted rules load or change. */
    val rules: Flow<NotifRules> = vault.data
        .filterNotNull()
        .map { NotifRules(it.blockedNotifApps) }
        .distinctUntilChanged()

    /** Lock-free snapshot of the currently loaded rules (empty / allow-all before first load). */
    fun current(): NotifRules = NotifRules(vault.data.value?.blockedNotifApps.orEmpty())

    /** Waits for the vault's initial async load and returns the persisted rules. */
    suspend fun ready(): NotifRules = NotifRules(vault.ready().blockedNotifApps)

    fun isAllowed(packageName: String, selfPackage: String = ""): Boolean =
        current().isAllowed(packageName, selfPackage)

    fun setAllowed(packageName: String, allowed: Boolean) {
        vault.update { data ->
            val updated = NotifRules(data.blockedNotifApps).setAllowed(packageName, allowed)
            data.copy(blockedNotifApps = updated.blocked)
        }
    }

    fun allowAll() {
        vault.update { data ->
            if (data.blockedNotifApps.isEmpty()) data else data.copy(blockedNotifApps = emptySet())
        }
    }
}
