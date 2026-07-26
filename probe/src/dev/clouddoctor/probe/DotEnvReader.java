package dev.clouddoctor.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reads {@code .env} / {@code .env.example} style files.
 *
 * <p>Decoding is lenient on purpose: these files come from arbitrary public
 * repositories and a malformed byte must not abort a corpus run. Invalid UTF-8
 * becomes U+FFFD rather than an exception.
 *
 * <p>Values are stored raw. Interpolation happens later, in {@link Interpolator},
 * because precedence depends on the surrounding compose scope.
 */
public final class DotEnvReader {

    public record Entry(String key, String value, int line) {}

    public static Map<String, Entry> read(Path file) throws IOException {
        Map<String, Entry> out = new LinkedHashMap<>();
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        String[] lines = text.split("\r\n|\r|\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i].strip();
            if (raw.isEmpty() || raw.charAt(0) == '#') {
                continue;
            }
            if (raw.startsWith("export ")) {
                raw = raw.substring("export ".length()).strip();
            }
            int eq = raw.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = raw.substring(0, eq).strip();
            if (!isPlausibleKey(key)) {
                continue;
            }
            out.put(key, new Entry(key, unquote(raw.substring(eq + 1).strip()), i + 1));
        }
        return out;
    }

    private static boolean isPlausibleKey(String k) {
        if (k.isEmpty()) {
            return false;
        }
        for (int i = 0; i < k.length(); i++) {
            char c = k.charAt(i);
            boolean ok = c == '_' || c == '.'
                    || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                    || (i > 0 && c >= '0' && c <= '9');
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String unquote(String v) {
        if (v.length() >= 2) {
            char a = v.charAt(0);
            char b = v.charAt(v.length() - 1);
            if (a == '"' && b == '"') {
                return v.substring(1, v.length() - 1)
                        .replace("\\n", "\n")
                        .replace("\\\"", "\"");
            }
            if (a == '\'' && b == '\'') {
                return v.substring(1, v.length() - 1);
            }
        }
        int hash = v.indexOf(" #");   // inline comment, unquoted values only
        return hash >= 0 ? v.substring(0, hash).strip() : v;
    }

    private DotEnvReader() {}
}
