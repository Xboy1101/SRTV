package xyz.doikki.videoplayer.exo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class SocksProxyAddressTest {

    @Test
    public void parsesHostnameAndPort() {
        SocksProxyAddress address = SocksProxyAddress.parse(" proxy.example.com:1080 ");
        assertEquals("proxy.example.com", address.host);
        assertEquals(1080, address.port);
    }

    @Test
    public void parsesBracketedIpv6AndPort() {
        SocksProxyAddress address = SocksProxyAddress.parse("[2001:db8::1]:1080");
        assertEquals("2001:db8::1", address.host);
        assertEquals(1080, address.port);
    }

    @Test
    public void rejectsInvalidPortAndMalformedHost() {
        assertNull(SocksProxyAddress.parse("proxy.example.com:70000"));
        assertNull(SocksProxyAddress.parse("proxy.example.com:abc"));
        assertNull(SocksProxyAddress.parse("[2001:db8::1]1080"));
        assertNull(SocksProxyAddress.parse(":1080"));
    }
}
