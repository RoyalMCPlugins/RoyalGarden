package com.mystipixel.royalgarden.config;

import java.util.Locale;

/**
 * Durations as admins write them: 2d, 4h30m, 45s, or 0 for none (the same shorthand as RoyalSkyblock's time:).
 */
public final class Durations {

    private Durations() {
    }

    /**
     * Blank or unparseable input gives 0, which callers read as "no wait": a typo should cost a cooldown,
     * not a player's access.
     */
    public static long parseMillis(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        long total = 0;
        long number = 0;
        boolean digits = false;
        for (char ch : s.toCharArray()) {
            if (Character.isDigit(ch)) {
                number = number * 10 + (ch - '0');
                digits = true;
                continue;
            }
            long unit = switch (ch) {
                case 'd' -> 86_400_000L;
                case 'h' -> 3_600_000L;
                case 'm' -> 60_000L;
                case 's' -> 1_000L;
                case ' ' -> -1L;
                default -> -2L;
            };
            if (unit == -1L) {
                continue;
            }
            if (unit == -2L || !digits) {
                return 0;
            }
            total += number * unit;
            number = 0;
            digits = false;
        }
        // A bare number is seconds, matching how `time: 30` reads to most people.
        return total + (digits ? number * 1_000L : 0);
    }

    // settings already warned about, so a getter read on every tick logs a typo once, not every time
    private static final java.util.Set<String> WARNED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * As {@link #parseMillis(String)}, but a value that cannot be read, such as {@code 1.5h}, is logged once and
     * gives {@code fallback} rather than 0: a typo must not take a cooldown or a wait away. Blank also gives
     * {@code fallback}. Only a written zero ({@code 0}, {@code 0s}) gives 0.
     */
    public static long parseMillis(String raw, long fallback, String where, java.util.logging.Logger log) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        if (isValid(raw)) {
            return parseMillis(raw);
        }
        if (log != null && WARNED.add(where + "=" + raw)) {
            log.warning(where + ": '" + raw + "' is not a duration; expected e.g. 1h, 4h30m, 45s or 0. Using "
                    + (fallback < 0 ? "the default" : format(fallback)) + " until it is fixed.");
        }
        return fallback;
    }

    /** So a typo made again after a reload is logged again. */
    public static void forgetWarnings() {
        WARNED.clear();
    }

    /** Whether {@code raw} is a duration this class reads: digits and d/h/m/s units, a bare number for seconds. */
    public static boolean isValid(String raw) {
        if (raw == null) {
            return false;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT);
        return s.matches(".*\\d.*") && s.matches("(\\d+ *[dhms] *)*(\\d+ *)?");
    }

    /** Never more than two units: 1h 5m, 30s. */
    public static String format(long millis) {
        long seconds = Math.max(0, (millis + 999) / 1000);
        long days = seconds / 86_400;
        long hours = seconds % 86_400 / 3_600;
        long minutes = seconds % 3_600 / 60;
        long secs = seconds % 60;
        StringBuilder out = new StringBuilder();
        int parts = 0;
        for (long[] unit : new long[][]{{days, 'd'}, {hours, 'h'}, {minutes, 'm'}, {secs, 's'}}) {
            if (unit[0] > 0 && parts < 2) {
                if (out.length() > 0) {
                    out.append(' ');
                }
                out.append(unit[0]).append((char) unit[1]);
                parts++;
            }
        }
        return out.length() == 0 ? "0s" : out.toString();
    }
}
