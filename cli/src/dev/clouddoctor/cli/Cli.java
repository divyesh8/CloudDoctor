package dev.clouddoctor.cli;

import dev.clouddoctor.engine.Engine;
import dev.clouddoctor.engine.facts.Urn;
import dev.clouddoctor.engine.finding.Finding;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;

/**
 * {@code clouddoctor check [path] [--json]}
 *
 * <p><b>Exit codes.</b> 10 is the one that matters:
 * <pre>
 *   0   analysis completed, nothing found
 *   1   findings, worst severity WILL_FAIL
 *   2   findings, worst severity MAY_FAIL
 *   10  TOOL ERROR -- analysis did not complete
 *   64  usage error
 * </pre>
 *
 * <p>Most linters conflate "found nothing" with "crashed", so both exit 0 and CI
 * goes green. For a tool whose whole value is trust, that is the worst available
 * failure: silent, and in the direction of false reassurance. Silence here always
 * means "checked and found nothing", never "did not check".
 */
public final class Cli {

    private static final int EXIT_CLEAN = 0;
    private static final int EXIT_WILL_FAIL = 1;
    private static final int EXIT_MAY_FAIL = 2;
    private static final int EXIT_TOOL_ERROR = 10;
    private static final int EXIT_USAGE = 64;

    public static void main(String[] args) {
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        Path target = null;
        boolean json = false;

        for (String arg : args) {
            switch (arg) {
                case "check" -> { }                      // the only verb so far
                case "--json" -> json = true;
                case "-h", "--help" -> {
                    usage(out);
                    return EXIT_CLEAN;
                }
                default -> {
                    if (arg.startsWith("-")) {
                        err.println("unknown option: " + arg);
                        usage(err);
                        return EXIT_USAGE;
                    }
                    if (target != null) {
                        err.println("more than one path given");
                        return EXIT_USAGE;
                    }
                    target = Path.of(arg);
                }
            }
        }
        Path root = (target == null ? Path.of(".") : target).toAbsolutePath().normalize();

        Engine.Result result;
        long startNanos = System.nanoTime();
        try {
            result = new Engine().check(root);
        } catch (Exception e) {
            err.println("clouddoctor: analysis did not complete: " + e.getMessage());
            return EXIT_TOOL_ERROR;
        }
        long millis = (System.nanoTime() - startNanos) / 1_000_000;

        if (json) {
            printJson(out, result);
        } else {
            printText(out, root, result, millis);
        }

        if (!result.diagnostics().isEmpty()) {
            return EXIT_TOOL_ERROR;
        }
        return worstExit(result.findings());
    }

    private static int worstExit(List<Finding> findings) {
        int exit = EXIT_CLEAN;
        for (Finding f : findings) {
            if (f.severity() == Finding.Severity.WILL_FAIL) {
                return EXIT_WILL_FAIL;
            }
            exit = EXIT_MAY_FAIL;
        }
        return exit;
    }

    private static void usage(PrintStream out) {
        out.println("usage: clouddoctor check [path] [--json]");
        out.println();
        out.println("  Verifies configuration across a repository's artifacts and reports");
        out.println("  findings, each citing the lines that prove it. Reads only config");
        out.println("  files, never source. Makes no network calls.");
    }

    private static void printText(PrintStream out, Path root, Engine.Result result, long millis) {
        out.println();
        if (result.findings().isEmpty()) {
            out.println("  no findings   " + root);
        }
        for (Finding f : result.findings()) {
            out.printf("  %s %s   [%s %s]%n",
                    f.severity() == Finding.Severity.WILL_FAIL ? "x" : "!",
                    f.title(), f.rule(), f.id());
            for (Finding.Evidence e : f.evidence()) {
                String where = rel(root, e.origin().file())
                        + (e.origin().line() > 0 ? ":" + e.origin().line() : "");
                out.printf("      %-40s %s%n", where, e.note());
                if (!e.origin().excerpt().isEmpty()) {
                    out.printf("      %-40s %s%n", "", e.origin().excerpt());
                }
            }
            if (f.fix() != null && !f.fix().isBlank()) {
                out.printf("      -> %s%n", f.fix());
            }
            out.println();
        }
        for (String d : result.diagnostics()) {
            out.println("  ! incomplete analysis: " + d);
        }
        out.printf("  %d finding(s), %d fact(s), %dms%n%n",
                result.findings().size(), result.facts().size(), millis);
    }

    private static void printJson(PrintStream out, Engine.Result result) {
        StringBuilder j = new StringBuilder("{\n  \"schemaVersion\": 1,\n  \"findings\": [");
        for (int i = 0; i < result.findings().size(); i++) {
            Finding f = result.findings().get(i);
            j.append(i == 0 ? "\n" : ",\n");
            j.append("    {\"id\": \"").append(f.id())
             .append("\", \"rule\": \"").append(f.rule())
             .append("\", \"severity\": \"").append(f.severity())
             .append("\", \"title\": ").append(quote(f.title()))
             .append(", \"subjects\": [");
            for (int s = 0; s < f.subjects().size(); s++) {
                Urn u = f.subjects().get(s);
                j.append(s == 0 ? "" : ", ").append(quote(u.toString()));
            }
            j.append("], \"evidence\": [");
            for (int e = 0; e < f.evidence().size(); e++) {
                Finding.Evidence ev = f.evidence().get(e);
                j.append(e == 0 ? "" : ", ")
                 .append("{\"file\": ")
                 .append(quote(ev.origin().file().toString().replace('\\', '/')))
                 .append(", \"line\": ").append(ev.origin().line())
                 .append(", \"excerpt\": ").append(quote(ev.origin().excerpt()))
                 .append(", \"note\": ").append(quote(ev.note())).append('}');
            }
            j.append("], \"fix\": ").append(quote(f.fix())).append('}');
        }
        j.append(result.findings().isEmpty() ? "" : "\n  ").append("],\n  \"diagnostics\": [");
        for (int i = 0; i < result.diagnostics().size(); i++) {
            j.append(i == 0 ? "" : ", ").append(quote(result.diagnostics().get(i)));
        }
        j.append("]\n}");
        out.println(j);
    }

    private static String quote(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder b = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        return b.append('"').toString();
    }

    private static String rel(Path root, Path file) {
        try {
            return root.relativize(file).toString().replace('\\', '/');
        } catch (IllegalArgumentException e) {
            return file.toString().replace('\\', '/');
        }
    }

    private Cli() {}
}
