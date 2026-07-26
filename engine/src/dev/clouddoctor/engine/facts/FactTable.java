package dev.clouddoctor.engine.facts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The engine's working set of facts.
 *
 * <p><b>A table, not a graph.</b> The architecture audit found that almost every
 * V1 invariant is a two-entity comparison -- a join, not a traversal -- and the
 * few that need hops need two or three over a handful of nodes. Calling this a
 * graph invited a platform we are not building. Two indexes serve all ten
 * invariants; add adjacency when an invariant actually needs to walk.
 *
 * <p>Iteration order is insertion order, and the indexes are sorted maps, so
 * output is reproducible run to run. That is a requirement, not a nicety: the
 * determinism guarantee says identical inputs give byte-identical output, and
 * a HashMap iterated into a report would quietly break it.
 */
public final class FactTable {

    private final List<Fact> facts = new ArrayList<>();
    private final Map<Urn, List<Fact>> bySubject = new TreeMap<>();
    private final Map<Fact.Predicate, List<Fact>> byPredicate =
            new EnumMap<>(Fact.Predicate.class);

    public void add(Fact fact) {
        facts.add(fact);
        bySubject.computeIfAbsent(fact.subject(), k -> new ArrayList<>()).add(fact);
        byPredicate.computeIfAbsent(fact.predicate(), k -> new ArrayList<>()).add(fact);
    }

    public void addAll(Iterable<Fact> toAdd) {
        for (Fact f : toAdd) {
            add(f);
        }
    }

    public List<Fact> all() {
        return Collections.unmodifiableList(facts);
    }

    public List<Fact> bySubject(Urn subject) {
        return Collections.unmodifiableList(bySubject.getOrDefault(subject, List.of()));
    }

    public List<Fact> byPredicate(Fact.Predicate predicate) {
        return Collections.unmodifiableList(byPredicate.getOrDefault(predicate, List.of()));
    }

    /** Subjects in sorted order, so callers that iterate produce stable output. */
    public List<Urn> subjects() {
        return List.copyOf(bySubject.keySet());
    }

    /** Facts for one subject narrowed to one predicate. */
    public List<Fact> find(Urn subject, Fact.Predicate predicate) {
        List<Fact> out = new ArrayList<>();
        for (Fact f : bySubject(subject)) {
            if (f.predicate() == predicate) {
                out.add(f);
            }
        }
        return out;
    }

    /**
     * Subjects of a predicate grouped by the object they point at, preserving
     * insertion order within each group.
     */
    public Map<String, List<Urn>> groupByObject(Fact.Predicate predicate) {
        Map<String, List<Urn>> out = new LinkedHashMap<>();
        for (Fact f : byPredicate(predicate)) {
            out.computeIfAbsent(f.objectAsString(), k -> new ArrayList<>()).add(f.subject());
        }
        return out;
    }

    public int size() {
        return facts.size();
    }

    @Override
    public String toString() {
        return "FactTable[" + facts.size() + " facts, " + bySubject.size() + " subjects]";
    }
}
