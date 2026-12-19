package com.viciuz.tellopilot

/**
 * Tello binary packets, as used by the official app on UDP 8889. Some features
 * (Throw & Go, diagonal flips) exist only in this protocol, not in the text SDK.
 *
 * Layout: 0xCC, size (2 bytes, total length << 3), CRC8 of those 3 bytes, packet type,
 * message id (2 bytes), sequence (2 bytes), payload, CRC16 of everything before it.
 */
object TelloPacket {
    private const val MSG_FLIP = 0x005c
    private const val MSG_THROW_AND_GO = 0x005d

    const val TYPE_COMMAND = 0x68

    fun throwAndGo(seq: Int) = build(0x48, MSG_THROW_AND_GO, byteArrayOf(0), seq)

    /** Directions: 0 forward, 1 left, 2 back, 3 right, 4 forward-left, 5 back-left, 6 back-right, 7 forward-right. */
    fun flip(direction: Int, seq: Int) = build(0x70, MSG_FLIP, byteArrayOf(direction.toByte()), seq)

    fun build(packetType: Int, messageId: Int, payload: ByteArray, seq: Int): ByteArray {
        val length = 9 + payload.size + 2
        val buf = ByteArray(length - 2)
        buf[0] = 0xCC.toByte()
        val size = length shl 3
        buf[1] = (size and 0xFF).toByte()
        buf[2] = ((size shr 8) and 0xFF).toByte()
        buf[3] = crc8(buf, 3).toByte()
        buf[4] = packetType.toByte()
        buf[5] = (messageId and 0xFF).toByte()
        buf[6] = ((messageId shr 8) and 0xFF).toByte()
        buf[7] = (seq and 0xFF).toByte()
        buf[8] = ((seq shr 8) and 0xFF).toByte()
        payload.copyInto(buf, 9)
        val crc = crc16(buf, buf.size)
        return buf + byteArrayOf((crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte())
    }

    fun crc8(data: ByteArray, count: Int): Int {
        var crc = 0x77
        for (i in 0 until count) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc shr 1) xor 0x8C else crc shr 1 }
        }
        return crc
    }

    fun crc16(data: ByteArray, count: Int): Int {
        var crc = 0x3692
        for (i in 0 until count) {
            crc = crc xor (data[i].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc shr 1) xor 0x8408 else crc shr 1 }
        }
        return crc
    }
}
