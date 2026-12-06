package com.aiyu.relay.feature.share

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NamesTest {
    @Test
    fun cleansNamesLikeTheDesktop() {
        assertEquals("passwd", safeName("../../etc/passwd"))
        assertEquals("IMG_1.jpg", safeName("C:\\x\\IMG_1.jpg"))
        assertNull(safeName(".."))
        assertEquals("hidden.jpg", safeName(".hidden.jpg"))
        assertNull(safeName("CON.jpg"))
        assertEquals("abc.png", safeName("a<b>:c|?\u0007.png"))
    }

    @Test
    fun sendsOnlyWebLinksAsLinks() {
        assertEquals("https://example.com/a?b", webUrl(" https://example.com/a?b \n"))
        assertNull(webUrl("javascript:alert(1)"))
        assertNull(webUrl("file:///sdcard/x"))
        assertNull(webUrl("see https://example.com"))
    }

    @Test
    fun hexRoundTrips() {
        val x = ByteArray(16) { (it * 17).toByte() }
        assertArrayEquals(x, unhex(x.hex()))
        assertNull(unhex("zz".repeat(16)))
        assertNull(unhex("ab"))
    }
}
