package app.coldshutter.core

/** Where a packet was going and which port it came from, enough to ask Android which app sent it. */
class Destination(
    val protocol: Int,
    val fromAddress: ByteArray, val fromPort: Int,
    val toAddress: ByteArray, val toPort: Int,
) {
    companion object {
        const val TCP = 6
        const val UDP = 17

        /** Reads the start of an IPv4 or IPv6 packet. Null if it isn't TCP or UDP, or is cut short. */
        fun of(packet: ByteArray, size: Int): Destination? {
            if (size < 1) return null
            fun u8(at: Int) = packet[at].toInt() and 0xff
            fun u16(at: Int) = u8(at) shl 8 or u8(at + 1)
            val protocol: Int
            val ports: Int
            val from: IntRange
            val to: IntRange
            when (u8(0) shr 4) {
                4 -> {
                    ports = (u8(0) and 0x0f) * 4
                    if (ports < 20 || size < ports + 4) return null
                    if (u16(6) and 0x1fff != 0) return null // a later fragment has no ports
                    protocol = u8(9)
                    from = 12..15
                    to = 16..19
                }
                6 -> {
                    ports = 40
                    if (size < ports + 4) return null
                    protocol = u8(6)
                    from = 8..23
                    to = 24..39
                }
                else -> return null
            }
            if (protocol != TCP && protocol != UDP) return null
            return Destination(protocol, packet.sliceArray(from), u16(ports), packet.sliceArray(to), u16(ports + 2))
        }
    }
}
