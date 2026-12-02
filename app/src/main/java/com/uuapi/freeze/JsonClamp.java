package com.uuapi.freeze;

/**
 * Rewrites a JSON document so that any version field claiming to be newer than the installed build
 * is clamped back to the installed build.
 *
 * <p>Working on the raw text is what makes POJO deserialisation reachable: {@code
 * Gson.fromJson(json, Bean.class)}, {@code JSON.parseObject(json, Bean.class)}, Moshi and
 * kotlinx.serialization all bind fields reflectively and never call a getter, so hooking the
 * libraries' getters can only ever cover map-style parsing. Every one of them reads the same
 * response text, though.
 *
 * <p>The rewrite is deliberately conservative:
 * <ul>
 *   <li>the document is parsed, not pattern-matched, so a version-looking string inside another
 *       value is never touched;</li>
 *   <li>only values that are strictly newer are replaced, so the result is idempotent and unrelated
 *       fields keep their exact original bytes;</li>
 *   <li>anything that is not a single well-formed JSON object or array is returned unchanged - a
 *       malformed response must never be corrupted by this module.</li>
 * </ul>
 */
final class JsonClamp {

    /** Documents larger than this are left alone; update payloads are far below it. */
    static final int MAX_INPUT_CHARS = 1 << 20;

    private JsonClamp() {
    }

    /**
     * @return the rewritten document, or the very same instance when nothing had to change
     */
    static String clamp(String json, int installedCode, String installedName) {
        if (json == null || json.isEmpty() || json.length() > MAX_INPUT_CHARS || installedCode <= 0) {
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
            Rewriter rewriter = new Rewriter(json, installedCode, installedName);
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

    /** Single-pass parser that copies the source verbatim except for clamped values. */
    private static final class Rewriter {

        private final String src;
        private final int installedCode;
        private final String installedName;
        private final StringBuilder out;
        private int pos;
        boolean changed;

        Rewriter(String src, int installedCode, String installedName) {
            this.src = src;
            this.installedCode = installedCode;
            this.installedName = installedName;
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
            String replacement = clampText(key, text);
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
            String replacement = clampNumber(key, token);
            if (replacement == null) {
                out.append(token);
            } else {
                out.append(replacement);
                changed = true;
            }
        }

        // -------------------------------------------------------------- clamping

        /**
         * @return the replacement text, or {@code null} to keep the original
         */
        private String clampText(String key, String text) {
            if (key == null || text.isEmpty()) {
                return null;
            }
            if (VersionRules.isNameKey(key)) {
                // "1.2.3" that claims to be newer than the installed "1.2.0".
                String clamped = VersionRules.newerName(text, installedName);
                if (clamped != null) {
                    return clamped;
                }
            }
            if (VersionRules.isCodeKey(key)) {
                // A code delivered as a string, e.g. "versionCode":"1500".
                Long parsed = parseLong(text);
                if (parsed != null && parsed > installedCode && parsed <= Integer.MAX_VALUE) {
                    return String.valueOf(installedCode);
                }
            }
            return null;
        }

        private String clampNumber(String key, String token) {
            if (key == null || token.isEmpty()) {
                return null;
            }
            if (!VersionRules.isCodeKey(key) && !VersionRules.isNameKey(key)) {
                return null;
            }
            Long parsed = parseLong(token);
            if (parsed == null) {
                return null;
            }
            if (parsed > installedCode && parsed <= Integer.MAX_VALUE) {
                return String.valueOf(installedCode);
            }
            return null;
        }

        private static Long parseLong(String text) {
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
