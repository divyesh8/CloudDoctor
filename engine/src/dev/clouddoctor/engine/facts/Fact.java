package dev.clouddoctor.engine.facts;

import java.nio.file.Path;

/**
 * A single assertion about the repository, carrying mandatory provenance.
 *
 * <p>{@link Origin} is not optional. Because a fact cannot be constructed
 * without saying which line justifies it, evidence citation is structural
 * rather than something a rule author has to remember. An invariant physically
 * cannot produce a finding it is unable to point at.
 *
 * <p>{@link Predicate} deliberately has two members. The audit's rule applies:
 * add a predicate when an invariant needs it, never in anticipation.
 */
public record Fact(Urn subject, Predicate predicate, Object object, Origin source) {

    public enum Predicate {
        /**
         * The file named by {@code object} was read successfully.
         *
         * <p>Earned by INV-04, which cannot function without it: "this file does not
         * exist" and "this key is missing from the file" demand opposite behaviour,
         * and only the second is a finding. Without a file-level fact an invariant
         * cannot tell them apart, and would report drift against every repository
         * that correctly gitignores its .env.
         */
        FILE_PRESENT,
        /** Subject (an env var) is declared in the file named by {@code object}. */
        DECLARED_IN,
        /** Subject (an env var) resolves to the value named by {@code object}. */
        HAS_VALUE
    }

    /**
     * Where a fact came from. {@code line} is 1-based; 0 means "the file as a
     * whole" for facts about a file's existence rather than its contents.
     */
    public record Origin(Path file, int line, String excerpt) {

        public static Origin of(Path file, int line, String excerpt) {
            String trimmed = excerpt == null ? "" : excerpt.strip();
            return new Origin(file, line, trimmed.length() > 200
                    ? trimmed.substring(0, 200) + "..."
                    : trimmed);
        }

        public static Origin wholeFile(Path file) {
            return new Origin(file, 0, "");
        }
    }

    public Fact {
        if (subject == null || predicate == null || source == null) {
            throw new IllegalArgumentException("fact requires subject, predicate and source");
        }
    }

    public String objectAsString() {
        return object == null ? "" : object.toString();
    }
}
