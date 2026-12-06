package com.aiyu.relay.core.link

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketException

class LocalNetworkTest {
    @Test
    fun detectsSecurityExceptionAndNestedCause() {
        assertTrue(isLocalNetworkPermissionError(SecurityException("denied")))
        assertTrue(isLocalNetworkPermissionError(IOException("wrap", SecurityException("denied"))))
    }

    @Test
    fun detectsEaccesAndEpermMessages() {
        assertTrue(isLocalNetworkPermissionError(SocketException("socket failed: EACCES (Permission denied)")))
        assertTrue(isLocalNetworkPermissionError(ConnectException("failed to connect: EPERM (Operation not permitted)")))
        assertFalse(isLocalNetworkPermissionError(ConnectException("failed to connect: ECONNREFUSED")))
    }

    @Test
    fun identifiesLoopbackAddresses() {
        assertTrue(isLoopbackAddress("127.0.0.1"))
        assertTrue(isLoopbackAddress("127.0.1.1"))
        assertTrue(isLoopbackAddress("::1"))
        assertTrue(isLoopbackAddress("[::1]"))
        assertTrue(isLoopbackAddress("localhost"))
        assertFalse(isLoopbackAddress("192.168.1.20"))
        assertFalse(isLoopbackAddress("10.0.0.5"))
        assertFalse(isLoopbackAddress("fe80::1"))
    }
}
