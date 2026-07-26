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
import java.util.TreeSet;

/**
 * INV-04: every key an example env file declares must also exist in {@code .env}.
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
 * <p><b>Where it stays silent, and why that is the point.</b> If no {@code .env}
 * is present it returns nothing. A well-run project gitignores {@code .env}, so
 * its absence means "we cannot see your file", not "your file is missing keys".
 * Reporting drift against a file we never read would be a false positive on
 * every correctly configured repository in existence -- and the A2 run measured
 * exactly that shape: only 4 of 28 repositories commit a {@code .env}.
 */
public final class Inv04EnvExampleDrift implements Invariant {

    /** Recognised stand-ins for "the file documenting what .env should contain". */
    private static final List<String> EXAMPLE_NAMES = List.of(
            ".env.example", ".env.sample", ".env.template", ".env.dist", ".env.defaults");

    private static final String DOT_ENV = ".env";

    @Override
    public String id() {
        return "INV-04";
    }

    @Override
    public String title() {
        return "every key declared in an example env file also exists in .env";
    }

    @Override
    public List<Finding> check(FactTable facts) {
        Set<String> present = presentFiles(facts);

        String dotEnv = present.stream()
                .filter(p -> p.equals(DOT_ENV) || p.endsWith("/" + DOT_ENV))
                .findFirst()
                .orElse(null);
        if (dotEnv == null) {
            return List.of();          // cannot see .env: say nothing
        }
        String example = present.stream()
                .filter(Inv04EnvExampleDrift::isExampleName)
                .findFirst()
                .orElse(null);
        if (example == null) {
            return List.of();          // nothing documents what .env should hold
        }

        Map<String, Fact> declaredInExample = declarations(facts, example);
        Set<String> declaredInDotEnv = declarations(facts, dotEnv).keySet();
        Path dotEnvPath = fileOf(facts, dotEnv);

        List<Finding> findings = new ArrayList<>();
        for (Map.Entry<String, Fact> e : declaredInExample.entrySet()) {
            String key = e.getKey();
            if (declaredInDotEnv.contains(key)) {
                continue;
            }
            findings.add(Finding.of(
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
        return List.copyOf(findings);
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

    private static boolean isExampleName(String relPath) {
        for (String n : EXAMPLE_NAMES) {
            if (relPath.equals(n) || relPath.endsWith("/" + n)) {
                return true;
            }
        }
        return false;
    }
}
