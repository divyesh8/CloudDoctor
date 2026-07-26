package dev.clouddoctor.test;

import dev.clouddoctor.engine.Engine;
import dev.clouddoctor.engine.finding.Finding;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Dependency-free tests. No JUnit, no build tool -- {@code javac} and a main method.
 *
 * <p>The important cases here are the negative ones. Proving INV-04 fires is easy;
 * proving it stays quiet when it cannot see {@code .env} is what makes the
 * zero-false-positive claim mean anything, and ~90% of real repositories are in
 * exactly that state.
 */
public final class EngineTest {

    private static int passed;
    private static final List<String> failures = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        firesWhenExampleDeclaresAKeyDotEnvOmits();
        silentWhenDotEnvIsAbsent();
        silentWhenNoExampleFileExists();
        silentWhenDotEnvCoversEveryExampleKey();
        silentWhenTheOnlyDotEnvIsInAnotherDirectory();
        firesWithinASubdirectory();
        idIsStableAcrossRunsAndIndependentOfLineNumbers();
        outputIsDeterministicAcrossRuns();
        commentsAndBlankLinesAreNotKeys();

        System.out.printf("%n%d passed, %d failed%n", passed, failures.size());
        for (String f : failures) {
            System.out.println("  FAILED: " + f);
        }
        System.exit(failures.isEmpty() ? 0 : 1);
    }

    // ---- cases ------------------------------------------------------------

    private static void firesWhenExampleDeclaresAKeyDotEnvOmits() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "DB_HOST=localhost\nSTRIPE_KEY=sk_test_123\n");
        write(repo, ".env", "DB_HOST=localhost\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("fires: exactly one finding", found.size() == 1, "got " + found.size());
        if (found.size() == 1) {
            Finding f = found.get(0);
            check("fires: rule is INV-04", "INV-04".equals(f.rule()), f.rule());
            check("fires: names the missing key", f.title().contains("STRIPE_KEY"), f.title());
            check("fires: does not name the present key",
                    !f.title().contains("DB_HOST"), f.title());
            check("fires: cites two lines", f.evidence().size() == 2,
                    "got " + f.evidence().size());
            check("fires: severity is MAY_FAIL",
                    f.severity() == Finding.Severity.MAY_FAIL, String.valueOf(f.severity()));
        }
    }

    /** The case that protects ~90% of real repositories from a false positive. */
    private static void silentWhenDotEnvIsAbsent() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "DB_HOST=localhost\nSTRIPE_KEY=sk_test_123\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("silent when .env absent", found.isEmpty(), "got " + found.size() + " finding(s)");
    }

    private static void silentWhenNoExampleFileExists() throws IOException {
        Path repo = repo();
        write(repo, ".env", "DB_HOST=localhost\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("silent when no example file", found.isEmpty(), "got " + found.size());
    }

    private static void silentWhenDotEnvCoversEveryExampleKey() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "A=1\nB=2\n");
        write(repo, ".env", "A=9\nB=8\nC=7\n");   // extra keys in .env are fine

        List<Finding> found = new Engine().check(repo).findings();
        check("silent when .env is a superset", found.isEmpty(), "got " + found.size());
    }

    /**
     * Regression test for the false-positive class the corpus sweep exposed: a
     * monorepo root {@code .env.example} paired against {@code packages/prisma/.env}
     * produced 299 bogus findings across 5 of 74 real repositories.
     */
    private static void silentWhenTheOnlyDotEnvIsInAnotherDirectory() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "APP_KEY=1\nSTRIPE_KEY=2\n");
        Files.createDirectories(repo.resolve("packages/prisma"));
        write(repo, "packages/prisma/.env", "DATABASE_URL=postgres://x\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("silent when .env is in a different directory", found.isEmpty(),
                "got " + found.size() + ": " + titles(found));
    }

    private static void firesWithinASubdirectory() throws IOException {
        Path repo = repo();
        Files.createDirectories(repo.resolve("services/api"));
        write(repo, "services/api/.env.example", "A=1\nMISSING=2\n");
        write(repo, "services/api/.env", "A=1\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("fires: pairs files inside the same subdirectory", found.size() == 1,
                "got " + found.size() + ": " + titles(found));
        if (found.size() == 1) {
            check("fires: subdirectory finding names the right key",
                    found.get(0).title().contains("MISSING"), found.get(0).title());
        }
    }

    /**
     * Identity must survive an edit that changes line numbers but not the problem.
     * If ids moved, every stored suppression and adjudication label would break on
     * a whitespace commit.
     */
    private static void idIsStableAcrossRunsAndIndependentOfLineNumbers() throws IOException {
        Path a = repo();
        write(a, ".env.example", "STRIPE_KEY=x\n");
        write(a, ".env", "");

        Path b = repo();
        write(b, ".env.example", "# a comment\n\n# another\nSTRIPE_KEY=x\n");
        write(b, ".env", "\n\n");

        List<Finding> fa = new Engine().check(a).findings();
        List<Finding> fb = new Engine().check(b).findings();
        check("id: both repos produce one finding",
                fa.size() == 1 && fb.size() == 1, fa.size() + "/" + fb.size());
        if (fa.size() == 1 && fb.size() == 1) {
            check("id: unchanged when line numbers move",
                    fa.get(0).id().equals(fb.get(0).id()),
                    fa.get(0).id() + " != " + fb.get(0).id());
            check("id: cited line still reflects reality",
                    fb.get(0).evidence().get(0).origin().line() == 4,
                    "line " + fb.get(0).evidence().get(0).origin().line());
        }
    }

    private static void outputIsDeterministicAcrossRuns() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "Z=1\nA=2\nM=3\nB=4\n");
        write(repo, ".env", "");

        List<String> first = ids(new Engine().check(repo).findings());
        List<String> second = ids(new Engine().check(repo).findings());
        check("determinism: identical ordering across runs", first.equals(second),
                first + " vs " + second);
        check("determinism: four findings", first.size() == 4, "got " + first.size());

        List<String> sorted = new ArrayList<>(first);
        sorted.sort(Comparator.naturalOrder());
        check("determinism: findings are sorted by id", first.equals(sorted), first.toString());
    }

    private static void commentsAndBlankLinesAreNotKeys() throws IOException {
        Path repo = repo();
        write(repo, ".env.example", "# NOT_A_KEY=1\n\n  \nREAL=1\nexport EXPORTED=2\n");
        write(repo, ".env", "REAL=1\nEXPORTED=2\n");

        List<Finding> found = new Engine().check(repo).findings();
        check("parsing: comments and blanks ignored, export handled",
                found.isEmpty(), "got " + found.size() + ": " + titles(found));
    }

    // ---- harness ----------------------------------------------------------

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            passed++;
            System.out.println("  ok    " + name);
        } else {
            failures.add(name + "  (" + detail + ")");
            System.out.println("  FAIL  " + name + "  (" + detail + ")");
        }
    }

    private static Path repo() throws IOException {
        Path dir = Files.createTempDirectory("clouddoctor-test-");
        dir.toFile().deleteOnExit();
        return dir;
    }

    private static void write(Path repo, String name, String content) throws IOException {
        Path file = repo.resolve(name);
        Files.writeString(file, content, StandardCharsets.UTF_8);
        file.toFile().deleteOnExit();
    }

    private static List<String> ids(List<Finding> findings) {
        return findings.stream().map(Finding::id).toList();
    }

    private static String titles(List<Finding> findings) {
        return findings.stream().map(Finding::title).toList().toString();
    }

    private EngineTest() {}
}
