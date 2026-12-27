package com.qirsh.common;

import java.time.Duration;

/** How long someone has to wait. Always rounded up, so trying again after the wait works. */
public final class WaitTime {

    private WaitTime() {
    }

    /** Whole seconds, at least 1. */
    public static long seconds(Duration wait) {
        return Math.max(1, wait.plusNanos(999_999_999).toSeconds());
    }

    /** "1 minute" to "59 minutes", then "1 hour" and up. */
    public static String inWords(Duration wait) {
        long minutes = Math.ceilDiv(seconds(wait), 60);
        return minutes < 60 ? count(minutes, "minute") : count(Math.ceilDiv(minutes, 60), "hour");
    }

    private static String count(long n, String unit) {
        return n + " " + unit + (n == 1 ? "" : "s");
    }
}
