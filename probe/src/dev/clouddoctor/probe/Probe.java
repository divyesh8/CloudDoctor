package dev.clouddoctor.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Measures the two assumptions the whole V1 design rests on.
 *
 * <p><b>A2 -- unknown-skip rate.</b> Under the soundness rule an invariant may
 * only speak when every value it depends on resolves to a literal. If most
 * values in real repositories are unresolvable, a sound checker is silent and
 * there is no product. This measures how often resolution succeeds.
 *
 * <p><b>A1 -- config-fix frequency.</b> How often do real projects commit fixes
 * to their compose files? If almost never, the pain we are targeting is rare.
 *
 * <h2>Two methodological caveats, both reported rather than hidden</h2>
 *
 * <p><b>Cloned repos understate resolvability.</b> A well-run project gitignores
 * {@code .env}, so a clean clone sees {@code .env.example} but not {@code .env}.
 * A real user runs this in a working copy where {@code .env} exists. So we report
 * a <i>strict</i> rate (only a committed {@code .env} counts) and a <i>loose</i>
 * rate ({@code .env.example} stands in for the developer's real file). The truth
 * for a real user sits at or above the loose figure.
 *
 * <p><b>Not all values matter equally.</b> An unresolvable {@code POSTGRES_PASSWORD}
 * costs the port-reachability invariant nothing. So we separately report the rate
 * over <i>invariant-relevant</i> values -- those naming or containing a host, port,
 * URL, or DSN. That subset is what actually decides the design.
 */
public final class Probe {

    private static final Pattern FIX_SHAPED = Pattern.compile(
            "(?i)\\b(fix|fixes|fixed|fixing|bug|broken|break|wrong|incorrect|typo"
            + "|mismatch|missing|revert|correct|repair|fail|failing)\\b");

    private static final Pattern CONFIG_WORD = Pattern.compile(
            "(?i)\\b(port|ports|env|environment|host|hostname|url|uri|dsn|addr|address"
            + "|password|passwd|user|username|db|database|postgres|postgresql|mysql|mariadb"
            + "|redis|mongo|network|networks|volume|volumes|healthcheck|health|depends"
            + "|connect|connection|credential|secret|compose|docker|service)\\b");

    /** Keys that a connectivity invariant would actually read. */
    private static final Pattern RELEVANT_KEY = Pattern.compile(
            "(?i)(^|_)(host|hosts|port|ports|url|uri|dsn|addr|address|endpoint|server|origin)($|_)");

    /** Values shaped like an address, even when the key is not obviously relevant. */
    private static final Pattern RELEVANT_VALUE = Pattern.compile(
            "(?i)(^[a-z][a-z0-9+.-]*://)|(\\b\\d{2,5}\\s*:\\s*\\d{2,5}\\b)|(localhost)"
            + "|(127\\.0\\.0\\.1)");

    private static final List<String> ENV_EXAMPLE_NAMES = List.of(
            ".env.example", ".env.sample", ".env.template", ".env.dist", ".env.defaults");

    private static final Interpolator INTERP = new Interpolator();

    /** Mutable counters for one measurement dimension. */
    private static final class Tally {
        long literal;
        long interpolatedKnown;
        final EnumMap<Value.Reason, Long> unknown = new EnumMap<>(Value.Reason.class);

        void add(Value v) {
            if (v instanceof Value.Known k) {
                if ("literal".equals(k.origin())) {
                    literal++;
                } else {
                    interpolatedKnown++;
                }
            } else if (v instanceof Value.Unknown u) {
                unknown.merge(u.reason(), 1L, Long::sum);
            }
        }

        long known() {
            return literal + interpolatedKnown;
        }

        long unknownTotal() {
            long n = 0;
            for (long v : unknown.values()) {
                n += v;
            }
            return n;
        }

        long total() {
            return known() + unknownTotal();
        }

        double unknownRate() {
            long t = total();
            return t == 0 ? 0.0 : (double) unknownTotal() / t;
        }
    }

    public static void main(String[] args) throws Exception {
        Path listFile = Path.of(args.length > 0 ? args[0] : "corpus/repos.txt");
        Path outDir = Path.of(args.length > 1 ? args[1] : "probe-results");

        List<String> slugs = RepoFetcher.readSlugs(listFile);

        Tally strict = new Tally();
        Tally loose = new Tally();
        Tally relevantStrict = new Tally();
        Tally relevantLoose = new Tally();
        Tally ports = new Tally();

        int analyzed = 0;
        int notCloned = 0;
        int noCompose = 0;
        int composeParsed = 0;
        int composeUnsupported = 0;
        int dotEnvCommitted = 0;
        int dotEnvExampleOnly = 0;
        int missingEnvFileRefs = 0;
        int unresolvableEnvFileRefs = 0;
        long servicesSeen = 0;

        Map<String, Integer> refusalReasons = new TreeMap<>();
        Map<String, Integer> externalNames = new LinkedHashMap<>();

        long a1Total = 0;
        long a1Fix = 0;
        long a1FixConfig = 0;
        List<String> perRepoA1 = new ArrayList<>();

        for (String slug : slugs) {
            Path dir = RepoFetcher.dirFor(slug);
            if (!Files.isDirectory(dir.resolve(".git"))) {
                notCloned++;
                continue;
            }
            List<Path> composeFiles = RepoFetcher.findComposeFiles(dir);
            if (composeFiles.isEmpty()) {
                noCompose++;
                continue;
            }
            analyzed++;

            boolean sawRealDotEnv = false;
            boolean sawExample = false;

            for (Path composeFile : composeFiles) {
                ComposeReader.Compose c;
                try {
                    c = ComposeReader.read(composeFile);
                } catch (IOException e) {
                    continue;
                }
                if (c.unsupported()) {
                    composeUnsupported++;
                    refusalReasons.merge(c.unsupportedReason(), 1, Integer::sum);
                    continue;
                }
                composeParsed++;

                Path projectDir = composeFile.getParent();
                Map<String, DotEnvReader.Entry> realDotEnv =
                        readIfPresent(projectDir.resolve(".env"));
                Map<String, DotEnvReader.Entry> exampleDotEnv = Map.of();
                if (!realDotEnv.isEmpty()) {
                    sawRealDotEnv = true;
                } else {
                    for (String n : ENV_EXAMPLE_NAMES) {
                        Map<String, DotEnvReader.Entry> m = readIfPresent(projectDir.resolve(n));
                        if (!m.isEmpty()) {
                            exampleDotEnv = m;
                            sawExample = true;
                            break;
                        }
                    }
                }
                Map<String, DotEnvReader.Entry> looseScope =
                        realDotEnv.isEmpty() ? exampleDotEnv : realDotEnv;

                for (ComposeReader.Service svc : c.services()) {
                    servicesSeen++;

                    for (String ref : svc.envFiles()) {
                        // An env_file path is itself a config value and may be
                        // interpolated: env_file: ${DC_ENV_FILE:-.env}. Resolve it
                        // before touching the filesystem -- an unresolvable path is a
                        // value we cannot know, not a file we can try to open.
                        if (!(classify(ref, looseScope) instanceof Value.Known knownRef)) {
                            unresolvableEnvFileRefs++;
                            continue;
                        }
                        Path p = safeResolve(projectDir, knownRef.text());
                        if (p == null || !Files.isRegularFile(p)) {
                            missingEnvFileRefs++;
                            continue;
                        }
                        for (var e : readIfPresent(p).values()) {
                            record(e.key(), e.value(), realDotEnv, looseScope,
                                    strict, loose, relevantStrict, relevantLoose, externalNames);
                        }
                    }

                    for (ComposeReader.EnvDecl d : svc.environment()) {
                        record(d.key(), d.rawValue(), realDotEnv, looseScope,
                                strict, loose, relevantStrict, relevantLoose, externalNames);
                    }

                    for (String portSpec : svc.ports()) {
                        ports.add(classify(portSpec, looseScope));
                    }
                }
            }

            if (sawRealDotEnv) {
                dotEnvCommitted++;
            } else if (sawExample) {
                dotEnvExampleOnly++;
            }

            long[] a1 = scanHistory(dir, composeFiles);
            a1Total += a1[0];
            a1Fix += a1[1];
            a1FixConfig += a1[2];
            perRepoA1.add(slug + "\t" + a1[0] + "\t" + a1[1] + "\t" + a1[2]);
        }

        // ---- report --------------------------------------------------------

        System.out.println();
        System.out.println("======================================================================");
        System.out.println(" A1 / A2 VALIDATION");
        System.out.println("======================================================================");
        System.out.printf("candidates %d   analyzed %d   not-cloned %d   no-compose %d%n",
                slugs.size(), analyzed, notCloned, noCompose);
        System.out.printf("compose files parsed %d   refused %d   services %d%n",
                composeParsed, composeUnsupported, servicesSeen);
        System.out.printf(".env committed %d repos   only .env.example %d repos%n",
                dotEnvCommitted, dotEnvExampleOnly);
        System.out.printf("env_file refs: %d point at absent files, %d have unresolvable paths%n",
                missingEnvFileRefs, unresolvableEnvFileRefs);

        System.out.println();
        System.out.println("--- A2: unknown-skip rate (the number that decides soundness) ---");
        printTally("all values, strict (.env only)", strict);
        printTally("all values, loose (.env.example stands in)", loose);
        printTally("INVARIANT-RELEVANT, strict", relevantStrict);
        printTally("INVARIANT-RELEVANT, loose", relevantLoose);
        printTally("port specs, loose", ports);

        if (!refusalReasons.isEmpty()) {
            System.out.println();
            System.out.println("--- compose files refused (reader declined to guess) ---");
            refusalReasons.forEach((k, v) -> System.out.printf("  %-28s %d%n", k, v));
        }

        List<Map.Entry<String, Integer>> topExternal = new ArrayList<>(externalNames.entrySet());
        topExternal.sort(Comparator.<Map.Entry<String, Integer>>comparingInt(Map.Entry::getValue)
                .reversed());
        if (!topExternal.isEmpty()) {
            System.out.println();
            System.out.println("--- most common unresolvable variable names (loose scope) ---");
            for (int i = 0; i < Math.min(20, topExternal.size()); i++) {
                var e = topExternal.get(i);
                System.out.printf("  %-38s %d%n", e.getKey(), e.getValue());
            }
        }

        System.out.println();
        System.out.println("--- A1: config-fix frequency in compose history ---");
        System.out.printf("commits touching compose files: %d%n", a1Total);
        System.out.printf("  fix-shaped subject:                 %d  (%.1f%%)%n",
                a1Fix, pct(a1Fix, a1Total));
        System.out.printf("  fix-shaped AND config vocabulary:   %d  (%.1f%%)%n",
                a1FixConfig, pct(a1FixConfig, a1Total));
        if (analyzed > 0) {
            System.out.printf("  mean config fixes per repo:         %.1f%n",
                    (double) a1FixConfig / analyzed);
        }
        System.out.println("======================================================================");

        writeJson(outDir, slugs.size(), analyzed, notCloned, noCompose, composeParsed,
                composeUnsupported, servicesSeen, dotEnvCommitted, dotEnvExampleOnly,
                missingEnvFileRefs, strict, loose, relevantStrict, relevantLoose, ports,
                a1Total, a1Fix, a1FixConfig, perRepoA1);
        System.out.println("wrote " + outDir.resolve("a1a2.json").toAbsolutePath());
    }

    // ---- measurement ------------------------------------------------------

    private static void record(String key, String rawValue,
                               Map<String, DotEnvReader.Entry> strictScope,
                               Map<String, DotEnvReader.Entry> looseScope,
                               Tally strict, Tally loose,
                               Tally relevantStrict, Tally relevantLoose,
                               Map<String, Integer> externalNames) {
        Value s = classify(rawValue, strictScope);
        Value l = classify(rawValue, looseScope);
        strict.add(s);
        loose.add(l);

        if (isRelevant(key, rawValue)) {
            relevantStrict.add(s);
            relevantLoose.add(l);
        }
        if (l instanceof Value.Unknown u && u.reason() == Value.Reason.EXTERNAL) {
            String name = (u.detail() == null || u.detail().isBlank()) ? key : u.detail();
            externalNames.merge(name.split(" ")[0], 1, Integer::sum);
        }
    }

    private static Value classify(String raw, Map<String, DotEnvReader.Entry> scope) {
        if (raw == null) {
            return new Value.Unknown(Value.Reason.EXTERNAL, "<shell pass-through>");
        }
        if (raw.indexOf('$') < 0) {
            return new Value.Known(raw, "literal");
        }
        return INTERP.resolve(raw, name -> {
            DotEnvReader.Entry e = scope.get(name);
            return e == null ? Optional.empty() : Optional.of(e.value());
        });
    }

    private static boolean isRelevant(String key, String rawValue) {
        if (key != null && RELEVANT_KEY.matcher(key).find()) {
            return true;
        }
        return rawValue != null && RELEVANT_VALUE.matcher(rawValue).find();
    }

    /** Returns {@code [totalCommits, fixShaped, fixShapedWithConfigWord]}. */
    private static long[] scanHistory(Path dir, List<Path> composeFiles) {
        List<String> cmd = new ArrayList<>(List.of(
                "git", "-C", dir.toString(), "log", "--no-merges", "--format=%s", "--"));
        for (Path p : composeFiles) {
            cmd.add(dir.relativize(p).toString().replace('\\', '/'));
        }
        try {
            RepoFetcher.Exec e = RepoFetcher.run(dir, 120, cmd.toArray(new String[0]));
            if (e.exit() != 0) {
                return new long[] {0, 0, 0};
            }
            long total = 0;
            long fix = 0;
            long fixCfg = 0;
            for (String subject : e.out().split("\n")) {
                String s = subject.strip();
                if (s.isEmpty()) {
                    continue;
                }
                total++;
                if (FIX_SHAPED.matcher(s).find()) {
                    fix++;
                    if (CONFIG_WORD.matcher(s).find()) {
                        fixCfg++;
                    }
                }
            }
            return new long[] {total, fix, fixCfg};
        } catch (Exception ex) {
            return new long[] {0, 0, 0};
        }
    }

    /**
     * Windows rejects paths containing ':', so a still-unresolved {@code ${VAR:-default}}
     * would throw instead of being counted. A malformed path must never abort a
     * corpus run.
     */
    private static Path safeResolve(Path base, String rel) {
        try {
            return base.resolve(rel.replace('\\', '/')).normalize();
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    private static Map<String, DotEnvReader.Entry> readIfPresent(Path p) {
        try {
            return Files.isRegularFile(p) ? DotEnvReader.read(p) : Map.of();
        } catch (IOException e) {
            return Map.of();
        }
    }

    // ---- output -----------------------------------------------------------

    private static void printTally(String label, Tally t) {
        System.out.printf("  %-44s n=%-7d unknown %5.1f%%   (literal %d, resolved %d)%n",
                label, t.total(), t.unknownRate() * 100, t.literal, t.interpolatedKnown);
        if (t.unknownTotal() > 0) {
            StringBuilder sb = new StringBuilder("        reasons: ");
            t.unknown.forEach((r, n) -> sb.append(r).append('=').append(n).append("  "));
            System.out.println(sb.toString().stripTrailing());
        }
    }

    private static double pct(long num, long den) {
        return den == 0 ? 0.0 : 100.0 * num / den;
    }

    private static void writeJson(Path outDir, int candidates, int analyzed, int notCloned,
                                  int noCompose, int composeParsed, int composeUnsupported,
                                  long services, int dotEnvCommitted, int dotEnvExampleOnly,
                                  int missingEnvFileRefs, Tally strict, Tally loose,
                                  Tally relevantStrict, Tally relevantLoose, Tally ports,
                                  long a1Total, long a1Fix, long a1FixConfig,
                                  List<String> perRepoA1) throws IOException {
        Files.createDirectories(outDir);
        StringBuilder j = new StringBuilder();
        j.append("{\n  \"schemaVersion\": 1,\n");
        j.append("  \"corpus\": {")
         .append("\"candidates\": ").append(candidates)
         .append(", \"analyzed\": ").append(analyzed)
         .append(", \"notCloned\": ").append(notCloned)
         .append(", \"noCompose\": ").append(noCompose)
         .append(", \"composeParsed\": ").append(composeParsed)
         .append(", \"composeRefused\": ").append(composeUnsupported)
         .append(", \"services\": ").append(services)
         .append(", \"dotEnvCommitted\": ").append(dotEnvCommitted)
         .append(", \"dotEnvExampleOnly\": ").append(dotEnvExampleOnly)
         .append(", \"missingEnvFileRefs\": ").append(missingEnvFileRefs)
         .append("},\n");
        j.append("  \"a2\": {\n");
        j.append("    \"allStrict\": ").append(tallyJson(strict)).append(",\n");
        j.append("    \"allLoose\": ").append(tallyJson(loose)).append(",\n");
        j.append("    \"relevantStrict\": ").append(tallyJson(relevantStrict)).append(",\n");
        j.append("    \"relevantLoose\": ").append(tallyJson(relevantLoose)).append(",\n");
        j.append("    \"portsLoose\": ").append(tallyJson(ports)).append("\n  },\n");
        j.append("  \"a1\": {")
         .append("\"composeCommits\": ").append(a1Total)
         .append(", \"fixShaped\": ").append(a1Fix)
         .append(", \"fixShapedWithConfigWord\": ").append(a1FixConfig)
         .append("}\n}\n");
        Files.writeString(outDir.resolve("a1a2.json"), j.toString(), StandardCharsets.UTF_8);

        List<String> sorted = new ArrayList<>(perRepoA1);
        sorted.sort(null);
        Files.writeString(outDir.resolve("a1-per-repo.tsv"),
                "# slug\tcomposeCommits\tfixShaped\tfixShapedWithConfigWord\n"
                        + String.join("\n", sorted) + "\n",
                StandardCharsets.UTF_8);
    }

    private static String tallyJson(Tally t) {
        StringBuilder sb = new StringBuilder("{");
        sb.append("\"n\": ").append(t.total())
          .append(", \"literal\": ").append(t.literal)
          .append(", \"interpolatedKnown\": ").append(t.interpolatedKnown)
          .append(", \"unknown\": ").append(t.unknownTotal())
          .append(", \"unknownRate\": ")
          .append(String.format(Locale.ROOT, "%.4f", t.unknownRate()))
          .append(", \"byReason\": {");
        boolean first = true;
        for (var e : t.unknown.entrySet()) {
            if (!first) {
                sb.append(", ");
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\": ").append(e.getValue());
        }
        return sb.append("}}").toString();
    }

    private Probe() {}
}
