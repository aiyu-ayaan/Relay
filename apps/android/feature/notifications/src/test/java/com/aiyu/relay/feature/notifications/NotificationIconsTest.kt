package com.aiyu.relay.feature.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIconsTest {
    @Test fun iconHashIsDeterministicHexOfFixedLength() {
        val a = NotificationIcons.iconHash("icon-a".toByteArray())
        val a2 = NotificationIcons.iconHash("icon-a".toByteArray())
        val b = NotificationIcons.iconHash("icon-b".toByteArray())

        assertEquals(16, a.length)
        assertEquals(a, a2)
        assertNotEquals(a, b)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
    }
}
