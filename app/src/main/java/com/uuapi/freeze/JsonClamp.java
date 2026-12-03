package com.uuapi.freeze;

/**
 * Rewrites a JSON document so that version fields say what the module wants them to say.
 *
 * <p>Working on the raw text is what makes POJO (de)serialisation reachable: {@code
 * Gson.fromJson(json, Bean.class)}, {@code JSON.parseObject(json, Bean.class)}, Moshi and
 * kotlinx.serialization all bind fields reflectively and never call a getter, so hooking the
 * libraries' getters can only ever cover map-style parsing. Every one of them reads the same text,
 * though - the response body on the way in, the request body on the way out.
 *
 * <p>Two directions, both deliberately conservative:
 * <ul>
 *   <li>{@link #clamp} (response): a version that claims to be <em>newer</em> is lowered to the
 *       installed one, so the app concludes it is up to date;</li>
 *   <li>{@link #raise} (request): a version that is <em>exactly</em> the installed one is raised to
 *       the spoofed one, so the server concludes the client is up to date. An unrelated number that
 *       merely lives under a version-looking key is therefore never touched.</li>
 * </ul>
 *
 * <p>In both directions the document is parsed rather than pattern-matched, only the affected bytes
 * change, and anything that is not a single well-formed JSON object or array is returned unchanged:
 * a malformed body must never be corrupted by this module.
 */
final class JsonClamp {

    /** Documents larger than this are left alone; update payloads are far below it. */
    static final int MAX_INPUT_CHARS = 1 << 20;

    private JsonClamp() {
    }

    /**
     * Lowers any version field that claims to be newer than the installed build.
     *
     * @return the rewritten document, or the very same instance when nothing had to change
     */
    static String clamp(String json, int installedCode, String installedName) {
        if (installedCode <= 0) {
            return json;
        }
        return rewrite(json, new ClampRule(installedCode, installedName));
    }

    /**
     * Raises any version field that is exactly the installed version to the spoofed value.
     *
     * @return the rewritten document, or the very same instance when nothing had to change
     */
    static String raise(
            String json,
            int installedCode,
            String installedName,
            String spoofCode,
            String spoofName) {
        if (installedCode <= 0 || spoofCode == null || spoofName == null) {
            return json;
        }
        return rewrite(json, new RaiseRule(installedCode, installedName, spoofCode, spoofName));
    }

    private static String rewrite(String json, Rule rule) {
        if (json == null || json.isEmpty() || json.length() > MAX_INPUT_CHARS) {
            return json;
        }
        int first = firstNonWhitespace(json);
        if (first < 0) {
            return json;
        }
        char head = json.charAt(first);
        if (head != '{' && head != '[') {
            return json;
        }
        try {
            Rewriter rewriter = new Rewriter(json, rule);
            String result = rewriter.run();
            return rewriter.changed ? result : json;
        } catch (RuntimeException malformed) {
            return json;
        }
    }

    private static int firstNonWhitespace(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                return i;
            }
        }
        return -1;
    }

    // ------------------------------------------------------------------ rules

    /** What to do with one version field. Implementations are pure and never mutate. */
    private interface Rule {

        /**
         * @return the replacement text, or {@code null} to keep the original bytes
         */
        String text(String key, String value);

        /** @return the replacement token, or {@code null} to keep the original bytes */
        String number(String key, String token);
    }

    /** Response direction: a newer version is lowered to the installed one. */
    private static final class ClampRule implements Rule {

        private final int installedCode;
        private final String installedName;

        ClampRule(int installedCode, String installedName) {
            this.installedCode = installedCode;
            this.installedName = installedName;
        }

        @Override
        public String text(String key, String value) {
            if (VersionRules.isNameKey(key)) {
                // "1.4.2" claims to be newer than the installed "1.2.0".
                String clamped = VersionRules.newerName(value, installedName);
                if (clamped != null) {
                    return clamped;
                }
            }
            if (VersionRules.isCodeKey(key)) {
                // A code delivered as a string, e.g. "versionCode":"1500".
                Long parsed = Rewriter.parseLong(value);
                if (parsed != null && parsed > installedCode && parsed <= Integer.MAX_VALUE) {
                    return String.valueOf(installedCode);
                }
            }
            return null;
        }

        @Override
        public String number(String key, String token) {
            if (!VersionRules.isCodeKey(key) && !VersionRules.isNameKey(key)) {
                return null;
            }
            Long parsed = Rewriter.parseLong(token);
            if (parsed == null) {
                return null;
            }
            if (parsed > installedCode && parsed <= Integer.MAX_VALUE) {
                return String.valueOf(installedCode);
            }
            return null;
        }
    }

    /** Request direction: the installed version is raised to the spoofed one. */
    private static final class RaiseRule implements Rule {

        private final int installedCode;
        private final String installedName;
        private final String spoofCode;
        private final String spoofName;

        RaiseRule(int installedCode, String installedName, String spoofCode, String spoofName) {
            this.installedCode = installedCode;
            this.installedName = installedName;
            this.spoofCode = spoofCode;
            this.spoofName = spoofName;
        }

        /**
         * A request body carries the client's own version under names the JSON key lists do not
         * cover ({@code appVersion}, {@code client_version}, ...), so the same word-based rule the
         * header layer uses applies here - including its refusal to touch constraint keys such as
         * {@code api_version} or {@code minVersion}.
         */
        private static boolean isClientVersionKey(String key) {
            return VersionRules.isRequestKey(key) || VersionRules.isNameKey(key);
        }

        @Override
        public String text(String key, String value) {
            if (value.isEmpty() || !isClientVersionKey(key)) {
                return null;
            }
            if (VersionRules.isCodeKey(key)) {
                Long parsed = Rewriter.parseLong(value);
                if (parsed != null && parsed == installedCode) {
                    return spoofCode;
                }
            }
            if (installedName != null && !installedName.isEmpty()) {
                if (value.equals(installedName)) {
                    return spoofName;
                }
                if (value.length() == installedName.length() + 1
                        && (value.charAt(0) == 'v' || value.charAt(0) == 'V')
                        && value.substring(1).equals(installedName)) {
                    // Keep the caller's own prefix case: "V1.2.0" becomes "V999.999.999".
                    return value.charAt(0) + spoofName;
                }
            }
            return null;
        }

        @Override
        public String number(String key, String token) {
            if (!isClientVersionKey(key)) {
                return null;
            }
            Long parsed = Rewriter.parseLong(token);
            if (parsed == null || parsed != installedCode) {
                return null;
            }
            return spoofCode;
        }
    }

    // ------------------------------------------------------------------ parser

    /** Single-pass parser that copies the source verbatim except for rewritten values. */
    private static final class Rewriter {

        private final String src;
        private final Rule rule;
        private final StringBuilder out;
        private int pos;
        boolean changed;

        Rewriter(String src, Rule rule) {
            this.src = src;
            this.rule = rule;
            this.out = new StringBuilder(src.length() + 32);
        }

        String run() {
            value(null);
            int tail = pos;
            skipWhitespace();
            if (pos != src.length()) {
                throw new IllegalArgumentException("trailing content");
            }
            out.append(src, tail, src.length());
            return out.toString();
        }

        // -------------------------------------------------------------- structure

        private void value(String key) {
            int start = pos;
            skipWhitespace();
            out.append(src, start, pos);
            if (pos >= src.length()) {
                throw new IllegalArgumentException("unexpected end");
            }
            char c = src.charAt(pos);
            if (c == '{') {
                object();
            } else if (c == '[') {
                array();
            } else if (c == '"') {
                stringValue(key);
            } else {
                scalar(key);
            }
        }

        private void object() {
            out.append('{');
            pos++;
            skipWhitespaceTo();
            if (pos < src.length() && src.charAt(pos) == '}') {
                out.append('}');
                pos++;
                return;
            }
            while (true) {
                skipWhitespaceTo();
                if (pos >= src.length() || src.charAt(pos) != '"') {
                    throw new IllegalArgumentException("expected key");
                }
                String key = readString();
                skipWhitespaceTo();
                if (pos >= src.length() || src.charAt(pos) != ':') {
                    throw new IllegalArgumentException("expected colon");
                }
                out.append(':');
                pos++;
                value(key);
                skipWhitespaceTo();
                if (pos >= src.length()) {
                    throw new IllegalArgumentException("unexpected end");
                }
                char c = src.charAt(pos);
                if (c == ',') {
                    out.append(',');
                    pos++;
                    continue;
                }
                if (c == '}') {
                    out.append('}');
                    pos++;
                    return;
                }
                throw new IllegalArgumentException("expected , or }");
            }
        }

        private void array() {
            out.append('[');
            pos++;
            skipWhitespaceTo();
            if (pos < src.length() && src.charAt(pos) == ']') {
                out.append(']');
                pos++;
                return;
            }
            while (true) {
                value(null);
                skipWhitespaceTo();
                if (pos >= src.length()) {
                    throw new IllegalArgumentException("unexpected end");
                }
                char c = src.charAt(pos);
                if (c == ',') {
                    out.append(',');
                    pos++;
                    continue;
                }
                if (c == ']') {
                    out.append(']');
                    pos++;
                    return;
                }
                throw new IllegalArgumentException("expected , or ]");
            }
        }

        // -------------------------------------------------------------- scalars

        /** Reads a string token, appends it verbatim and returns its decoded text. */
        private String readString() {
            int start = pos;
            pos++;
            StringBuilder raw = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == '\\') {
                    raw.append(c);
                    pos++;
                    if (pos < src.length()) {
                        raw.append(src.charAt(pos));
                        pos++;
                    }
                    continue;
                }
                if (c == '"') {
                    pos++;
                    break;
                }
                raw.append(c);
                pos++;
            }
            out.append(src, start, pos);
            return unescape(raw.toString());
        }

        private void stringValue(String key) {
            int start = pos;
            String text = readString();
            if (key == null) {
                return;
            }
            String replacement = rule.text(key, text);
            if (replacement == null) {
                return;
            }
            out.setLength(out.length() - (pos - start));
            appendString(replacement);
            changed = true;
        }

        private void scalar(String key) {
            int start = pos;
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ',' || c == '}' || c == ']' || c == ' '
                        || c == '\t' || c == '\n' || c == '\r') {
                    break;
                }
                pos++;
            }
            String token = src.substring(start, pos);
            String replacement = key == null || token.isEmpty() ? null : rule.number(key, token);
            if (replacement == null) {
                out.append(token);
            } else {
                out.append(replacement);
                changed = true;
            }
        }

        static Long parseLong(String text) {
            if (text.isEmpty() || text.length() > 19) {
                return null;
            }
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (i == 0 && c == '-') {
                    return null;
                }
                if (c < '0' || c > '9') {
                    return null;
                }
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        private void appendString(String value) {
            out.append('"');
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (c == '"' || c == '\\') {
                    out.append('\\');
                }
                out.append(c);
            }
            out.append('"');
        }

        private static String unescape(String raw) {
            if (raw.indexOf('\\') < 0) {
                return raw;
            }
            StringBuilder builder = new StringBuilder(raw.length());
            for (int i = 0; i < raw.length(); i++) {
                char c = raw.charAt(i);
                if (c != '\\' || i + 1 >= raw.length()) {
                    builder.append(c);
                    continue;
                }
                char next = raw.charAt(++i);
                switch (next) {
                    case 'n': builder.append('\n'); break;
                    case 't': builder.append('\t'); break;
                    case 'r': builder.append('\r'); break;
                    case 'b': builder.append('\b'); break;
                    case 'f': builder.append('\f'); break;
                    case 'u':
                        if (i + 4 < raw.length()) {
                            try {
                                builder.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                builder.append(next);
                            }
                        } else {
                            builder.append(next);
                        }
                        break;
                    default: builder.append(next); break;
                }
            }
            return builder.toString();
        }

        // -------------------------------------------------------------- whitespace

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\n' && c != '\r') {
                    return;
                }
                pos++;
            }
        }

        /** Skips whitespace and copies it through, so formatting is preserved byte for byte. */
        private void skipWhitespaceTo() {
            int start = pos;
            skipWhitespace();
            out.append(src, start, pos);
        }
    }
}
