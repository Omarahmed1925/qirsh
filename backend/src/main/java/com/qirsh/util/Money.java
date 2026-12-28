package com.qirsh.util;

import java.util.Locale;

/** Amounts as people read them. */
public final class Money {

    private Money() {
    }

    /** 125075 → "1,250.75". Only whole numbers, so nothing is rounded. */
    public static String format(long piasters) {
        return (piasters < 0 ? "-" : "")
                + String.format(Locale.ROOT, "%,d.%02d", Math.abs(piasters / 100), Math.abs(piasters % 100));
    }
}
