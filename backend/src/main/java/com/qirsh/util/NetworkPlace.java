package com.qirsh.util;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.HexFormat;
import java.util.regex.Pattern;

/**
 * Where a request comes from, for the limits that count per place. That is an IPv4 address, or the first 64 bits of an
 * IPv6 one, because one home or server has all the addresses behind them.
 */
public final class NetworkPlace {

    private static final int IPV6_NETWORK_BYTES = 8;
    /** One customer of a network company can have 65,536 networks that share these. */
    private static final int IPV6_BLOCK_BYTES = 6;

    /** Only what Java reads as an IP address by itself. It would ask DNS about other text. */
    private static final String OCTET = "(25[0-5]|2[0-4]\\d|1?\\d?\\d)";
    private static final Pattern IPV4 = Pattern.compile(OCTET + "(\\." + OCTET + "){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:][0-9a-fA-F.]*:[0-9a-fA-F:.]*");

    private NetworkPlace() {
    }

    /** Null if it isn't an IP address, which a proxy that is set up wrong could cause. */
    public static InetAddress parse(String ip) {
        String text = ip == null ? "" : ip.replaceFirst("%.*", "");   // fe80::1%eth0 names a network card
        if (!IPV4.matcher(text).matches() && !IPV6.matcher(text).matches()) {
            return null;
        }
        try {
            return InetAddress.getByName(text);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    /** The block of IPv6 networks that a /48 is, or null for anything else. Never equal to a {@link #keyOf}. */
    public static String blockOf(InetAddress from) {
        return from instanceof Inet6Address ? HexFormat.of().formatHex(from.getAddress(), 0, IPV6_BLOCK_BYTES) + "/48" : null;
    }

    /** Everything that isn't an IP address is one place. Otherwise any made-up text would be a new one. */
    public static String keyOf(InetAddress from) {
        if (from == null) {
            return "";
        }
        return from instanceof Inet6Address
                ? HexFormat.of().formatHex(from.getAddress(), 0, IPV6_NETWORK_BYTES) : from.getHostAddress();
    }
}
