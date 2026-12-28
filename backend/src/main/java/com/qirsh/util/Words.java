package com.qirsh.util;

import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.util.Arrays;
import java.util.Locale;

import com.qirsh.model.Language;

/** A text in both languages. A %s in it takes a value, which can be a text in both languages too. */
public record Words(String english, String arabic, Object... values) {

    private static final Locale EGYPT = Locale.forLanguageTag("ar-EG");

    public static Words of(String english, String arabic) {
        return new Words(english, arabic);
    }

    /** "5 December 2026" */
    public static Words day(TemporalAccessor day) {
        return of(date("d MMMM uuuu", Language.EN).format(day), date("d MMMM uuuu", Language.AR).format(day));
    }

    /** "1,250.75 EGP" */
    public static Words pounds(long piasters) {
        return of(Money.format(piasters) + " EGP", Money.format(piasters) + " ج.م");
    }

    /** Digits are 0 to 9 in both languages, as in the app. */
    public static DateTimeFormatter date(String pattern, Language language) {
        return DateTimeFormatter.ofPattern(pattern, language == Language.AR ? EGYPT : Locale.ENGLISH);
    }

    public Words with(Object... values) {
        return new Words(english, arabic, values);
    }

    public String in(Language language) {
        String text = language == Language.AR ? arabic : english;
        // Without values it isn't a pattern, so a % in it is only a %.
        return values.length == 0 ? text : text.formatted(Arrays.stream(values)
                .map(value -> value instanceof Words words ? words.in(language) : value).toArray());
    }
}
