package dev.clouddoctor.engine.invariant;

import dev.clouddoctor.engine.facts.FactTable;
import dev.clouddoctor.engine.finding.Finding;
import java.util.List;

/**
 * A checkable property of a repository's configuration.
 *
 * <p>Invariants are Java classes, not data. The audit reversed an earlier
 * decision here: predicates need URL parsing, version-range comparison, memory
 * unit arithmetic and namespace resolution, and expressing that in YAML means
 * inventing a programming language, then writing its schema, loader, validator
 * and interpreter -- while giving up type safety, IDE navigation and stack
 * traces. Revisit at 100+ rules or the first external contributor.
 *
 * <p><b>The soundness contract.</b> An implementation may return a finding only
 * when every value it relied on resolved to a literal. If anything it needs is
 * unknown, it returns nothing. False negatives are acceptable; a false positive
 * costs more trust than ten true positives earn.
 *
 * <p>Implementations must be deterministic and side-effect free: same facts in,
 * same findings out, in the same order, on any machine.
 */
public interface Invariant {

    /** Stable identifier, e.g. {@code "INV-04"}. Appears in every finding. */
    String id();

    /** One line, present tense, describing what must hold. */
    String title();

    /** Findings in deterministic order, or an empty list. Never null. */
    List<Finding> check(FactTable facts);
}
