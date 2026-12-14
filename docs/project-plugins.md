# Project plugins

Status: **implemented** (issue `gpu-dev-accelerator-ultimate-44x.1`). The manifest model, validator,
loader, settings service, validator CLI, command runners, shipped template and KV Transport view are
in `gpu-dev`.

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
| Loader, validator, manifest model, settings, CLI, command runners, transport UI | `gpu-dev` | yes |
| Skeleton template | `gpu-dev` (`src/main/resources/project-plugin-template/`) | yes |
| Documentation (this file and the quickstart) | `gpu-dev` (`docs/`) | yes |
| A real project plugin (for example `dissagr`) | its own directory and repository, outside `gpu-dev` | **no** |
| Pointer to the plugin directory | Project-scoped IDE setting (`ProjectPluginSettings`, edited from the KV Transport tab) | **no** |

Pointer-file discovery is not implemented: the loader reads only the project-scoped plugin directory
setting written by **Attach plugin…**. The template's `pointer.example` is a leftover template file
and is not scanned by the loader.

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
| `name` | yes | 1–80 characters, shown in the status line |
| `apiVersion` | yes | must equal the loader's supported version (currently `1`) |
| `requiresGpuDev` | no | compatibility string (for example a semver range); parsed and stored, not yet enforced at load time |
| `provides` | yes | list of payload capability names (`kernels`, `presets`, `transport`); may be empty only when `commands` is declared |
| `commands` | no | declared commands, see below; the `commands` capability is implicit and must not appear in `provides` |
| `<capability>` | per `provides` | relative path to the capability payload |

Rules:

- **Unknown top-level manifest keys are errors**, not ignored. A typo must not silently disable a
  capability.
- **Unknown top-level payload keys are warnings**, not errors: the plugin still loads, but the
  warning is shown in the status/report so typos can be fixed. Nested unknown keys are not reported
  by the validator.
- Every name in `provides` must have a matching payload key, and vice versa.
- `commands` is implicit: the presence of the `commands` object declares it. A command-only plugin
  may declare `"provides": []`.
- The manifest is UTF-8 JSON; comments are not allowed. Gson is the parser (already on the classpath
  in the platform), so the accepted syntax is standard JSON.

## Capabilities v1

| Capability | Payload | What the host does with it |
| --- | --- | --- |
| `kernels` | `kernels.json` | kernel-name → source mapping, source globs, artifact hints; parsed by `KernelCatalog` for kernel lookup |
| `presets` | `presets.json` | run and profiler (ncu set / nsys domains) presets; parsed by `PresetCatalogParser` |
| `transport` | `transport.json` | log line patterns, host roles and budget fields for the transport view |
| `commands` | manifest `commands` | declared processes with file output; the only way a plugin runs code |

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
- `patterns` are matched against the **demangled** kernel name, with a fallback to the simple
  name; first match wins, order is significant.
- The validator checks that every pattern's regex compiles and that `source` is non-blank. It does
  not declare an error for a pattern that matches no current kernel; kernels appear and disappear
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

- `runs` have a unique `id` and a non-blank `program`; relative programs are relative to the project
  root.
- `profilers` have a unique `id`, a non-blank `target` naming a run, and `tool` equal to `ncu` or
  `nsys`.
- Presets are declarative data: they never bypass the existing dialogs and never run on their own.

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

- `roles` entries need a non-blank `id` and `host`; `budget` is a required object of non-blank,
  compiling Java regex strings keyed by budget/phase name.
- `dataPathCidr` and `managementCidr` are optional non-blank strings and implement one rule: a rate
  measured over the management subnet is never presented as a transport result.
- Patterns are applied to the project's existing log output by the plugin's `transport-report`
  command; a line that does not match is ignored. The log file is chosen in the KV Transport tab
  and passed to the command as `{log}`.
- No log format is invented here. If a field is missing from the logs, the report says so instead
  of guessing.

### `commands`

- `argv` is executed without a shell; placeholders are `{out}`, `{project}`, `{plugin}`, `{temp}`,
  `{log}`.
- `timeoutMs` is mandatory and bounded (1 s … 30 min).
- `workdir` is optional (default `.`), must be relative and must resolve to an existing directory
  inside the plugin directory.
- `outputs` is an optional list of plain file names (no blanks, `.`/`..`, path separators or
  duplicates). The first declared output names the file reserved at `{out}`.
- Command output is **file-based, not stdout-based**. The host creates a per-run temp directory and
  substitutes its path for `{out}`. `transport-report` is expected to write one schema-1 transport
  report JSON document there (max 4 MiB) and exit 0. stdout and stderr are captured only for
  diagnostics; stdout is not parsed as the report. A missing `{out}` file, unsupported schema or
  invalid JSON fails the run with a message naming the command, the exit code and the stream
  summaries. The temp directory is removed after the run.
- A command that uses `{log}` refuses to run until a log file is chosen in the KV Transport tab.
  Only an existing, readable regular file is accepted; `{log}` renders to its normalized absolute
  path.
- Commands run as local child processes through `ProcessCommandRunner` (a direct `ProcessBuilder`
  argv, no shell). The `CommandRunner` interface keeps execution injectable; no SSH command adapter
  is wired yet.

## Lifecycle

1. **Attach** — in the GPU Profiler tool window, open the `KV Transport` tab and press
   `Attach plugin…`. Pick the folder containing `plugin.json`. The absolute path is stored per
   project in `ProjectPluginSettings` (`gpu-dev-project-plugin.xml`). One project has at most one
   attached path: attaching another directory replaces the previous one.
2. **Validate** — the manifest is parsed and every capability payload is checked. The status line
   shows the plugin id and directory as valid (with warnings, if any) or invalid with the error
   count and first error. An invalid plugin is shown with its reason and cannot run its commands.
3. **Load / restore** — when the KV Transport tab is opened for a project with a stored path, the
   plugin is re-read and re-validated in the background.
4. **Reload** — press `Reload` after editing the plugin on disk; the manifest, payloads and commands
   are re-read and re-validated without an IDE restart. There is no automatic file watcher.
5. **Detach** — press `Detach` to clear the stored path and unload the plugin.

Pointer-file discovery is not implemented; the only discovery path is the project setting edited by
`Attach plugin…`.

## Precedence and provenance

Every value that can come from several layers (toolchain path, build command, profiler preset, kernel
mapping) resolves as:

```
explicit user setting  >  plugin  >  autodetection
```

The model carries the winning layer (`Provenance`, `ResolvedValue`). A value from a plugin is never
silently presented as a user setting, and a user setting is never overridden by a plugin.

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

1. `plugin.json` parses as strict JSON and contains only known top-level keys; comments are refused.
2. `id` matches its pattern, `name` is 1–80 characters, `apiVersion` equals the supported version.
3. Each `provides` entry has a payload; each payload key is listed in `provides`; `commands` is not
   allowed in `provides`.
4. Every referenced path exists, is relative, stays inside the plugin directory, and is not a symlink
   escaping it.
5. `commands`: mandatory timeout within bounds, placeholders are from the allowed set, `argv` is
   non-empty and has no shell metacharacter tricks (it is never passed to a shell); `workdir` is a
   relative existing directory inside the plugin; `outputs` are non-blank unique file names without
   path separators or directory references.
6. Capability payloads parse against their schema; regexes compile.
7. Unknown top-level keys in a capability payload are **warnings**, not errors; every schema and
   regex problem is an error.

A deliberately broken manifest must produce an error naming the exact field. That case is part of the
template's own test suite, so the documentation cannot rot.

## Tier 3: in-IDE plugin code

Out of scope for v1. Decided separately in `44x.5`. Default position: project knowledge that needs
behaviour is a `commands` entry (process boundary), and a project that needs a new **view** gets it as
a built-in view in `gpu-dev` driven by data, not as code loaded from a repository. If tier 3 ever
returns, it is the vendor companion plugin (`depends optional="true"`), not a per-project artifact.

## What ships in the `gpu-dev` zip

- This document and the quickstart are not packaged.
- `src/main/resources/project-plugin-template/` is packaged: manifest skeleton, kernel/preset/transport
  data examples, one stdlib-only script, a README, and a pointer example. `pointer.example` is not
  read by the loader (pointer-file discovery is not implemented).
- Nothing project-specific, ever.

## Decisions and conventions (v1)

Rulings adopted while the parser, validator, loader and transport view were written. Each one is
either enforced by code or pinned by a test.

1. **Grammar ownership.** `ManifestParser` is the authority for the manifest grammar: it rejects a
   malformed `id`, an `apiVersion` other than `1`, duplicate or unknown capabilities, `commands` in
   `provides`, a timeout outside 1 s … 30 min, an absolute `workdir`, unknown or mistyped command
   keys, and unknown top-level manifest keys. `PluginValidator` re-checks the loaded manifest
   defensively and adds the checks that need a filesystem or a payload schema: referenced paths,
   workdir containment/type, placeholders, output names, and every `data/*.json` payload.
   Unknown top-level payload keys are warnings.

2. **`commands` is implicit.** The presence of the `commands` object declares the capability; it is
   not allowed in `provides`. `provides` covers payload capabilities only (`kernels`, `presets`,
   `transport`), and each listed capability must have its payload key, and vice versa. A command-only
   plugin may declare `"provides": []`.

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

5. **Placeholders.** `{out}`, `{project}`, `{plugin}`, `{temp}` and `{log}` are the only names that can be
   substituted. `placeholders()` reports every `{name}` it sees, unknown ones included, so the
   validator can reject a typo; `render()` replaces allowed names only and leaves an unknown or
   unresolved token verbatim, so a missing value stays visible in the argv instead of becoming an
   empty argument. `{{` and `}}` are literal text and are not reported as placeholders. `{log}` is
   resolved only from a selected readable regular log file; a command using it fails before launch
   when no log is chosen.

6. **Workdir message.** The canonical wording is "workdir must be a relative path inside the plugin
   directory". The validator emits exactly that for absolute or escaping workdirs, and
   "workdir must resolve to an existing directory inside the plugin directory" when the path is
   missing, is a file or escapes through a symlink; the parser still emits the shorter "workdir must
   be relative" at `commands:<name>` for leading path separators.

7. **Tests are the contract.** `ShippedTemplateValidationTest` validates the packaged template and
   requires zero errors, and `TemplateResourcesTest` checks every packaged template file.
   `ManifestStrictnessTest` and `PluginValidatorTest` pin the exact path of a rejection (for example
   `plugin.json:id`, `commands:dump`, `data/kernels.json:patterns[0].source`), so a deliberately
   broken manifest must fail at a named field, not merely fail.

8. **Report output is a file.** The host reserves `{out}` inside a per-run temp directory. For
   `transport-report`, the file name comes from the first declared `outputs` entry (default
   `transport-report.json`), the command must write one schema-1 report JSON there and exit 0, and
   stdout/stderr are kept only as diagnostics. The runner reads at most 4 MiB and cleans the temp
   directory after success or failure.

9. **Single project setting, manual lifecycle.** The attached directory and the last selected
   transport log live in `ProjectPluginSettings`, separate from `GpuDevSettings`. Attach replaces any
   previous path, Reload is an explicit user action, and Detach clears the path. Pointer-file
   discovery is not implemented.

## Anti-goals

- No marketplace or registry of project plugins; no download, no update channel.
- No plugin-defined UI: a plugin may name a built-in view and supply its data, not draw its own.
- No second build system: commands are commands.
- No hidden execution: commands are explicit declared processes; the KV Transport view runs only the
  named `transport-report` command on an explicit user action.
- No per-project IDE plugin, no restart-on-load, no configuration written into the project repo.

## Implementation layout in `gpu-dev`

New top-level packages, deliberately away from packages that other work is touching:

```
src/main/kotlin/com/gpudev/projectplugin/
  manifest/   PluginManifest, PluginCommand, ManifestParser, PluginId
  model/      ValidationIssue, Severity, Provenance, ResolvedValue
  validate/   PluginValidator, ValidationReport
  load/       PluginDirectory, PluginRegistry, CommandRunner, CommandTemplate,
              ProcessCommandRunner, ProjectPluginService (ProjectPluginLoader)
  settings/   ProjectPluginSettings (project-scoped `gpu-dev-project-plugin.xml`)
  cli/        PluginValidatorCli (`plugin-validator <pluginDir> [--quiet]`)
  kernels/    KernelCatalog, KernelPattern, KernelMatch
  presets/    PresetCatalog, PresetCatalogParser, RunPreset, ProfilerPreset
  command/    PluginCommandRunner, PluginCommandRunResult
src/main/kotlin/com/gpudev/transport/
  model/      TransportReport, TransportReportParser, TransportBudget, NsysTransportBridge
  ui/         TransportTab, TransportPanel, TransportReportRunner, TransportLogInput
src/main/resources/project-plugin-template/
  plugin.json, data/{kernels,presets,transport}.json, scripts/example.py,
  README.md, pointer.example
docs/
  project-plugins.md, project-plugins-quickstart.md
```

Rules for the implementation:

- `projectplugin` must not import `com.gpudev.toolchain.*`, `com.gpudev.hostkit.*` or
  `com.gpudev.profiler.*`. Process execution arrives through the `CommandRunner` interface, and
  `ProcessCommandRunner` is the local `ProcessBuilder` adapter.
- No new third-party dependency: JSON via Gson (already used), everything else from the JDK.
- Registration reuses the existing GPU Profiler tool window: `ProfilerToolWindowFactory` adds the
  `KV Transport` tab (`TransportTab.create`). No new `plugin.xml` extension point is needed for the
  project-plugin model.
- `@State` storage for the plugin path (and selected transport log) is a new service in this package,
  not a field added to `GpuDevSettings`, so no settings migration is involved.

The transport model is not part of the project-plugin package: `com.gpudev.transport.model` consumes
the `transport-report` JSON without depending on the project plugin's internals. The transport UI in
`com.gpudev.transport.ui` hosts the attach/reload/run flow through the project plugin service and
runners.
