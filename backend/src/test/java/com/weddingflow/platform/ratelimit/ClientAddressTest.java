package com.weddingflow.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** API.md §A8: IPv4 as is, IPv6 aggregated to its /64. */
class ClientAddressTest {

    @Test
    void ipv4IsKeptAndIpv6IsAggregatedToItsSlash64() {
        assertThat(ClientAddress.key("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientAddress.key("2001:db8:1:2:aaaa::1"))
                .isEqualTo(ClientAddress.key("2001:db8:1:2:ffff:ffff:ffff:ffff"))
                .isEqualTo("20010db800010002/64");
        assertThat(ClientAddress.key("2001:db8:1:3::1")).isNotEqualTo(ClientAddress.key("2001:db8:1:2::1"));
        assertThat(ClientAddress.key("not an address")).isEqualTo("not an address");
    }
}
