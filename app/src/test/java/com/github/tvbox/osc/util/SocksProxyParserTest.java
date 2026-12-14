package com.github.tvbox.osc.util;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class SocksProxyParserTest {
    @Test public void parsesHostnameAndPort() {
        SocksProxyParser.Endpoint e = SocksProxyParser.parseEndpoint("proxy.example.com:1080");
        assertNotNull(e);
        assertEquals("proxy.example.com", e.host);
        assertEquals(1080, e.port);
    }

    @Test public void parsesBracketedIpv6AndSchemes() {
        SocksProxyParser.Endpoint e = SocksProxyParser.parseEndpoint("socks5://[2001:db8::1]:1080");
        assertNotNull(e);
        assertEquals("2001:db8::1", e.host);
        assertEquals(1080, e.port);
        assertNotNull(SocksProxyParser.parseEndpoint("socks://127.0.0.1:1081"));
    }

    @Test public void rejectsMalformedAndOutOfRangePorts() {
        assertNull(SocksProxyParser.parseEndpoint("2001:db8::1:1080"));
        assertNull(SocksProxyParser.parseEndpoint("host:0"));
        assertNull(SocksProxyParser.parseEndpoint("host:65536"));
        assertNull(SocksProxyParser.parseEndpoint("host:abc"));
        assertNull(SocksProxyParser.parseEndpoint("[not-ipv6]:1080"));
    }

    @Test public void parseListSkipsBadEntriesAndSupportsSeparators() {
        List<SocksProxyParser.Endpoint> values = SocksProxyParser.parseList("bad;127.0.0.1:1080， [::1]:1081\nproxy.local:1082");
        assertEquals(3, values.size());
        assertEquals("127.0.0.1", values.get(0).host);
        assertEquals("::1", values.get(1).host);
        assertEquals("proxy.local", values.get(2).host);
    }
}
