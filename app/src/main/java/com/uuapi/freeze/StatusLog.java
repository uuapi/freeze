package com.uuapi.freeze;

import java.util.ArrayList;
import java.util.List;

/**
 * Encoding of the per-package status list that {@link FreezeProvider} writes and the UI reads.
 *
 * <p>One line per event: {@code <epochMillis>\t<message>}. Kept as pure static functions over a
 * string so the trimming, the ordering and the handling of a damaged store can be unit tested
 * without Android - the same reason {@link RewriteRules} and {@link JsonClamp} are separate.
 */
final class StatusLog {

    private StatusLog() {
    }

    /** One recorded event. */
    static final class Entry {

        final long timestamp;
        final String message;

        Entry(long timestamp, String message) {
            this.timestamp = timestamp;
            this.message = message;
        }
    }

    static List<Entry> parse(String stored) {
        List<Entry> entries = new ArrayList<>();
        if (stored == null || stored.isEmpty()) {
            return entries;
        }
        for (String line : stored.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            int tab = line.indexOf('\t');
            if (tab <= 0) {
                // A line without a timestamp is kept rather than dropped: losing the user's only
                // clue is worse than showing it with an unknown time.
                entries.add(new Entry(0L, line));
                continue;
            }
            entries.add(new Entry(parseTimestamp(line.substring(0, tab)), line.substring(tab + 1)));
        }
        return entries;
    }

    /**
     * Appends one event and drops the oldest entries beyond {@code maxEntries}.
     *
     * @return the new stored value
     */
    static String append(String stored, long timestamp, String message, int maxEntries) {
        List<Entry> entries = parse(stored);
        entries.add(new Entry(timestamp, sanitize(message)));
        while (entries.size() > maxEntries) {
            entries.remove(0);
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                builder.append('\n');
            }
            builder.append(entries.get(i).timestamp).append('\t').append(entries.get(i).message);
        }
        return builder.toString();
    }

    static long lastTimestamp(String stored) {
        List<Entry> entries = parse(stored);
        return entries.isEmpty() ? 0L : entries.get(entries.size() - 1).timestamp;
    }

    /** A message must not break the one-line-per-event encoding. */
    private static String sanitize(String message) {
        if (message == null || message.isEmpty()) {
            return "";
        }
        return message.replace('\n', ' ').replace('\r', ' ');
    }

    private static long parseTimestamp(String text) {
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
