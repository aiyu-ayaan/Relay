package com.aiyu.relay.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class NotifAllowListFilterTest {
    private val sample = listOf(
        NotifAppEntry("com.google.android.apps.messaging", "Messages"),
        NotifAppEntry("com.whatsapp", "WhatsApp"),
        NotifAppEntry("com.android.shell", "Shell"),
    )
    private val blocked = setOf("com.android.shell")

    @Test fun filtersByAllowState() {
        assertEquals(3, filterNotifApps(sample, "", NotifAppFilter.All, blocked).size)
        assertEquals(
            listOf("com.google.android.apps.messaging", "com.whatsapp"),
            filterNotifApps(sample, "", NotifAppFilter.Allowed, blocked).map { it.packageName },
        )
        assertEquals(
            listOf("com.android.shell"),
            filterNotifApps(sample, "", NotifAppFilter.Blocked, blocked).map { it.packageName },
        )
    }

    @Test fun searchesByLabelOrPackageCaseInsensitively() {
        assertEquals(
            listOf("com.whatsapp"),
            filterNotifApps(sample, "  whats ", NotifAppFilter.All, blocked).map { it.packageName },
        )
        assertEquals(
            listOf("com.google.android.apps.messaging"),
            filterNotifApps(sample, "messaging", NotifAppFilter.Allowed, blocked).map { it.packageName },
        )
        assertEquals(
            emptyList<NotifAppEntry>(),
            filterNotifApps(sample, "shell", NotifAppFilter.Allowed, blocked),
        )
    }
}
