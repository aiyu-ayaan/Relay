package com.aiyu.relay.core.link

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChunkTest {
    @Test
    fun roundTripsTheRustLayout() {
        val xfer = ByteArray(16) { it.toByte() }
        val bytes = Chunk(1, xfer, 0x0102030405L, byteArrayOf(9, 8, 7, 6)).encode(3)
        // Rust's BinHeader::encode: kind, xfer, offset little-endian, payload.
        assertEquals(25 + 3, bytes.size)
        assertEquals(1.toByte(), bytes[0])
        assertArrayEquals(byteArrayOf(5, 4, 3, 2, 1, 0, 0, 0), bytes.copyOfRange(17, 25))
        val back = Chunk.decode(bytes)!!
        assertEquals(1, back.kind)
        assertArrayEquals(xfer, back.xfer)
        assertEquals(0x0102030405L, back.offset)
        assertArrayEquals(byteArrayOf(9, 8, 7), back.data)
    }

    @Test
    fun refusesFramesAndBadSizes() {
        assertNull(Chunk.decode("{\"t\":\"ping\",\"b\":{},\"padding\":1}".toByteArray()))
        assertNull(Chunk.decode(ByteArray(24)))
        assertNull(Chunk.decode(ByteArray(25 + Chunk.MAX_CHUNK + 1)))
    }
}
