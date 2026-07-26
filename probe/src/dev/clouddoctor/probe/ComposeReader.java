package dev.clouddoctor.probe;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A deliberately narrow Docker Compose reader.
 *
 * <p>This is <b>not</b> a YAML parser. It extracts exactly three things per
 * service -- {@code environment}, {@code env_file}, {@code ports} -- using an
 * indentation-aware line scan, and <b>refuses the whole file</b> when it meets
 * a YAML feature it cannot faithfully model (merge keys, anchors, aliases,
 * tab indentation).
 *
 * <p>Refusing loudly is the point. A reader that silently mis-parses an anchor
 * would feed wrong facts to invariants, and a wrong fact is worse than no fact.
 * Files marked {@code unsupported} are excluded from the measurement and
 * counted separately, so the denominator stays honest.
 */
public final class ComposeReader {

    /** {@code rawValue == null} means "pass through from the host shell". */
    public record EnvDecl(String key, String rawValue, int line) {}

    public record Service(String name,
                          int line,
                          List<EnvDecl> environment,
                          List<String> envFiles,
                          List<String> ports) {}

    public record Compose(Path file,
                          List<Service> services,
                          boolean unsupported,
                          String unsupportedReason) {}

    private enum Mode { NONE, ENVIRONMENT, ENV_FILE, PORTS }

    public static Compose read(Path file) throws IOException {
        String[] lines = new String(Files.readAllBytes(file), StandardCharsets.UTF_8)
                .split("\r\n|\r|\n", -1);

        String refusal = scanForUnsupported(lines);
        if (refusal != null) {
            return new Compose(file, List.of(), true, refusal);
        }

        List<Service> services = new ArrayList<>();
        boolean inServices = false;
        int serviceIndent = -1;
        int keyIndent = -1;
        Mode mode = Mode.NONE;

        String name = null;
        int nameLine = -1;
        List<EnvDecl> env = new ArrayList<>();
        List<String> envFiles = new ArrayList<>();
        List<String> ports = new ArrayList<>();

        for (int i = 0; i < lines.length; i++) {
            String rawLine = stripComment(lines[i]);
            if (rawLine.isBlank()) {
                continue;
            }
            int indent = indentOf(rawLine);
            String body = rawLine.strip();

            if (!inServices) {
                if (indent == 0 && body.startsWith("services:")) {
                    inServices = true;
                }
                continue;
            }

            // Leaving the services block: any content back at column 0.
            if (indent == 0) {
                break;
            }

            if (serviceIndent < 0) {
                serviceIndent = indent;
            }

            // A new service name.
            if (indent == serviceIndent && body.endsWith(":") && !body.startsWith("- ")) {
                if (name != null) {
                    services.add(new Service(name, nameLine,
                            List.copyOf(env), List.copyOf(envFiles), List.copyOf(ports)));
                }
                name = body.substring(0, body.length() - 1).strip();
                nameLine = i + 1;
                env = new ArrayList<>();
                envFiles = new ArrayList<>();
                ports = new ArrayList<>();
                mode = Mode.NONE;
                keyIndent = -1;
                continue;
            }

            if (name == null) {
                continue;
            }

            // A key directly under the service: environment / env_file / ports.
            if (keyIndent < 0 || indent <= keyIndent) {
                Mode next = keyFor(body);
                if (next != Mode.NONE) {
                    mode = next;
                    keyIndent = indent;
                    String inline = afterColon(body);
                    if (!inline.isEmpty()) {
                        consumeInline(mode, inline, i + 1, env, envFiles, ports);
                        mode = Mode.NONE;      // inline form is self-contained
                    }
                    continue;
                }
                mode = Mode.NONE;
                continue;
            }

            if (mode == Mode.NONE) {
                continue;
            }

            consumeChild(mode, body, i + 1, env, envFiles, ports);
        }

        if (name != null) {
            services.add(new Service(name, nameLine,
                    List.copyOf(env), List.copyOf(envFiles), List.copyOf(ports)));
        }
        return new Compose(file, List.copyOf(services), false, "");
    }

    // ---- helpers ----------------------------------------------------------

    private static String scanForUnsupported(String[] lines) {
        for (String line : lines) {
            if (!line.isBlank() && line.charAt(0) == '\t') {
                return "tab indentation";
            }
            String s = stripComment(line);
            if (s.contains("<<:")) {
                return "YAML merge key (<<:)";
            }
            String t = s.strip();
            if (t.startsWith("- &") || t.contains(": &") || t.endsWith(" &")) {
                return "YAML anchor (&)";
            }
            if (t.startsWith("- *") || t.contains(": *")) {
                return "YAML alias (*)";
            }
        }
        return null;
    }

    private static Mode keyFor(String body) {
        if (body.startsWith("environment:")) {
            return Mode.ENVIRONMENT;
        }
        if (body.startsWith("env_file:")) {
            return Mode.ENV_FILE;
        }
        if (body.startsWith("ports:")) {
            return Mode.PORTS;
        }
        return Mode.NONE;
    }

    private static String afterColon(String body) {
        int c = body.indexOf(':');
        return c < 0 ? "" : body.substring(c + 1).strip();
    }

    /** Handles {@code env_file: .env} and {@code ports: [a, b]} style inline values. */
    private static void consumeInline(Mode mode, String inline, int line,
                                      List<EnvDecl> env, List<String> envFiles,
                                      List<String> ports) {
        List<String> items = new ArrayList<>();
        if (inline.startsWith("[") && inline.endsWith("]")) {
            for (String part : inline.substring(1, inline.length() - 1).split(",")) {
                String p = unquote(part.strip());
                if (!p.isEmpty()) {
                    items.add(p);
                }
            }
        } else {
            items.add(unquote(inline));
        }
        for (String item : items) {
            switch (mode) {
                case ENV_FILE -> envFiles.add(item);
                case PORTS -> ports.add(item);
                case ENVIRONMENT -> {
                    int eq = item.indexOf('=');
                    if (eq > 0) {
                        env.add(new EnvDecl(item.substring(0, eq), item.substring(eq + 1), line));
                    }
                }
                default -> { }
            }
        }
    }

    private static void consumeChild(Mode mode, String body, int line,
                                     List<EnvDecl> env, List<String> envFiles,
                                     List<String> ports) {
        boolean listItem = body.startsWith("- ") || body.equals("-");
        String item = listItem ? body.substring(1).strip() : body;

        switch (mode) {
            case ENVIRONMENT -> {
                if (listItem) {
                    String v = unquote(item);
                    int eq = v.indexOf('=');
                    if (eq > 0) {
                        env.add(new EnvDecl(v.substring(0, eq).strip(), v.substring(eq + 1), line));
                    } else if (!v.isEmpty()) {
                        env.add(new EnvDecl(v.strip(), null, line));   // pass-through
                    }
                } else {
                    int c = item.indexOf(':');
                    if (c > 0) {
                        String k = item.substring(0, c).strip();
                        String v = item.substring(c + 1).strip();
                        env.add(new EnvDecl(k, v.isEmpty() ? null : unquote(v), line));
                    }
                }
            }
            case ENV_FILE -> {
                if (item.startsWith("path:")) {
                    envFiles.add(unquote(item.substring("path:".length()).strip()));
                } else if (listItem && !item.isEmpty() && !item.contains(":")) {
                    envFiles.add(unquote(item));
                }
            }
            case PORTS -> {
                if (listItem && !item.isEmpty()) {
                    ports.add(unquote(item));
                } else if (item.startsWith("published:") || item.startsWith("target:")) {
                    ports.add(unquote(item));
                }
            }
            default -> { }
        }
    }

    /** Removes a trailing {@code #} comment, respecting quotes. */
    static String stripComment(String line) {
        boolean inSingle = false;
        boolean inDouble = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'' && !inDouble) {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle) {
                inDouble = !inDouble;
            } else if (c == '#' && !inSingle && !inDouble
                    && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }

    private static String unquote(String v) {
        if (v.length() >= 2) {
            char a = v.charAt(0);
            char b = v.charAt(v.length() - 1);
            if (a == b && (a == '"' || a == '\'')) {
                return v.substring(1, v.length() - 1);
            }
        }
        return v;
    }

    private ComposeReader() {}
}
