package com.aiyu.relay.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KeysTest {
    private val pk = B64.encode(ByteArray(32) { it.toByte() })
    private val tok = B64.encode(ByteArray(32) { 7 })

    @Test fun parsesDesktopUri() {
        val o = parsePairUri("relay://pair?v=1&id=abc&n=Aiyu%20PC&k=$pk&t=$tok&a=192.168.1.2,fe80::1&p=9437")
        assertNotNull(o)
        o!!
        assertEquals("Aiyu PC", o.target.name)
        assertEquals(listOf("192.168.1.2", "fe80::1"), o.target.addrs)
        assertEquals(9437, o.target.port)
    }

    @Test fun refusesOtherSchemesAndBadKeys() {
        assertNull(parsePairUri("switchboard://pair?v=1&id=a&k=$pk&t=$tok&a=1.2.3.4&p=1"))
        assertNull(parsePairUri("relay://pair?v=1&id=a&k=short&t=$tok&a=1.2.3.4&p=1"))
        assertNull(parsePairUri("relay://pair?v=1&id=a&k=$pk&t=$tok&a=evil/path&p=1"))
    }

    @Test fun cleansNamesAndCodes() {
        assertEquals("PC", cleanName("P\u0000C"))
        assertEquals("AB3D9KQ2XYZ4", normaliseCode("ab3d-9kq2-xyz4-extra"))
    }

    @Test fun fingerprintMatchesRustFormat() {
        assertEquals(14, fingerprint(ByteArray(32)).length)
    }
}
