# CloudDoctor

CloudDoctor is a small, dependency-free configuration checker for repositories.
It turns configuration artifacts into deterministic facts, evaluates explicit
invariants, and reports every finding with the file and line that proves it.

The current release focuses on one common source of setup failures: a key is
added to an example environment file, but a developer's adjacent `.env` file is
not updated.

## Why CloudDoctor?

Configuration checks are only useful when their silence can be trusted.
CloudDoctor therefore distinguishes a clean analysis from an incomplete one,
avoids guessing when it cannot see enough information, and produces stable
finding identifiers that do not change when unrelated lines move.

- **Evidence-backed findings** cite the relevant files and line numbers.
- **Conservative analysis** stays silent instead of inventing facts.
- **Deterministic output** is stable across runs and platforms.
- **CI-friendly behavior** provides text or JSON output and meaningful exit codes.
- **Local by design** reads configuration files only and makes no network calls.
- **Zero runtime dependencies** uses the Java standard library and no build tool.

## Current rule

### `INV-04` — example environment drift

For each directory containing both an example environment file and a `.env`,
CloudDoctor verifies that every key declared in the example also exists in the
adjacent `.env`.

Recognized example filenames, in precedence order:

1. `.env.example`
2. `.env.sample`
3. `.env.template`
4. `.env.dist`
5. `.env.defaults`

CloudDoctor deliberately reports nothing when `.env` is absent. In a normal
repository that file is often gitignored, so absence means "not visible," not
"incorrect." Files are paired per directory to avoid comparing configuration
belonging to different applications in a monorepo.

## Requirements

- JDK 21 or newer
- PowerShell 7 or newer for the included build script

No Maven, Gradle, or third-party libraries are required.

## Build

From the repository root:

```powershell
pwsh ./build.ps1
```

Compiled classes are written beneath `out/`.

## Run

Check the current directory on Linux or macOS:

```bash
java -cp "out/engine:out/cli" dev.clouddoctor.cli.Cli check .
```

On Windows, use `;` as the classpath separator:

```powershell
java -cp "out\engine;out\cli" dev.clouddoctor.cli.Cli check .
```

Pass another repository path or request machine-readable output:

```bash
java -cp "out/engine:out/cli" dev.clouddoctor.cli.Cli check /path/to/repository
java -cp "out/engine:out/cli" dev.clouddoctor.cli.Cli check . --json
```

### Example finding

Given:

```dotenv
# .env.example
DB_HOST=localhost
STRIPE_KEY=sk_test_123
```

and:

```dotenv
# .env
DB_HOST=localhost
```

CloudDoctor reports that `STRIPE_KEY` is declared in `.env.example` but missing
from `.env`, cites both artifacts, and suggests the direct fix.

## Exit codes

| Code | Meaning |
| ---: | --- |
| `0` | Analysis completed with no findings |
| `1` | At least one `WILL_FAIL` finding |
| `2` | At least one `MAY_FAIL` finding |
| `10` | Analysis did not complete; results may be incomplete |
| `64` | Invalid command-line usage |

This distinction prevents a crashed or incomplete check from looking like a
successful clean result in CI.

## Test

Build first, then run the dependency-free test harness.

Linux or macOS:

```bash
java -cp "out/engine:out/test" dev.clouddoctor.test.EngineTest
```

Windows:

```powershell
java -cp "out\engine;out\test" dev.clouddoctor.test.EngineTest
```

The suite covers positive findings, conservative silence, per-directory
pairing, stable IDs, deterministic ordering, and environment-file parsing.

## Architecture

```text
repository files
      |
      v
artifact readers  --->  fact table  --->  invariants  --->  findings
                                                           | text
                                                           ` JSON
```

| Directory | Purpose |
| --- | --- |
| `engine/` | Artifact discovery, fact model, invariants, and findings |
| `cli/` | Command-line parsing, rendering, and exit-code policy |
| `test/` | Dependency-free engine test harness |
| `probe/` | Research tooling for measuring assumptions against a repository corpus |
| `corpus/` | Input list used by the research probe |

## Scope

CloudDoctor is an early, intentionally narrow implementation. The production
engine currently reads recognized environment files up to three directories
deep and evaluates `INV-04`. The probe contains additional Docker Compose
research code, but those measurements are not yet exposed as production CLI
rules.
