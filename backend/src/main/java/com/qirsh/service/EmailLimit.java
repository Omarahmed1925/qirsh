package com.qirsh.service;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.util.matcher.InetAddressMatcher;
import org.springframework.security.util.matcher.InetAddressMatchers;
import org.springframework.stereotype.Component;

import com.qirsh.exception.ApiException;

/**
 * How many different addresses one place can make us email, so nobody can use us to email any number of strangers.
 * A place is an IPv4 address, or the first 64 bits of an IPv6 one, because one home or server has all the addresses
 * behind them. Kept in memory only: an IP address is personal data, so none reaches the database or the log.
 */
@Component
public class EmailLimit {

    private static final Logger log = LoggerFactory.getLogger(EmailLimit.class);

    private static final Duration COUNTS_FOR = Duration.ofHours(1);
    private static final int IPV6_NETWORK_BYTES = 8;

    /** Only what Java reads as an IP address by itself. It would ask DNS about other text. */
    private static final String OCTET = "(25[0-5]|2[0-4]\\d|1?\\d?\\d)";
    private static final Pattern IPV4 = Pattern.compile(OCTET + "(\\." + OCTET + "){3}");
    private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F:][0-9a-fA-F.]*:[0-9a-fA-F:.]*");

    /** The networks whose proxies the web server trusts, unless a setting changes them. */
    private static final List<InetAddressMatcher> PRIVATE = Stream.of("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12",
            "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10")
            .map(InetAddressMatchers::fromIpAddress).toList();

    private static class Place {
        /** The addresses that count and when each was last asked for, oldest first. */
        final LinkedHashMap<String, Instant> emails = new LinkedHashMap<>();
        boolean warned;
    }

    private final int limit;
    private final InstantSource clock;
    /** The place that has asked for nothing the longest comes first. */
    private final LinkedHashMap<String, Place> places = new LinkedHashMap<>();

    @Autowired
    EmailLimit(@Value("${app.mail.addresses-per-hour}") int limit) {
        this(limit, InstantSource.system());
    }

    EmailLimit(int limit, InstantSource clock) {
        if (limit < 1) {
            throw new IllegalStateException("app.mail.addresses-per-hour must be at least 1.");
        }
        this.limit = limit;
        this.clock = clock;
    }

    /**
     * Counts this address for the place that asks, or refuses if that is one too many. An address that already
     * counts is not refused: how often one address gets an email has its own limit.
     */
    public synchronized void count(String ip, String email) {
        InetAddress from = parse(ip);
        String key = keyOf(from);
        String address = AuthService.normalize(email);
        Instant now = clock.instant();
        Instant hourAgo = now.minus(COUNTS_FOR);
        forgetPlacesBefore(hourAgo);

        Place place = places.getOrDefault(key, new Place());
        forgetBefore(hourAgo, place.emails);
        if (!place.emails.containsKey(address)) {
            if (place.emails.size() >= limit) {
                warnOnce(place, from);
                // There is room again when the oldest address stops counting.
                Duration wait = Duration.between(hourAgo, place.emails.firstEntry().getValue());
                throw ApiException.tooManyRequests("TOO_MANY_ADDRESSES",
                        "Too many emails were asked for from your network. Try again in an hour.",
                        wait.plusNanos(999_999_999).toSeconds());
            }
            place.warned = false;
        }
        // putLast, so both maps stay in order.
        place.emails.putLast(address, now);
        places.putLast(key, place);
    }

    // Both maps have the oldest first, so these only look at what they remove, and one more.

    private void forgetPlacesBefore(Instant time) {
        while (!places.isEmpty() && !places.firstEntry().getValue().emails.lastEntry().getValue().isAfter(time)) {
            places.pollFirstEntry();
        }
    }

    private static void forgetBefore(Instant time, LinkedHashMap<String, Instant> emails) {
        while (!emails.isEmpty() && !emails.firstEntry().getValue().isAfter(time)) {
            emails.pollFirstEntry();
        }
    }

    /** Only once each time a place reaches the limit, so whoever keeps asking can't fill the log. */
    private void warnOnce(Place place, InetAddress from) {
        if (place.warned) {
            return;
        }
        place.warned = true;
        boolean checkProxy = from == null || PRIVATE.stream().anyMatch(network -> network.matches(from));
        log.warn("Emails to more than {} addresses in an hour were asked for from one place. The rest are refused.{}",
                limit, checkProxy ? " Its IP address is private or unreadable. If the API is behind a proxy, check "
                        + "that the proxy sends X-Forwarded-For. Without it, all visitors share one limit." : "");
    }

    /** Null if it isn't an IP address, which a proxy that is set up wrong could cause. */
    private static InetAddress parse(String ip) {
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

    /** Everything that isn't an IP address is one place. Otherwise any made-up text would be a new one. */
    private static String keyOf(InetAddress from) {
        if (from == null) {
            return "";
        }
        return from instanceof Inet6Address
                ? HexFormat.of().formatHex(from.getAddress(), 0, IPV6_NETWORK_BYTES) : from.getHostAddress();
    }

    /** For tests: how many places are in memory. */
    synchronized int places() {
        return places.size();
    }
}
