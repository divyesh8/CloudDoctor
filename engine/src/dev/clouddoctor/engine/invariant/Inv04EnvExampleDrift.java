package dev.clouddoctor.engine.invariant;

import dev.clouddoctor.engine.facts.Fact;
import dev.clouddoctor.engine.facts.FactTable;
import dev.clouddoctor.engine.facts.Urn;
import dev.clouddoctor.engine.finding.Finding;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * INV-04: every key an example env file declares must also exist in the
 * {@code .env} <b>beside it</b>.
 *
 * <p>The everyday failure this catches: a teammate adds {@code STRIPE_KEY} to
 * {@code .env.example}, you pull, and your app dies at startup on a variable you
 * never knew appeared.
 *
 * <p><b>Chosen as the first invariant deliberately.</b> It needs no interpolation
 * at all -- only which keys are declared where -- so it exercises the whole path
 * from artifact to finding while depending on nothing the A2 measurement could
 * have invalidated.
 *
 * <h2>Two silences, both load-bearing</h2>
 *
 * <p><b>No {@code .env} means no finding.</b> A well-run project gitignores it, so
 * its absence means "we cannot see your file", not "your file is missing keys".
 * The A2 run measured this shape exactly: only 6 of 57 repositories commit one.
 * Reporting drift against a file we never read would be a false positive on
 * nearly every correct repository in existence.
 *
 * <p><b>Pairing is per-directory.</b> An example file is only ever compared with
 * the {@code .env} in its own directory. An earlier version took the first
 * {@code .env} anywhere in the tree, which paired a monorepo's root
 * {@code .env.example} against {@code packages/prisma/.env} -- two files
 * documenting different projects -- and produced 299 findings across 5 of 74 real
 * repositories, essentially all of them false. Found by running the corpus, which
 * is the entire reason the corpus is built before the rules.
 */
public final class Inv04EnvExampleDrift implements Invariant {

    /**
     * Recognised stand-ins for "the file documenting what .env should contain",
     * in precedence order: when a directory holds several, the earliest wins, so
     * the choice is deterministic.
     */
    private static final List<String> EXAMPLE_NAMES = List.of(
            ".env.example", ".env.sample", ".env.template", ".env.dist", ".env.defaults");

    private static final String DOT_ENV = ".env";

    @Override
    public String id() {
        return "INV-04";
    }

    @Override
    public String title() {
        return "every key declared in an example env file also exists in the .env beside it";
    }

    @Override
    public List<Finding> check(FactTable facts) {
        Map<String, String> dotEnvByDir = new TreeMap<>();
        Map<String, String> exampleByDir = new TreeMap<>();

        for (String relPath : presentFiles(facts)) {
            String dir = dirOf(relPath);
            String name = nameOf(relPath);
            if (DOT_ENV.equals(name)) {
                dotEnvByDir.putIfAbsent(dir, relPath);
            } else if (EXAMPLE_NAMES.contains(name)) {
                String incumbent = exampleByDir.get(dir);
                if (incumbent == null || rank(name) < rank(nameOf(incumbent))) {
                    exampleByDir.put(dir, relPath);
                }
            }
        }

        List<Finding> findings = new ArrayList<>();
        for (Map.Entry<String, String> entry : dotEnvByDir.entrySet()) {
            String example = exampleByDir.get(entry.getKey());
            if (example != null) {
                findings.addAll(drift(facts, example, entry.getValue()));
            }
        }
        return List.copyOf(findings);
    }

    /** Keys declared in {@code example} but absent from {@code dotEnv}. */
    private List<Finding> drift(FactTable facts, String example, String dotEnv) {
        Map<String, Fact> declaredInExample = declarations(facts, example);
        Set<String> declaredInDotEnv = declarations(facts, dotEnv).keySet();
        Path dotEnvPath = fileOf(facts, dotEnv);

        List<Finding> out = new ArrayList<>();
        for (Map.Entry<String, Fact> e : declaredInExample.entrySet()) {
            String key = e.getKey();
            if (declaredInDotEnv.contains(key)) {
                continue;
            }
            out.add(Finding.of(
                    id(),
                    Finding.Severity.MAY_FAIL,
                    key + " is declared in " + example + " but missing from " + dotEnv,
                    List.of(Urn.env(key), Urn.file(dotEnv)),
                    List.of(Finding.Evidence.from(e.getValue(), "declared here"),
                            new Finding.Evidence(Fact.Origin.wholeFile(dotEnvPath),
                                    "no declaration of " + key + " in this file")),
                    "add " + key + " to " + dotEnv
                            + ", or remove it from " + example + " if it is obsolete"));
        }
        return out;
    }

    /** Repository-relative paths of every env file we actually read, sorted. */
    private static Set<String> presentFiles(FactTable facts) {
        Set<String> out = new TreeSet<>();
        for (Fact f : facts.byPredicate(Fact.Predicate.FILE_PRESENT)) {
            out.add(f.objectAsString());
        }
        return out;
    }

    /** Key to the fact that declared it, for one file, in file order. */
    private static Map<String, Fact> declarations(FactTable facts, String relPath) {
        Map<String, Fact> out = new LinkedHashMap<>();
        for (Fact f : facts.byPredicate(Fact.Predicate.DECLARED_IN)) {
            if (relPath.equals(f.objectAsString())) {
                out.putIfAbsent(f.subject().name(), f);
            }
        }
        return out;
    }

    private static Path fileOf(FactTable facts, String relPath) {
        for (Fact f : facts.byPredicate(Fact.Predicate.FILE_PRESENT)) {
            if (relPath.equals(f.objectAsString())) {
                return f.source().file();
            }
        }
        return Path.of(relPath);
    }

    /** Directory part of a forward-slashed relative path; {@code ""} for the root. */
    private static String dirOf(String relPath) {
        int slash = relPath.lastIndexOf('/');
        return slash < 0 ? "" : relPath.substring(0, slash);
    }

    private static String nameOf(String relPath) {
        int slash = relPath.lastIndexOf('/');
        return slash < 0 ? relPath : relPath.substring(slash + 1);
    }

    private static int rank(String exampleName) {
        int i = EXAMPLE_NAMES.indexOf(exampleName);
        return i < 0 ? Integer.MAX_VALUE : i;
    }
}
