package dev.clouddoctor.engine.finding;

import dev.clouddoctor.engine.facts.Fact;
import dev.clouddoctor.engine.facts.Urn;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;

/**
 * One violated invariant, with the evidence that proves it.
 *
 * <p><b>No confidence field.</b> Every V1 finding is proven from values that all
 * resolved to literals, and a probability attached to a proof is theatre.
 * Severity says how bad it is; the evidence says why it is true. Confidence
 * returns only when log-assisted inference does, and a PROVEN/INFERRED
 * discriminator can arrive with it -- not before it means anything.
 *
 * <p><b>Identity comes from subjects, not positions.</b> {@code id} is derived
 * from the rule plus the sorted subject URNs, so it survives reformatting and
 * line insertion. The offending <i>values</i> are deliberately excluded: if a
 * port is wrong at 5433 and the author changes it to 5434, still wrong, that is
 * the same unresolved problem and must keep the same id. Including values would
 * make every failed fix attempt look like progress -- exactly the signal an
 * agent iterating on a fix must not be given.
 *
 * <p>V1 ids are internal. We do not promise stability until the URN grammar has
 * survived the multi-environment invariant.
 */
public record Finding(String id,
                      String rule,
                      Severity severity,
                      String title,
                      List<Urn> subjects,
                      List<Evidence> evidence,
                      String fix) {

    public enum Severity {
        /** Proven to break at build or start time. */
        WILL_FAIL,
        /** Proven inconsistent, but whether it breaks depends on runtime conditions. */
        MAY_FAIL
    }

    /**
     * One cited line. The list order carries the argument: state the claim, then
     * the thing that contradicts it. No role enum -- the audit cut three roles
     * invented before any consumer needed them; ordering has been enough so far.
     */
    public record Evidence(Fact.Origin origin, String note) {

        public static Evidence from(Fact fact, String note) {
            return new Evidence(fact.source(), note);
        }
    }

    public Finding {
        if (rule == null || rule.isBlank()) {
            throw new IllegalArgumentException("finding requires a rule id");
        }
        if (subjects == null || subjects.isEmpty()) {
            throw new IllegalArgumentException(
                    "finding requires at least one subject: identity depends on it");
        }
        if (evidence == null || evidence.isEmpty()) {
            throw new IllegalArgumentException(
                    "finding requires evidence: an unciteable claim must not be emitted");
        }
        subjects = List.copyOf(subjects);
        evidence = List.copyOf(evidence);
    }

    /** Builds a finding and computes its id from rule + sorted subjects. */
    public static Finding of(String rule,
                             Severity severity,
                             String title,
                             List<Urn> subjects,
                             List<Evidence> evidence,
                             String fix) {
        List<Urn> sorted = new ArrayList<>(subjects);
        sorted.sort(null);
        return new Finding(computeId(rule, sorted), rule, severity, title,
                sorted, evidence, fix);
    }

    static String computeId(String rule, List<Urn> sortedSubjects) {
        StringBuilder material = new StringBuilder(rule);
        for (Urn u : sortedSubjects) {
            material.append(' ').append(u);
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(material.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {          // 64 bits is ample for per-repo counts
                hex.append(String.format("%02x", digest[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every JRE", e);
        }
    }
}
