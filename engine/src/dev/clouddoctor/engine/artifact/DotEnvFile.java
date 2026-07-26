package dev.clouddoctor.engine.artifact;

import dev.clouddoctor.engine.facts.Fact;
import dev.clouddoctor.engine.facts.Urn;
import dev.clouddoctor.engine.value.Interpolator;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * A {@code .env} / {@code .env.example} file.
 *
 * <p>Concrete on purpose. There is no {@code ArtifactParser} interface: dotenv,
 * compose YAML and Dockerfile grammar have nothing meaningful in common, and a
 * shared interface would force a lowest common denominator that fits none of
 * them. Extract one when a seventh reader shows what is actually shared.
 *
 * <p>Decoding is lenient -- malformed bytes become U+FFFD rather than throwing,
 * because one badly encoded file in a corpus run must not abort the run.
 *
 * <p>Values are kept raw. Interpolation is a separate step because precedence
 * depends on the surrounding compose scope, which this reader knows nothing about.
 */
public final class DotEnvFile {

    public record Entry(String key, String rawValue, int line, String rawLine) {}

    private final Path path;
    private final String relPath;
    private final Map<String, Entry> entries;

    private DotEnvFile(Path path, String relPath, Map<String, Entry> entries) {
        this.path = path;
        this.relPath = relPath;
        this.entries = entries;
    }

    public static DotEnvFile read(Path repoRoot, Path file) throws IOException {
        Map<String, Entry> found = new LinkedHashMap<>();
        String text = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        String[] lines = text.split("\r\n|\r|\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String original = lines[i];
            String raw = original.strip();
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
            found.put(key, new Entry(key, unquote(raw.substring(eq + 1).strip()),
                    i + 1, original));
        }
        return new DotEnvFile(file, relativize(repoRoot, file), found);
    }

    public Path path() {
        return path;
    }

    /** Repository-relative path with forward slashes, suitable for a {@link Urn}. */
    public String relPath() {
        return relPath;
    }

    public Map<String, Entry> entries() {
        return Collections.unmodifiableMap(entries);
    }

    public Optional<Entry> get(String key) {
        return Optional.ofNullable(entries.get(key));
    }

    /** This file as a lookup scope for the interpolator. */
    public Interpolator.Scope asScope() {
        return name -> Optional.ofNullable(entries.get(name)).map(Entry::rawValue);
    }

    /**
     * One {@code FILE_PRESENT} fact for the file itself, then a {@code DECLARED_IN}
     * fact per key. The file-level fact matters for soundness: without it an
     * invariant cannot tell "this file does not exist" from "this key is missing
     * from it", and those demand opposite behaviour.
     */
    public List<Fact> facts() {
        List<Fact> out = new ArrayList<>(entries.size() + 1);
        out.add(new Fact(Urn.file(relPath), Fact.Predicate.FILE_PRESENT, relPath,
                Fact.Origin.wholeFile(path)));
        for (Entry e : entries.values()) {
            out.add(new Fact(Urn.env(e.key()), Fact.Predicate.DECLARED_IN, relPath,
                    Fact.Origin.of(path, e.line(), e.rawLine())));
        }
        return out;
    }

    private static String relativize(Path repoRoot, Path file) {
        try {
            return repoRoot.relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return file.getFileName().toString();
        }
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
}
