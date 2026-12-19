package com.viciuz.tellopilot

import org.junit.Assert.assertEquals
import org.junit.Test

class TelloPacketTest {

    private fun ByteArray.hex() = joinToString(" ") { "%02x".format(it) }

    // The widely published raw takeoff packet for the Tello.
    @Test
    fun takeoffPacketMatchesKnownBytes() {
        val packet = TelloPacket.build(TelloPacket.TYPE_COMMAND, 0x54, ByteArray(0), 0x01e4)
        assertEquals("cc 58 00 7c 68 54 00 e4 01 c2 16", packet.hex())
    }

    @Test
    fun throwAndGoHasExpectedHeader() {
        val packet = TelloPacket.throwAndGo(1)
        assertEquals(12, packet.size)
        assertEquals("cc 60 00", packet.copyOf(3).hex())
        assertEquals("48 5d 00 01 00 00", packet.copyOfRange(4, 10).hex())
    }

    @Test
    fun diagonalFlipCarriesDirection() {
        val packet = TelloPacket.flip(4, 2)
        assertEquals("70 5c 00 02 00 04", packet.copyOfRange(4, 10).hex())
    }
}
