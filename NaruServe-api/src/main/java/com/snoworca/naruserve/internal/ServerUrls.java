package com.snoworca.naruserve.internal;

import java.util.Locale;

/** The {@code scheme://host:port} form of a bind address, for {@code ServerHandle.url()} and the start line. */
// @req FR-DX-013
// @req FR-DX-015
public final class ServerUrls {

    private ServerUrls() {
    }

    /** True for the IPv4 and IPv6 wildcard addresses, with or without the IPv6 brackets. */
    // @req FR-DX-013
    static boolean isWildcard(String address) {
        String a = unbracket(address);
        return a.equals("0.0.0.0") || a.equals("::") || a.equals("::0") || a.equals("0:0:0:0:0:0:0:0");
    }

    /** {@code http://<address>:<port>}: {@code localhost} for a wildcard, brackets around an IPv6 literal. */
    // @req FR-DX-013
    public static String of(String address, int port) {
        return of(false, address, port);
    }

    /** {@link #of(String, int)} with {@code https://} when {@code secure}. */
    // @req FR-DX-015
    static String of(boolean secure, String address, int port) {
        return scheme(secure) + host(address) + ":" + port;
    }

    /** {@code https://} when {@code secure}, else {@code http://}. */
    // @req FR-DX-015
    static String scheme(boolean secure) {
        return secure ? "https://" : "http://";
    }

    /** The host part: {@code localhost} for a wildcard, an IPv6 literal in brackets, else the address as it is. */
    static String host(String address) {
        if (isWildcard(address)) {
            return "localhost";
        }
        return bracketed(address);
    }

    /** The address as a URL host: an IPv6 literal gets brackets, everything else is unchanged. */
    static String bracketed(String address) {
        String a = unbracket(address);
        return a.indexOf(':') >= 0 ? "[" + a.toLowerCase(Locale.ROOT).replace("%", "%25") + "]"
                : address;
    }

    private static String unbracket(String address) {
        return address.startsWith("[") && address.endsWith("]") ? address.substring(1, address.length() - 1)
                : address;
    }
}
