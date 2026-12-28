package com.qirsh.model;

import java.util.Locale;

/** What the app, its emails and its files can be in. */
public enum Language {

    EN, AR;

    /** The first choice of an Accept-Language header. English for anything we don't have. */
    public static Language of(String acceptLanguage) {
        return acceptLanguage != null && acceptLanguage.strip().toLowerCase(Locale.ROOT).matches("ar\\b.*") ? AR : EN;
    }
}
