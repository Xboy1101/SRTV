package xyz.doikki.videoplayer.exo;

/** Parser for the player's configured SOCKS endpoint (host:port or [IPv6]:port). */
final class SocksProxyAddress {
    final String host;
    final int port;

    private SocksProxyAddress(String host, int port) {
        this.host = host;
        this.port = port;
    }

    static SocksProxyAddress parse(String value) {
        if (value == null) return null;
        String input = value.trim();
        if (input.isEmpty()) return null;

        final String host;
        final String portText;
        if (input.charAt(0) == '[') {
            int closingBracket = input.indexOf(']');
            if (closingBracket <= 1 || closingBracket + 1 >= input.length()
                    || input.charAt(closingBracket + 1) != ':') return null;
            host = input.substring(1, closingBracket).trim();
            portText = input.substring(closingBracket + 2).trim();
        } else {
            int separator = input.lastIndexOf(':');
            if (separator <= 0 || separator == input.length() - 1) return null;
            host = input.substring(0, separator).trim();
            portText = input.substring(separator + 1).trim();
        }

        if (host.isEmpty() || containsWhitespace(host) || portText.isEmpty()) return null;
        try {
            int port = Integer.parseInt(portText);
            if (port < 1 || port > 65535) return null;
            return new SocksProxyAddress(host, port);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean containsWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) return true;
        }
        return false;
    }
}
