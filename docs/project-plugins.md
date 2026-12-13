# Project plugins

Status: **contract draft** (issue `gpu-dev-accelerator-ultimate-44x.1`). No loader code is written until
this document is reviewed.

## What a project plugin is

A plugin is a **directory on disk** that teaches `gpu-dev` about one project: how to build it, which
binaries to inspect, which kernels belong to which source, how to read its logs, which profiler and
debug presets make sense.

A plugin is **not** an IntelliJ plugin:

- it is not installed through Plugin Manager and never appears in the IDE plugin list;
- it is not application-wide: it is attached to a single project and inert everywhere else;
- it does not require an IDE restart to load, reload or remove;
- it is never downloaded: the only accepted source is an absolute local path;
- it ships nothing in the `gpu-dev` zip except a skeleton template.

The name is the project owner's word for it. In code the package is `com.gpudev.projectplugin` to keep
it visibly separate from platform plugins.

## Repository split

| Artifact | Lives in | Committed |
| --- | --- | --- |
| Loader, validator, manifest model, status UI | `gpu-dev` | yes |
| Skeleton template | `gpu-dev` (`src/main/resources/project-plugin-template/`) | yes |
| Documentation (this file) | `gpu-dev` | yes |
| A real project plugin (for example `dissagr`) | its own directory and repository, outside `gpu-dev` | **no** |
| Pointer to the plugin directory | IDE setting; optionally a git-ignored file inside the project | **no** |

A project-specific plugin inside the general plugin would confuse users and would leak one project's
assumptions into everyone's install. The template is the only thing that ships.

## Plugin directory layout

```
<plugin>/
  plugin.json          # manifest, required
  data/*.json          # capability payloads, optional
  scripts/*            # declared commands, optional; any language
  README.md            # optional
```

Only `plugin.json` is required. Everything else is referenced from the manifest by a **relative path
inside the plugin directory**; absolute paths, `..` escapes and symlinks that leave the directory are
rejected.

## Manifest v1

```json
{
  "id": "dissagr",
  "name": "Disaggregated LLM engine",
  "apiVersion": 1,
  "requiresGpuDev": ">=2026.10",
  "provides": ["kernels", "presets", "transport"],
  "commands": {
    "plan-dump": {
      "argv": ["./build/bin/engine-decode", "--dump-plan", "{out}"],
      "workdir": ".",
      "timeoutMs": 120000,
      "outputs": ["plan.json"]
    }
  },
  "kernels": "data/kernels.json",
  "presets": "data/presets.json",
  "transport": "data/transport.json"
}
```

| Field | Required | Rule |
| --- | --- | --- |
| `id` | yes | `[a-z0-9][a-z0-9-]{1,31}`; unique per project |
| `name` | yes | 1–80 characters, shown in the status panel |
| `apiVersion` | yes | must equal the loader's supported version (currently `1`) |
| `requiresGpuDev` | no | semver range; a mismatch is a refusal, not a warning |
| `provides` | yes | non-empty list of capability names from the table below |
| `commands` | no | declared commands, see below |
| `<capability>` | per `provides` | relative path to the capability payload |

Rules:

- **Unknown top-level keys are errors**, not ignored. A typo must not silently disable a capability.
- Every name in `provides` must have a matching payload key, and vice versa.
- The manifest is UTF-8 JSON; comments are not allowed. Gson is the parser (already on the classpath
  in the platform), so the accepted syntax is standard JSON.

## Capabilities v1

| Capability | Payload | What the host does with it |
| --- | --- | --- |
| `kernels` | `kernels.json` | kernel-name → source mapping, source globs, artifact hints; feeds the project index |
| `presets` | `presets.json` | run, profiler (ncu set / nsys domains) and debug presets offered in the UI |
| `transport` | `transport.json` | log line patterns, host roles and budget fields for the transport view |
| `commands` | manifest `commands` | declared processes with JSON output; the only way a plugin runs code |

### `kernels.json`

```json
{
  "sources": ["kernels/**/*.cu", "kernels/**/*.cuh"],
  "artifacts": ["build-*/bin/engine-decode", "build-*/bin/engine-prefill"],
  "patterns": [
    { "regex": "gemm_f16_tiled_kernel|q4k_|q5k_", "source": "kernels/common" },
    { "regex": "attention.*sm(70|86|120)", "source": "kernels" }
  ]
}
```

- `sources`/`artifacts` are globs relative to the project root; `*` never crosses `/`, `**` does.
- `patterns` are matched against the **demangled** kernel name, first match wins, order is significant.
- A pattern that matches nothing is a validation warning, not an error: kernels appear and disappear
  between builds.

### `presets.json`

```json
{
  "runs": [
    { "id": "decode-once", "program": "build-test/bin/engine-decode",
      "args": ["--port", "9012", "--spec", "--once", "--max-tokens", "6"] }
  ],
  "profilers": [
    { "id": "ncu-decode", "tool": "ncu", "target": "decode-once", "ncuSet": "detailed" },
    { "id": "nsys-prefill", "tool": "nsys", "target": "decode-once", "nsysTrace": "cuda,osrt" }
  ]
}
```

- Presets never bypass the existing dialogs: they prefill them, and the user still presses OK.
- Relative programs resolve from the project root; a missing artifact is reported before running.

### `transport.json`

```json
{
  "roles": [
    { "id": "prefill", "host": "192.168.2.109", "profile": "plugin-ssh" },
    { "id": "decode", "host": "192.168.10.2", "profile": "plugin-ssh" }
  ],
  "budget": {
    "admitted": "announce: request=(?<request>\\d+).*kv=(?<kv>\\d+)B",
    "credits": "credit: granted (?<credits>\\d+) initial KV chunk credit",
    "imported": "decode: imported KV for (?<tokens>\\d+) prompt token",
    "retransmit": "retransmit: request=(?<request>\\d+) chunk=(?<chunk>\\d+)/(?<total>\\d+)"
  },
  "dataPathCidr": "192.168.10.0/24",
  "managementCidr": "192.168.9.0/24"
}
```

- Patterns are applied to the project's existing log output; a line that does not match is ignored.
- `dataPathCidr`/`managementCidr` implement one rule: a rate measured over the management subnet is
  never presented as a transport result.
- No log format is invented here. If a field is missing from the logs, the view says so instead of
  guessing.

### `commands`

- `argv` is executed without a shell; placeholders are `{out}`, `{project}`, `{plugin}`, `{temp}`.
- `timeoutMs` is mandatory and bounded (1 s … 30 min).
- The process must write one JSON document to stdout; anything else is an error that shows the
  command, the exit code and the stderr tail.
- Commands run locally or through the existing SSH backend; the same argv is used on both sides.

## Lifecycle

1. **Discover** — the project has at most one plugin path (IDE setting, or a git-ignored pointer file).
   A directory without `plugin.json` is not a plugin and is reported as such.
2. **Validate** — the manifest is parsed and every capability payload is checked before anything is
   exposed. A plugin that fails validation is disabled with the first error and its path.
3. **Load** — on project open; capabilities are registered with their provenance.
4. **Reload** — when the directory changes (`plugin.json`, payloads or scripts); no IDE restart.
5. **Unload** — on project close or when the path is cleared.

Two plugin paths for one project is a configuration error, not a merge: the loader refuses both and
says which two.

## Precedence and provenance

Every value that can come from several layers (toolchain path, build command, profiler preset, kernel
mapping) resolves as:

```
explicit user setting  >  plugin  >  autodetection
```

The UI must show the winning layer for each value. A value from a plugin is never silently presented as
a user setting, and a user setting is never overridden by a plugin.

## Isolation and failure model

- Nothing runs on the EDT; loading, validation and command execution are background tasks.
- A plugin failure disables that plugin only, with a message naming the plugin id and the failing file.
  It never becomes an IDE error dialog with a stack trace.
- Scripts are processes: timeouts, no shared memory, no IDE classes on their classpath.
- Plugin code never receives IDE services, `Project`, `VirtualFile` or any `com.intellij.*` type.
- The loader never writes into the project repository. Index caches live in the IDE system directory.
- No network access: the loader does not download, resolve or update anything.

## Validation rules

The validator is the contract's executable form and runs in CI against the template.

1. `plugin.json` parses as JSON and contains only known keys.
2. `id` matches its pattern; `apiVersion` equals the supported version.
3. Each `provides` entry has a payload; each payload key is listed in `provides`.
4. Every referenced path exists, is relative, stays inside the plugin directory, and is not a symlink
   escaping it.
5. `commands`: mandatory timeout within bounds, placeholders are from the allowed set, `argv` is
   non-empty and has no shell metacharacter tricks (it is never passed to a shell).
6. Capability payloads parse against their schema; regexes compile; globs are well-formed.
7. `kernels.artifacts` that match nothing are warnings; `sources`/`artifacts` outside the project root
   are errors.

A deliberately broken manifest must produce an error naming the exact field. That case is part of the
template's own test suite, so the documentation cannot rot.

## Tier 3: in-IDE plugin code

Out of scope for v1. Decided separately in `44x.5`. Default position: project knowledge that needs
behaviour is a `commands` entry (process boundary), and a project that needs a new **view** gets it as
a built-in view in `gpu-dev` driven by data, not as code loaded from a repository. If tier 3 ever
returns, it is the vendor companion plugin (`depends optional="true"`), not a per-project artifact.

## What ships in the `gpu-dev` zip

- This document is not packaged.
- `src/main/resources/project-plugin-template/` is packaged: manifest skeleton, one data example, one
  stdlib-only script, a README, and a git-ignored pointer example.
- Nothing project-specific, ever.

## Decisions and conventions (v1)

Rulings adopted while the parser, validator and loader were written. Each one is either enforced by
code or pinned by a test.

1. **Grammar ownership.** `ManifestParser` is the authority for the manifest grammar: it rejects a
   malformed `id`, an `apiVersion` other than `1`, duplicate or unknown capabilities, a timeout
   outside 1 s … 30 min, an absolute `workdir`, and unknown or mistyped command keys.
   `PluginValidator` re-checks the loaded manifest defensively and adds the checks that need a
   filesystem or a payload schema: referenced paths, workdir containment, placeholders and every
   `data/*.json` payload.

2. **`commands` is implicit.** The presence of the `commands` object declares the capability; it is
   not required in `provides`. `provides` covers payload capabilities only (`kernels`, `presets`,
   `transport`), and each listed capability must have its payload key, and vice versa. A redundant
   `commands` entry in `provides` is tolerated while the `commands` object exists; the parser reports
   it only when that object is missing.

3. **Issue paths.** Every `ValidationIssue.path` points at the offending field: `plugin.json` for a
   document-level problem, `plugin.json:<field>` for a top-level field, `commands:<name>` for a
   command (the field is named in the message, not the path), and one of `<payload>`,
   `<payload>:<field>`, `<payload>:<field>[<i>]` or `<payload>:patterns[<i>].<field>` for a payload,
   where `<payload>` is the path as written in the manifest (`data/<file>.json` in the template) and
   the index is 0-based.

4. **`PluginDirectory`.** `resolve(".")` resolves to the plugin root. Blank, absolute, `..`-escaping
   and symlink-escaping input return `null`, and so does a path that does not exist; `readText`
   returns `null` on any resolution, decoding or I/O problem, so a caller reports an issue instead of
   catching an exception.

5. **Placeholders.** `{out}`, `{project}`, `{plugin}` and `{temp}` are the only names that can be
   substituted. `placeholders()` reports every `{name}` it sees, unknown ones included, so the
   validator can reject a typo; `render()` replaces allowed names only and leaves an unknown or
   unresolved token verbatim, so a missing value stays visible in the argv instead of becoming an
   empty argument. `{{` and `}}` are literal text and are not reported as placeholders.

6. **Workdir message.** The canonical wording is "workdir must be a relative path inside the plugin
   directory". The validator emits exactly that; the parser still emits the shorter "workdir must be
   relative" at `commands:<name>`, the one message where the two have not converged.

7. **Tests are the contract.** `ShippedTemplateValidationTest` validates the packaged template and
   requires zero errors, so the documented example cannot drift from the validator.
   `ManifestStrictnessTest` and `PluginValidatorTest` pin the exact path of a rejection (for example
   `plugin.json:id`, `commands:dump`, `data/kernels.json:patterns[0].source`), so a deliberately
   broken manifest must fail at a named field, not merely fail.

## Anti-goals

- No marketplace or registry of project plugins; no download, no update channel.
- No plugin-defined UI: a plugin may name a built-in view and supply its data, not draw its own.
- No second build system: commands are commands.
- No hidden execution: every declared command is shown before its first run and re-confirmed when the
  command list changes.
- No per-project IDE plugin, no restart-on-load, no configuration written into the project repo.

## Implementation layout in `gpu-dev`

New top-level package, deliberately away from packages that other work is touching:

```
com.gpudev.projectplugin/
  manifest/   PluginManifest, Capabilities, ManifestParser, PluginId
  model/      PluginSource, PluginStatus, ResolvedValue, Provenance
  validate/   PluginValidator, ValidationIssue, Severity
  load/       PluginDirectory (paths, containment), PluginRegistry (per project), CommandRunner
```

Rules for the implementation:

- `projectplugin` must not import `com.gpudev.toolchain.*`, `com.gpudev.hostkit.*` or
  `com.gpudev.profiler.*`. Process execution arrives through the `CommandRunner` interface, and the
  single adapter that binds it to the existing run/SSH machinery is written last.
- No new third-party dependency: JSON via Gson (already used), everything else from the JDK.
- No `plugin.xml` registration until the model, parser and validator are green in unit tests; the
  registration step is separate so it cannot collide with unrelated IDE work.
- `@State` storage for the plugin path is a new service in this package, not a field added to
  `GpuDevSettings`, so no settings migration is involved.

The transport view is not part of this package: it lives in `com.gpudev.transport` and consumes the
`transport-report` JSON, so it never depends on the project plugin's internals.
