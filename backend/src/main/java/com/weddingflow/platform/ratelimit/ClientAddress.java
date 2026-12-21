package com.weddingflow.platform.ratelimit;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.util.HexFormat;

/**
 * The per-IP rate-limit key of API.md §A8: the client address after the trusted-proxy step
 * ({@code getRemoteAddr()} once Tomcat's RemoteIpValve has run), an IPv4 address as is and an IPv6
 * address aggregated to its /64, because one subscriber usually holds a whole /64.
 */
public final class ClientAddress {

    private ClientAddress() {
    }

    public static String key(String remoteAddress) {
        try {
            InetAddress address = InetAddress.ofLiteral(remoteAddress);
            if (address instanceof Inet6Address) {
                return HexFormat.of().formatHex(address.getAddress(), 0, 8) + "/64";
            }
            return address.getHostAddress();
        } catch (IllegalArgumentException | NullPointerException e) {
            return String.valueOf(remoteAddress);
        }
    }
}
