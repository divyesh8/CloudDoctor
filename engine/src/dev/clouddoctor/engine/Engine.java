package dev.clouddoctor.engine;

import dev.clouddoctor.engine.artifact.DotEnvFile;
import dev.clouddoctor.engine.facts.FactTable;
import dev.clouddoctor.engine.finding.Finding;
import dev.clouddoctor.engine.invariant.Inv04EnvExampleDrift;
import dev.clouddoctor.engine.invariant.Invariant;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads a repository, builds facts, runs invariants.
 *
 * <p>Pure with respect to its inputs: the same tree always yields the same
 * findings in the same order, on any machine. Discovery is sorted, invariants run
 * in declaration order, and findings are sorted before returning -- filesystem
 * walk order is not stable across platforms and must never reach the output.
 *
 * <p>No Spring, no dependency injection, no I/O beyond reading the files it is
 * pointed at. That is what lets the CLI start in tens of milliseconds and lets
 * tests call it directly.
 */
public final class Engine {

    /** Exact filenames we read. Not a glob: {@code .env.local} is not an example file. */
    private static final List<String> ENV_FILE_NAMES = List.of(
            ".env",
            ".env.example",
            ".env.sample",
            ".env.template",
            ".env.dist",
            ".env.defaults");

    private static final Set<String> SKIP_DIRS = Set.of(
            ".git", "node_modules", "vendor", "target", "build", "dist", ".gradle", ".idea");

    private static final int MAX_DEPTH = 3;

    private final List<Invariant> invariants;

    public Engine() {
        this(List.of(new Inv04EnvExampleDrift()));
    }

    public Engine(List<Invariant> invariants) {
        this.invariants = List.copyOf(invariants);
    }

    /**
     * @param findings    sorted, deterministic, possibly empty
     * @param diagnostics things that stopped us reading something. Non-empty means
     *                    the finding set may be incomplete, which the caller must
     *                    surface -- silence has to mean "checked and found nothing",
     *                    never "did not check"
     * @param facts       the working set the invariants saw
     */
    public record Result(List<Finding> findings, List<String> diagnostics, FactTable facts) {}

    public Result check(Path repoRoot) throws IOException {
        FactTable facts = new FactTable();
        List<String> diagnostics = new ArrayList<>();

        if (!Files.isDirectory(repoRoot)) {
            throw new IOException("not a directory: " + repoRoot);
        }

        for (Path file : discoverEnvFiles(repoRoot, diagnostics)) {
            try {
                facts.addAll(DotEnvFile.read(repoRoot, file).facts());
            } catch (IOException e) {
                diagnostics.add("could not read " + rel(repoRoot, file) + ": " + e.getMessage());
            }
        }

        List<Finding> found = new ArrayList<>();
        for (Invariant invariant : invariants) {
            found.addAll(invariant.check(facts));
        }
        found.sort(Comparator.comparing(Finding::rule).thenComparing(Finding::id));

        return new Result(List.copyOf(found), List.copyOf(diagnostics), facts);
    }

    /** Sorted so output does not depend on filesystem walk order. */
    private static List<Path> discoverEnvFiles(Path root, List<String> diagnostics) {
        try (Stream<Path> walk = Files.walk(root, MAX_DEPTH)) {
            return walk.filter(p -> !isUnderSkippedDir(root, p))
                    .filter(Files::isRegularFile)
                    .filter(p -> ENV_FILE_NAMES.contains(p.getFileName().toString()))
                    .sorted()
                    .toList();
        } catch (IOException | UncheckedIOException e) {
            diagnostics.add("could not walk " + root + ": " + e.getMessage());
            return List.of();
        }
    }

    private static boolean isUnderSkippedDir(Path root, Path candidate) {
        Path relative = root.relativize(candidate);
        for (Path segment : relative) {
            if (SKIP_DIRS.contains(segment.toString())) {
                return true;
            }
        }
        return false;
    }

    private static String rel(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return file.toString();
        }
    }
}
