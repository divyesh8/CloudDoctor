package dev.clouddoctor.probe;

/**
 * The outcome of attempting to resolve a configuration value to a literal.
 *
 * <p>Two cases only. The architecture audit cut {@code Conflicting} (needed
 * solely by the multi-environment invariant, which is not in V1) and folded
 * {@code Absent} into {@link Reason#EXTERNAL}. Add cases back when an
 * invariant earns them, not before.
 */
public sealed interface Value {

    /** Resolved to a literal. {@code origin} records where the value came from. */
    record Known(String text, String origin) implements Value {}

    /** Not resolvable. Under the soundness rule this means the checker stays silent. */
    record Unknown(Reason reason, String detail) implements Value {}

    enum Reason {
        /** Referenced but defined nowhere visible; supplied by shell or CI at runtime. */
        EXTERNAL,
        /** Declared via env_file that is absent from the tree (usually a gitignored .env). */
        MISSING_FILE,
        /** Syntax we refuse to guess at, e.g. command substitution. */
        UNSUPPORTED_SYNTAX,
        /** Self-referential interpolation. */
        CYCLE
    }

    default boolean isKnown() {
        return this instanceof Known;
    }
}
