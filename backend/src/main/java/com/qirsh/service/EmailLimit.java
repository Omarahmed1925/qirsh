package com.qirsh.service;

import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.util.matcher.InetAddressMatcher;
import org.springframework.security.util.matcher.InetAddressMatchers;
import org.springframework.stereotype.Component;

import com.qirsh.exception.ApiException;
import com.qirsh.util.NetworkPlace;

/**
 * How many different addresses one place can make us email, so nobody can use us to email any number of strangers.
 * {@link NetworkPlace} says what a place is. Kept in memory only: an IP address is personal data, so none reaches the database or the log.
 */
@Component
public class EmailLimit {

    private static final Logger log = LoggerFactory.getLogger(EmailLimit.class);

    private static final Duration COUNTS_FOR = Duration.ofHours(1);

    /** The networks whose proxies the web server trusts, unless a setting changes them. */
    private static final List<InetAddressMatcher> PRIVATE = Stream.of("127.0.0.0/8", "10.0.0.0/8", "172.16.0.0/12",
            "192.168.0.0/16", "169.254.0.0/16", "100.64.0.0/10", "::1/128", "fc00::/7", "fe80::/10")
            .map(InetAddressMatchers::fromIpAddress).toList();

    /** A block of IPv6 networks can ask for as many addresses as this many places. */
    private static final int PLACES_IN_A_BLOCK = 5;

    /** Once far more emails than normal are asked for, a place gets its limit divided by this from then on. */
    private static final int SMALLER_WHEN_BUSY = 4;

    private static class Place {
        /** The addresses that count and when each was last asked for, oldest first. */
        final LinkedHashMap<String, Instant> emails = new LinkedHashMap<>();
        boolean warned;
    }

    private final int limit;
    private final int expectedEverywhere;
    private final InstantSource clock;
    /** The place that has asked for nothing the longest comes first. */
    private final LinkedHashMap<String, Place> places = new LinkedHashMap<>();
    /** The addresses of all places together, and when each began to count. Asking again doesn't make one count longer. */
    private final LinkedHashMap<String, Instant> everywhere = new LinkedHashMap<>();
    /** Since when far more than normal are asked for, or null. */
    private Instant busySince;

    @Autowired
    EmailLimit(@Value("${app.mail.addresses-per-hour}") int limit,
            @Value("${app.mail.expected-per-hour-everywhere}") int expectedEverywhere) {
        this(limit, expectedEverywhere, InstantSource.system());
    }

    EmailLimit(int limit, int expectedEverywhere, InstantSource clock) {
        if (limit < 1) {
            throw new IllegalStateException("app.mail.addresses-per-hour must be at least 1.");
        }
        this.limit = limit;
        this.expectedEverywhere = expectedEverywhere;
        this.clock = clock;
    }

    /**
     * Counts this address for the place that asks and for the block that place is in, or refuses if that is one too many
     * for either. An address that already counts is not refused: how often one address gets an
     * email has its own limit.
     */
    public synchronized void count(String ip, String email) {
        InetAddress from = NetworkPlace.parse(ip);
        String address = AuthService.normalize(email);
        Instant now = clock.instant();
        Instant hourAgo = now.minus(COUNTS_FOR);
        forgetPlacesBefore(hourAgo);

        watchEverywhere(now);

        String block = NetworkPlace.blockOf(from);
        Map<String, Integer> limits = new LinkedHashMap<>();
        limits.put(NetworkPlace.keyOf(from), limit);
        if (block != null) {
            limits.put(block, limit * PLACES_IN_A_BLOCK);
        }

        // All of them first, so a refused address counts nowhere.
        limits.forEach((key, most) -> requireRoom(key, most, address, hourAgo, from));
        limits.keySet().forEach(key -> add(key, address, now));
        everywhere.putIfAbsent(address, now);
        watchEverywhere(now);
    }

    private void add(String key, String address, Instant now) {
        Place place = places.getOrDefault(key, new Place());
        // putLast, so both maps stay in order.
        place.emails.putLast(address, now);
        places.putLast(key, place);
    }

    /**
     * Whether far more addresses than normal were asked for altogether. Then every place gets less, but none gets nothing:
     * otherwise someone with many networks could keep everyone else from signing up or getting back into their wallet.
     */
    private void watchEverywhere(Instant now) {
        forgetBefore(now.minus(COUNTS_FOR), everywhere);
        if (everywhere.size() <= expectedEverywhere) {
            busySince = null;
        } else if (busySince == null) {
            busySince = now;
            log.warn("Emails to more than {} addresses in an hour were asked for altogether, so each place gets fewer. If "
                    + "Qirsh didn't suddenly get popular, someone may be using it to email strangers.", expectedEverywhere);
        }
    }

    private void requireRoom(String key, int most, String address, Instant hourAgo, InetAddress from) {
        Place place = places.get(key);
        if (place == null) {
            return;
        }
        forgetBefore(hourAgo, place.emails);
        if (place.emails.containsKey(address)) {
            return;
        }
        List<Instant> counting = List.copyOf(place.emails.values());
        if (counting.size() < most && busySince != null) {
            // What the place asked for before doesn't matter, so everyone still gets some.
            counting = counting.stream().filter(time -> !time.isBefore(busySince)).toList();
            most = Math.max(1, most / SMALLER_WHEN_BUSY);
        }
        if (counting.size() >= most) {
            warnOnce(place, most, from);
            // There is room again when the oldest address stops counting.
            Duration wait = Duration.between(hourAgo, counting.getFirst());
            throw ApiException.tooManyRequests("TOO_MANY_ADDRESSES",
                    "Too many emails were asked for from your network. Try again in an hour.",
                    wait.plusNanos(999_999_999).toSeconds());
        }
        place.warned = false;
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
    private void warnOnce(Place place, int most, InetAddress from) {
        if (place.warned) {
            return;
        }
        place.warned = true;
        boolean checkProxy = from == null || PRIVATE.stream().anyMatch(network -> network.matches(from));
        log.warn("Emails to more than {} addresses in an hour were asked for from one place. The rest are refused.{}",
                most, checkProxy ? " Its IP address is private or unreadable. If the API is behind a proxy, check "
                        + "that the proxy sends X-Forwarded-For. Without it, all visitors share one limit." : "");
    }

    /** For tests: how many places are in memory. */
    synchronized int places() {
        return places.size();
    }
}
