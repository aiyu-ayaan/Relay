package com.aiyu.relay.core.listener

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListenerFilterTest {
    @After fun tearDown() {
        Listener.resetForTest()
    }

    @Test fun packageFilterGatesAllowedPackages() {
        assertTrue(Listener.isPackageAllowed("com.example.chat"))
        assertFalse(Listener.isPackageAllowed(""))

        val blocked = setOf("com.example.muted")
        Listener.setPackageFilter { pkg -> pkg !in blocked }

        assertTrue(Listener.isPackageAllowed("com.example.chat"))
        assertFalse(Listener.isPackageAllowed("com.example.muted"))
    }

    @Test fun recordsSeenPackagesIgnoringBlanks() {
        Listener.recordSeen("com.android.shell")
        Listener.recordSeen("com.example.chat")
        Listener.recordSeen("   ")

        assertEquals(setOf("com.android.shell", "com.example.chat"), Listener.seenPackages())
    }
}
