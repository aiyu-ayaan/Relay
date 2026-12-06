package com.aiyu.relay.core.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotifRulesTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun allowsAllByDefaultExceptSelfAndBlank() {
        val rules = NotifRules()
        assertTrue(rules.isAllowed("com.example.chat", selfPackage = "com.aiyu.relay"))
        assertFalse(rules.isAllowed("com.aiyu.relay", selfPackage = "com.aiyu.relay"))
        assertFalse(rules.isAllowed("", selfPackage = "com.aiyu.relay"))
        assertFalse(rules.isAllowed("   ", selfPackage = "com.aiyu.relay"))
    }

    @Test fun togglesBlockedPackagesAndResets() {
        val blocked = NotifRules()
            .setAllowed("com.example.noisy", allowed = false)
            .setAllowed("com.example.ads", allowed = false)

        assertFalse(blocked.isAllowed("com.example.noisy"))
        assertFalse(blocked.isAllowed("com.example.ads"))
        assertTrue(blocked.isAllowed("com.example.chat"))

        val reallowed = blocked.setAllowed("com.example.noisy", allowed = true)
        assertTrue(reallowed.isAllowed("com.example.noisy"))
        assertFalse(reallowed.isAllowed("com.example.ads"))

        val reset = reallowed.allowAll()
        assertTrue(reset.blocked.isEmpty())
        assertTrue(reset.isAllowed("com.example.ads"))
    }

    @Test fun vaultDataPersistsBlockedAppsAndLoadsLegacyJson() {
        val original = VaultData(
            identity = Identity("dev1", "secret"),
            blockedNotifApps = setOf("com.example.noisy", "com.android.shell"),
        )
        val encoded = json.encodeToString(VaultData.serializer(), original)
        val decoded = json.decodeFromString(VaultData.serializer(), encoded)
        assertEquals(original.blockedNotifApps, decoded.blockedNotifApps)

        // Legacy vault JSON without blockedNotifApps defaults to emptySet (allow-all).
        val legacyJson = """{"identity":{"deviceId":"dev1","secretKey":"secret"},"enabled":true}"""
        val legacy = json.decodeFromString(VaultData.serializer(), legacyJson)
        assertTrue(legacy.blockedNotifApps.isEmpty())
    }
}
