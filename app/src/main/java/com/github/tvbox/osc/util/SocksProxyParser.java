package com.github.tvbox.osc.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Parses configured SOCKS proxy endpoints. IPv6 literals must use [address]:port form. */
public final class SocksProxyParser {
    private SocksProxyParser() { }

    public static final class Endpoint {
        public final String host;
        public final int port;

        private Endpoint(String host, int port) {
            this.host = host;
            this.port = port;
        }

        @Override public String toString() { return host + ":" + port; }
    }

    /** Accepts comma, semicolon, Chinese comma, or whitespace separated endpoints. */
    public static List<Endpoint> parseList(String raw) {
        if (raw == null || raw.trim().isEmpty()) return Collections.emptyList();
        String[] tokens = raw.trim().split("[\\s,;，]+");
        List<Endpoint> result = new ArrayList<>();
        for (String token : tokens) {
            Endpoint endpoint = parseEndpoint(token);
            if (endpoint != null) result.add(endpoint);
        }
        return result;
    }

    /** Accepts host:port, [IPv6]:port, socks5://host:port, and socks5://[IPv6]:port. */
    public static Endpoint parseEndpoint(String value) {
        if (value == null) return null;
        String token = value.trim();
        if (token.isEmpty()) return null;
        if (token.regionMatches(true, 0, "socks5://", 0, 9)) {
            token = token.substring(9);
        } else if (token.regionMatches(true, 0, "socks://", 0, 8)) {
            token = token.substring(8);
        }
        String host;
        String portText;
        if (token.startsWith("[")) {
            int close = token.indexOf(']');
            if (close <= 1 || close + 1 >= token.length() || token.charAt(close + 1) != ':') return null;
            host = token.substring(1, close).trim();
            portText = token.substring(close + 2).trim();
            if (host.indexOf(':') < 0) return null; // bracket form is reserved for IPv6 literals
        } else {
            int colon = token.lastIndexOf(':');
            if (colon <= 0 || colon == token.length() - 1) return null;
            // Unbracketed IPv6 is ambiguous; require the standard [IPv6]:port form.
            if (token.indexOf(':') != colon) return null;
            host = token.substring(0, colon).trim();
            portText = token.substring(colon + 1).trim();
        }
        if (host.isEmpty() || host.indexOf('/') >= 0 || host.indexOf('\\') >= 0
                || host.indexOf(' ') >= 0 || host.indexOf('\r') >= 0 || host.indexOf('\n') >= 0) return null;
        final int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            return null;
        }
        if (port < 1 || port > 65535) return null;
        return new Endpoint(host, port);
    }
}
