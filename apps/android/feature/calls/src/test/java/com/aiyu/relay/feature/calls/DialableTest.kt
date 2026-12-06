package com.aiyu.relay.feature.calls

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DialableTest {
    @Test
    fun acceptsDigitsAndLeadingPlus() {
        assertEquals("+15550102030", CallsHandler.dialable("+1 (555) 010-2030"))
        assertEquals("112", CallsHandler.dialable("112"))
    }

    @Test
    fun refusesCodesAndJunk() {
        assertNull(CallsHandler.dialable("*#06#"))
        assertNull(CallsHandler.dialable("12+3"))
        assertNull(CallsHandler.dialable("tel:123"))
        assertNull(CallsHandler.dialable(""))
        assertNull(CallsHandler.dialable("1".repeat(21)))
    }
}
