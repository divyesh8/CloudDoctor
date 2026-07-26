package dev.clouddoctor.engine.facts;

/**
 * Canonical identifier for an entity the engine reasons about.
 *
 * <p>Findings derive their identity from the URNs of their subjects rather than
 * from file positions, because text is the least stable thing in a repository:
 * inserting one line at the top of a file would re-key every finding below it,
 * whereas {@code service:web} survives reformatting, key reordering and file
 * splitting untouched.
 *
 * <p><b>The grammar is frozen material.</b> Changing how a URN is spelled
 * re-keys every stored finding id, which invalidates adjudication labels and
 * user suppressions. Treat any change here as a breaking change.
 *
 * <p><b>V1 ids are internal.</b> Per the architecture audit we do not yet
 * publish finding ids as stable: the multi-environment invariant may still need
 * an environment dimension in the URN. Promise stability at v1.0, once the
 * grammar's real shape is known.
 */
public record Urn(String kind, String name) implements Comparable<Urn> {

    public Urn {
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("urn kind must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("urn name must not be blank");
        }
    }

    public static Urn service(String name) {
        return new Urn("service", name);
    }

    /** An environment variable, identified by name alone. */
    public static Urn env(String name) {
        return new Urn("env", name);
    }

    /** A file, identified by its repository-relative path with forward slashes. */
    public static Urn file(String relativePath) {
        return new Urn("file", relativePath.replace('\\', '/'));
    }

    public static Urn network(String name) {
        return new Urn("network", name);
    }

    @Override
    public int compareTo(Urn other) {
        int k = kind.compareTo(other.kind);
        return k != 0 ? k : name.compareTo(other.name);
    }

    @Override
    public String toString() {
        return kind + ":" + name;
    }
}
