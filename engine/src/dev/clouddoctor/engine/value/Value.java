package dev.clouddoctor.engine.value;

/**
 * The outcome of attempting to resolve a configuration value to a literal.
 *
 * <p>Under the soundness rule an invariant may only speak when every value it
 * reads is {@link Known}. {@link Unknown} means silence.
 *
 * <p><b>Why {@link Reason#PASS_THROUGH} is separate from {@link Reason#EXTERNAL}.</b>
 * The A2 measurement over 28 real repositories found 913 unresolvable values, of
 * which 800 were {@code environment: - FOO} declarations -- the author explicitly
 * saying "this arrives from my shell or CI." Folding those into EXTERNAL made the
 * unknown rate read 51% when genuine interpolation failure was 6%. The two are
 * different facts: one is a value nobody wrote down, the other is a value we
 * failed to follow. Any metric that conflates them misleads.
 */
public sealed interface Value {

    /** Resolved to a literal. {@code origin} records how it was obtained. */
    record Known(String text, String origin) implements Value {}

    /** Not resolvable, so no invariant may rely on it. */
    record Unknown(Reason reason, String detail) implements Value {}

    enum Reason {
        /** A reference we could not follow: named but defined nowhere visible. */
        EXTERNAL,
        /** Declared with no value at all, i.e. deliberately supplied by the host. */
        PASS_THROUGH,
        /** Declared via env_file that is absent from the tree, usually a gitignored .env. */
        MISSING_FILE,
        /** Syntax we refuse to guess at, e.g. command substitution. */
        UNSUPPORTED_SYNTAX,
        /** Self-referential interpolation. */
        CYCLE
    }

    static Value literal(String text) {
        return new Known(text, "literal");
    }

    static Value passThrough(String name) {
        return new Unknown(Reason.PASS_THROUGH, name);
    }

    default boolean isKnown() {
        return this instanceof Known;
    }

    /** The literal text, or {@code null} when unknown. Callers must check first. */
    default String textOrNull() {
        return this instanceof Known k ? k.text() : null;
    }
}
