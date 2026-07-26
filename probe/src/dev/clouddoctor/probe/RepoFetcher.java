package dev.clouddoctor.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Fetches the candidate corpus.
 *
 * <p><b>Treeless sparse clones.</b> {@code --filter=blob:none} keeps every commit
 * and tree but no file contents, then sparse-checkout materialises only the
 * handful of config paths we care about. That gives us both things the probes
 * need at a few MB per repo instead of a few hundred:
 * <ul>
 *   <li>A2 needs the <em>contents</em> of compose/env/Dockerfile files.</li>
 *   <li>A1 needs the full <em>commit history</em> of those paths, so
 *       {@code --depth 1} is not an option.</li>
 * </ul>
 *
 * <p>The cache lives outside the repository ({@code C:\clouddoctor-cache}) so
 * OneDrive never tries to sync it, and is never committed.
 */
public final class RepoFetcher {

    /**
     * Cache root. %LOCALAPPDATA% is the Windows convention for a tool cache: always
     * writable by the current user, and never synced by OneDrive. The drive root is
     * not an option -- its default ACL lets a standard user create directories but
     * not files, so writing the manifest there would fail.
     */
    public static final Path CACHE = resolveCache();

    private static Path resolveCache() {
        String local = System.getenv("LOCALAPPDATA");
        if (local != null && !local.isBlank()) {
            return Path.of(local, "clouddoctor", "cache");
        }
        String home = System.getProperty("user.home", ".");
        return Path.of(home, ".cache", "clouddoctor");
    }

    private static final int PARALLEL = 6;
    private static final long CLONE_TIMEOUT_SEC = 240;
    private static final long GIT_TIMEOUT_SEC = 120;

    /** gitignore-style, unanchored so they match compose files at any depth. */
    private static final List<String> SPARSE_PATTERNS = List.of(
            "docker-compose*.yml",
            "docker-compose*.yaml",
            "compose*.yml",
            "compose*.yaml",
            ".env*",
            "Dockerfile*",
            ".gitignore");

    public enum Status { FETCHED, CACHED, NO_COMPOSE, CLONE_FAILED, TIMEOUT }

    public record Result(String slug, Status status, Path dir, String detail) {}

    public static void main(String[] args) throws Exception {
        Path list = Path.of(args.length > 0 ? args[0] : "corpus/repos.txt");
        List<Result> results = fetchAll(list);

        var counts = new java.util.EnumMap<Status, Integer>(Status.class);
        for (Result r : results) {
            counts.merge(r.status(), 1, Integer::sum);
        }
        System.out.println();
        System.out.println("=== fetch summary ===");
        for (var e : counts.entrySet()) {
            System.out.printf("  %-14s %d%n", e.getKey(), e.getValue());
        }
        System.out.println("  cache: " + CACHE);
    }

    public static List<String> readSlugs(Path listFile) throws IOException {
        List<String> slugs = new ArrayList<>();
        for (String line : new String(Files.readAllBytes(listFile), StandardCharsets.UTF_8)
                .split("\r\n|\r|\n", -1)) {
            String s = line.strip();
            if (s.isEmpty() || s.charAt(0) == '#') {
                continue;
            }
            slugs.add(s);
        }
        return slugs;
    }

    public static List<Result> fetchAll(Path listFile) throws Exception {
        Files.createDirectories(CACHE);
        List<String> slugs = readSlugs(listFile);
        System.out.printf("fetching %d candidate repos into %s (parallel=%d)%n",
                slugs.size(), CACHE, PARALLEL);

        List<Result> out = Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        try {
            for (String slug : slugs) {
                pool.submit(() -> {
                    Result r = fetchOne(slug);
                    out.add(r);
                    System.out.printf("  %-12s %s%s%n", r.status(), r.slug(),
                            r.detail().isEmpty() ? "" : "  (" + r.detail() + ")");
                });
            }
        } finally {
            pool.shutdown();
            pool.awaitTermination(60, TimeUnit.MINUTES);
        }
        writeManifest(out);
        return out;
    }

    static Path dirFor(String slug) {
        return CACHE.resolve(slug.replace('/', '_'));
    }

    private static Result fetchOne(String slug) {
        Path dir = dirFor(slug);
        try {
            boolean alreadyCloned = Files.isDirectory(dir.resolve(".git"));
            if (!alreadyCloned) {
                deleteQuietly(dir);   // clear any half-finished attempt
                Exec clone = run(CACHE, CLONE_TIMEOUT_SEC,
                        "git", "clone", "--filter=blob:none", "--no-checkout", "--quiet",
                        "https://github.com/" + slug + ".git", dir.toString());
                if (clone.timedOut()) {
                    return new Result(slug, Status.TIMEOUT, dir, "clone timeout");
                }
                if (clone.exit() != 0) {
                    return new Result(slug, Status.CLONE_FAILED, dir, firstLine(clone.err()));
                }
                List<String> sparse = new ArrayList<>(
                        List.of("git", "-C", dir.toString(), "sparse-checkout", "set", "--no-cone"));
                sparse.addAll(SPARSE_PATTERNS);
                Exec sp = run(CACHE, GIT_TIMEOUT_SEC, sparse.toArray(new String[0]));
                if (sp.exit() != 0) {
                    return new Result(slug, Status.CLONE_FAILED, dir,
                            "sparse-checkout: " + firstLine(sp.err()));
                }
                Exec co = run(CACHE, GIT_TIMEOUT_SEC,
                        "git", "-C", dir.toString(), "checkout", "--quiet");
                if (co.timedOut()) {
                    return new Result(slug, Status.TIMEOUT, dir, "checkout timeout");
                }
                if (co.exit() != 0) {
                    return new Result(slug, Status.CLONE_FAILED, dir,
                            "checkout: " + firstLine(co.err()));
                }
            }
            if (findComposeFiles(dir).isEmpty()) {
                return new Result(slug, Status.NO_COMPOSE, dir, "");
            }
            return new Result(slug, alreadyCloned ? Status.CACHED : Status.FETCHED, dir, "");
        } catch (Exception e) {
            return new Result(slug, Status.CLONE_FAILED, dir,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** Compose files in the checked-out tree, sorted for deterministic ordering. */
    public static List<Path> findComposeFiles(Path repoDir) throws IOException {
        if (!Files.isDirectory(repoDir)) {
            return List.of();
        }
        try (var walk = Files.walk(repoDir, 4)) {
            return walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String n = p.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                        return (n.startsWith("docker-compose") || n.startsWith("compose"))
                                && (n.endsWith(".yml") || n.endsWith(".yaml"));
                    })
                    .filter(p -> !p.toString().contains(java.io.File.separator + ".git"
                            + java.io.File.separator))
                    .sorted()
                    .toList();
        }
    }

    public static String headSha(Path repoDir) {
        try {
            Exec e = run(CACHE, 30, "git", "-C", repoDir.toString(), "rev-parse", "HEAD");
            return e.exit() == 0 ? e.out().strip() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static void writeManifest(List<Result> results) throws IOException {
        List<Result> sorted = new ArrayList<>(results);
        sorted.sort(java.util.Comparator.comparing(Result::slug));
        StringBuilder sb = new StringBuilder("# slug\tstatus\theadSha\tdetail\n");
        for (Result r : sorted) {
            sb.append(r.slug()).append('\t').append(r.status()).append('\t')
              .append(r.status() == Status.CLONE_FAILED ? "" : headSha(r.dir())).append('\t')
              .append(r.detail().replace('\t', ' ')).append('\n');
        }
        Files.writeString(CACHE.resolve("manifest.tsv"), sb.toString(), StandardCharsets.UTF_8);
    }

    // ---- process plumbing -------------------------------------------------

    record Exec(int exit, String out, String err, boolean timedOut) {}

    static Exec run(Path cwd, long timeoutSec, String... cmd)
            throws IOException, InterruptedException {
        Process p = new ProcessBuilder(cmd)
                .directory(cwd.toFile())
                .redirectErrorStream(false)
                .start();
        // Drain both pipes concurrently; a full stderr buffer deadlocks the child.
        var outBuf = new StringBuilder();
        var errBuf = new StringBuilder();
        Thread to = drain(p.getInputStream(), outBuf);
        Thread te = drain(p.getErrorStream(), errBuf);
        boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
            p.waitFor(10, TimeUnit.SECONDS);
        }
        to.join(5_000);
        te.join(5_000);
        String out;
        String err;
        synchronized (outBuf) {
            out = outBuf.toString();
        }
        synchronized (errBuf) {
            err = errBuf.toString();
        }
        return new Exec(done ? p.exitValue() : -1, out, err, !done);
    }

    private static Thread drain(java.io.InputStream in, StringBuilder sink) {
        Thread t = new Thread(() -> {
            try (var r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    synchronized (sink) {
                        sink.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {
                // process died; nothing useful to do
            }
        });
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String firstLine(String s) {
        String t = s.strip();
        int nl = t.indexOf('\n');
        return nl < 0 ? t : t.substring(0, nl);
    }

    private static void deleteQuietly(Path dir) {
        if (!Files.exists(dir)) {
            return;
        }
        try (var walk = Files.walk(dir)) {
            walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort
                }
            });
        } catch (IOException ignored) {
            // best effort
        }
    }

    private RepoFetcher() {}
}
