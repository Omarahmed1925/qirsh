package com.qirsh.util;

import java.util.LinkedHashMap;
import java.util.Map;

/** A name people know their device by, such as "Firefox on Windows", from what the browser says about itself. */
public final class DeviceName {

    public static final String UNKNOWN = "Unknown device";

    /** In this order: most browsers also claim to be the ones further down. */
    private static final Map<String, String> BROWSERS = ordered("Edg", "Edge", "OPR/", "Opera", "SamsungBrowser", "Samsung Internet",
            "Firefox", "Firefox", "FxiOS", "Firefox", "CriOS", "Chrome", "Chrome", "Chrome", "Safari", "Safari");
    private static final Map<String, String> SYSTEMS = ordered("iPhone", "iPhone", "iPad", "iPad", "Android", "Android",
            "Windows", "Windows", "CrOS", "ChromeOS", "Mac OS", "Mac", "Linux", "Linux");

    private DeviceName() {
    }

    /** Only ever one of the names above, so nobody can write a message to the owner in there. */
    public static String of(String userAgent) {
        String browser = find(BROWSERS, userAgent), system = find(SYSTEMS, userAgent);
        return browser == null || system == null ? UNKNOWN : browser + " on " + system;
    }

    private static String find(Map<String, String> names, String userAgent) {
        return userAgent == null ? null : names.entrySet().stream().filter(e -> userAgent.contains(e.getKey()))
                .map(Map.Entry::getValue).findFirst().orElse(null);
    }

    private static Map<String, String> ordered(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }
}
