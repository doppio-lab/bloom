package lab.doppio.bloom.data.sources.http

import java.net.InetAddress

/** Tells the public Internet from everything a server must not be talked into reading (loopback, Docker, cloud metadata). */
internal object PublicAddresses {
    /** True when [addresses] is not empty and holds public addresses only. */
    fun allPublic(addresses: List<InetAddress>): Boolean = addresses.isNotEmpty() && addresses.none(::isInternal)

    /** Anything that is not a plain public address: private, local, shared, reserved, or a wrapper around an IPv4 address. */
    private fun isInternal(a: InetAddress): Boolean {
        if (a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress || a.isAnyLocalAddress || a.isMulticastAddress) return true
        val b = a.address.map { it.toInt() and 0xff }
        return if (b.size == 4) {
            b[0] == 0 || b[0] >= 240 ||                     // "this network", reserved and broadcast
                (b[0] == 100 && b[1] in 64..127) ||         // carrier-grade NAT 100.64.0.0/10
                (b[0] == 192 && b[1] == 0 && b[2] == 0) ||  // protocol assignments 192.0.0.0/24
                (b[0] == 198 && b[1] in 18..19)             // benchmarking 198.18.0.0/15
        } else {
            (b[0] and 0xfe) == 0xfc ||                                           // unique local fc00::/7
                (b[0] == 0x00 && b[1] == 0x64 && b[2] == 0xff && b[3] == 0x9b) ||  // NAT64 64:ff9b::/96
                (b[0] == 0x20 && b[1] == 0x02) ||                                  // 6to4 2002::/16
                b.take(12).all { it == 0 }                                         // IPv4-compatible ::/96
        }
    }
}
