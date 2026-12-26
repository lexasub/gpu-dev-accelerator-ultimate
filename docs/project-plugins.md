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
| Pointer to the plugin directory | Project-scoped IDE setting (`ProjectPluginSettings`, edited from the `Plugin ▾` header menu) | **no** |

Pointer-file discovery is not implemented: the loader reads only the project-scoped plugin directory
setting written by **Plugin ▾ → Attach plugin…**. The template's `pointer.example` is a leftover template file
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
| `requiresGpuDev` | no | optional compatibility string; parsed and stored, **not enforced today** (no version check) |
| `provides` | yes | list of payload capability names (`kernels`, `presets`, `transport`); may be empty only when the `commands` key is present |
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
- `profilers` have a unique `id`, a non-blank `target` naming a declared run `id`, and `tool`
  equal to `ncu` or `nsys`.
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
  "transport": {
    "kind": "vram->net->vram",
    "source": "192.168.10.2 prefill",
    "destination": "192.168.10.1 decode"
  }
}
```

- `roles` entries need a non-blank `id` and `host`; `budget` is a required object of non-blank,
  compiling Java regex strings keyed by budget/phase name.
- `transport` is an optional object (`kind`, `source`, `destination`, all non-blank strings) naming
  what carries the KV blocks, e.g. `ram->vram`, `ssd->vram`, `vram->vram`, `vram->net->vram`. The
  IDE only displays it; the plugin's command is expected to copy it into `transport-report.json`.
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
- A command named `capture` is an optional convention for the `Capture & report` button: the button
  runs `capture`, takes the file at its declared `{out}` (the first `outputs` entry) as the
  transport log — it must exist and be non-empty — and then runs `transport-report` with that path
  as `{log}`. Without a `capture` command the button reports that no `capture` command is declared.
- Commands run as local child processes through `ProcessCommandRunner` (a direct `ProcessBuilder`
  argv, no shell). The `CommandRunner` interface keeps execution injectable; no SSH command adapter
  is wired yet.

## Schema reference

Compact field reference for the current v1 reader. All JSON is standard JSON with no comments;
paths are relative to the plugin directory unless stated otherwise.

### Manifest fields (`plugin.json`)

| Field | Required | Rule |
| --- | --- | --- |
| `id` | yes | string matching `^[a-z0-9][a-z0-9-]{1,31}$` (2–32 characters) |
| `name` | yes | non-blank string, 1–80 characters |
| `apiVersion` | yes | integer, must equal `1` |
| `requiresGpuDev` | no | optional string; parsed and stored, **not enforced today** (no version comparison) |
| `provides` | yes | array of unique names from `kernels`, `presets`, `transport`; empty only with the `commands` key; `commands` is not allowed here |
| `commands` | no | object of command definitions; its presence declares the implicit `commands` capability |
| `kernels` | iff `kernels` in `provides` | string path to the kernels payload |
| `presets` | iff `presets` in `provides` | string path to the presets payload |
| `transport` | iff `transport` in `provides` | string path to the transport payload |

- Unknown top-level manifest keys are errors. Every `provides` entry needs its payload key, and
  every payload key must be listed in `provides`.
- Every referenced path must exist and stay inside the plugin directory: absolute paths, `..`
  escapes and symlinks leaving the directory are rejected.
- `plugin.json` is read up to 2 MiB; a payload file is read up to 2 MiB.

### Command fields (`commands.<name>`)

| Field | Required | Rule |
| --- | --- | --- |
| `argv` | yes | non-empty array of strings; executed directly without a shell |
| `workdir` | no | relative path; default `.`; must resolve to an existing directory inside the plugin directory |
| `timeoutMs` | yes | integer in `1000..1800000` (1 s … 30 min); no default and no unlimited run |
| `outputs` | no | array of plain file names: non-blank, not `.` or `..`, no `/` or `\`, no duplicates |

- Unknown command keys are errors. The first `outputs` entry names the file reserved at `{out}`;
  `transport-report` defaults to `transport-report.json` when `outputs` is absent or empty, and the
  generic command runner defaults to `output.json`.
- `workdir` cannot escape the plugin directory through `..` or a symlink. Only the key names above
  are accepted inside a command object.

### Placeholders

| Placeholder | Value |
| --- | --- |
| `{out}` | absolute path of the reserved output file inside the per-run temp directory |
| `{project}` | absolute normalized project root |
| `{plugin}` | absolute normalized plugin directory |
| `{temp}` | absolute path of the per-run temp directory; the transport runner removes it after the run |
| `{log}` | absolute normalized path of the selected, readable, regular log file |

- These five names are the only allowed placeholders in `argv`; any other `{name}` is a validation
  error. `{log}` is required for commands that use it: the command refuses to run until a log file
  is chosen with `Log file…`, and only a readable regular file is accepted.
- Rendering leaves unknown or unresolved tokens verbatim. `{{` and `}}` are literal braces and are
  not placeholders.

### Payload schemas

All three payloads are JSON objects. Unknown top-level keys are **warnings** (the plugin still
loads); unknown nested keys are not reported. Missing or wrong-typed required fields are errors.

#### `kernels.json`

| Field | Required | Rule |
| --- | --- | --- |
| `sources` | yes | array of non-blank strings (globs relative to the project root) |
| `artifacts` | yes | array of non-blank strings (globs relative to the project root) |
| `patterns` | yes | array of objects, each with a non-blank `regex` (valid Java regex) and non-blank `source` |

#### `presets.json`

| Field | Required | Rule |
| --- | --- | --- |
| `runs` | yes | array of run objects |
| `profilers` | yes | array of profiler objects |

| Object | Field | Required | Rule |
| --- | --- | --- | --- |
| run | `id` | yes | non-blank, unique within `runs` |
| run | `program` | yes | non-blank string; relative programs resolve from the project root |
| run | `args` | no | array of non-blank strings (default empty) |
| run | `cwd` | no | non-blank string |
| profiler | `id` | yes | non-blank, unique within `profilers` |
| profiler | `target` | yes | non-blank run `id`; the validator rejects an unknown target |
| profiler | `tool` | yes | `ncu` or `nsys` |
| profiler | `ncuSet` | no | non-blank string (ncu option) |
| profiler | `nsysTrace` | no | non-blank string (nsys option) |

The validator checks required ids, `program`/`target` (including that `target` names a run), `tool`
and optional field types; `PresetCatalogParser` also enforces nested field types when presets are
read.

#### `transport.json`

| Field | Required | Rule |
| --- | --- | --- |
| `roles` | yes | array of objects; each needs non-blank `id` and `host` (extra keys like `profile` are ignored) |
| `budget` | yes | object whose values are non-blank strings that compile as Java regexes, keyed by budget/phase name |
| `transport` | no | object with optional non-blank strings `kind`, `source`, `destination`; unknown keys warn |
| `dataPathCidr`, `managementCidr` | no | deprecated legacy keys; accepted but ignored (no effect) |

#### `transport-report.json` (command output)

The `transport-report` command must write a UTF-8 JSON object to `{out}` and exit 0; the file is
read up to 4 MiB. Absent optional fields are tolerated; wrong types fail the parse.

| Field | Required | Rule |
| --- | --- | --- |
| `schema` | yes | integer, must equal `1` |
| `source` | no | string |
| `transport` | no | object with optional non-blank strings `kind`, `source`, `destination` (`kind` e.g. `ram->vram`, `ssd->vram`, `vram->net->vram`) |
| `requests` | no | array of request objects; each needs a string `request` (see fields below) |
| `counters` | no | object of counters; absent values default to `0` or `{}` |
| `phases` | no | array of objects; each needs `name` (string) and `ms` (64-bit integer) |
| `evidence` | no | object; optional `timestamp` and `patterns` (see below) |
| `warnings` | no | array of strings; parser-generated warnings are appended |

Optional request fields: `kv_bytes` (64-bit integer), `credits` (int), `imported_tokens` (int),
`retransmits` (int, default `0`), `retransmitted_chunks` (int array, default `[]`), `chunks_total`
(int), `import_ms` (64-bit integer), `log_line` (int), `first_token_ms` (non-negative 64-bit
integer), `first_token_line` (non-negative int). Missing numbers stay `null` except
`retransmits`/`retransmitted_chunks`.

Counter fields: `lines_scanned`, `lines_matched`, `lines_unmatched` (64-bit integers), `requests`
(int), `patterns` (object of int values). Evidence fields: `timestamp` is one of `none`, `iso`,
`monotonic`, `epoch-ms` (an unknown value warns and becomes `none`); `patterns` is an object of
string values.

Unknown keys inside a report are ignored. Duplicate `request` ids produce a warning, not a parse
failure. A non-object document or an unsupported `schema` fails.

## Lifecycle

1. **Attach** — in the GPU Profiler tool window header, press `Plugin ▾ → Attach plugin…`. Pick
   the folder containing `plugin.json`. The absolute path is stored per project in
   `ProjectPluginSettings` (`gpu-dev-project-plugin.xml`). One project has at most one attached path:
   attaching another directory replaces the previous one. Validation runs off the EDT; the
   `KV Transport` status line refreshes when it finishes.
2. **Validate** — the manifest is parsed and every capability payload is checked. The status line
   shows the plugin id and directory as valid (with warnings, if any) or invalid with the error
   count and first error. An invalid plugin is shown with its reason and cannot run its commands.
3. **Load / restore** — when the KV Transport tab is opened for a project with a stored path, the
   plugin is re-read and re-validated in the background.
4. **Reload** — press `Plugin ▾ → Reload` after editing the plugin on disk; the manifest, payloads
   and commands are re-read and re-validated without an IDE restart, and the `KV Transport` tab's
   status and command list refresh. There is no automatic file watcher.
5. **Detach** — press `Plugin ▾ → Detach` to clear the stored path, unload the plugin and clear the
   transport view.

Pointer-file discovery is not implemented; the only discovery path is the project setting edited by
`Plugin ▾ → Attach plugin…`.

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

## Troubleshooting

| Symptom | Likely cause and message | Fix |
| --- | --- | --- |
| Invalid plugin | strict JSON/comment, unknown manifest key, bad field or duplicate capability; the first issue path names the field | fix the named file/field (`plugin.json:id`, `data/kernels.json:patterns[0].regex`), then press `Plugin ▾ → Reload` (no auto-reload) |
| Capability/payload mismatch | `provides` and payload keys disagree, or a path is missing/escaping (`'kernels' is listed in provides but its payload is missing`, `file not found`) | align `provides` and payload keys; use an existing relative file inside the plugin; `Plugin ▾ → Reload` |
| `workdir` rejected | absolute/escaping/missing/non-directory path; messages name the required relative plugin directory | use an existing relative directory inside the plugin, or omit `workdir` to use `.` |
| `{log}` refused | no log selected, or path missing, a directory, or unreadable (`log file does not exist or is not a regular file`, `log file is not readable`) | pick a readable regular file with `Log file…`; directories such as the project root are refused |
| NSYS bubbles empty | report has no GPU work events (`GPU bubble: no GPU work events in NSYS report`); API-only and zero-duration rows are excluded | import NSYS with `KERNEL`/`MEMCPY`/`GPU_WORK` events, then press `Refresh NSYS bubbles` |
| No transport report loaded | no run yet, invalid plugin/no command, missing `{log}`, failed command, missing/oversized/invalid `{out}`, or wrong `schema` | fix the error and press `Run transport-report`, or use `Load JSON…` on a valid report |

## Tier 3: in-IDE plugin code

Out of scope for v1. Decided separately in `44x.5`. Default position: project knowledge that needs
behaviour is a `commands` entry (process boundary), and a project that needs a new **view** gets it as
a built-in view in `gpu-dev` driven by data, not as code loaded from a repository. If tier 3 ever
returns, it is the vendor companion plugin (`depends optional="true"`), not a per-project artifact.

## What ships in the `gpu-dev` zip

- This document and the quickstart are not packaged.
- `src/main/resources/project-plugin-template/` is packaged: manifest skeleton, kernel/preset/transport
  data examples, stdlib-only example scripts, a README, and a pointer example. `pointer.example` is not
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
   directory after success or failure. The optional `capture` command runs first under
   `Capture & report`; its non-empty output file becomes the `{log}` of the following
   `transport-report` run.

9. **Single project setting, manual lifecycle.** The attached directory and the last selected
   transport log live in `ProjectPluginSettings`, separate from `GpuDevSettings`. Attach replaces any
   previous path, `Plugin ▾ → Reload` is an explicit user action, and `Plugin ▾ → Detach` clears the path. Pointer-file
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
  plugin.json, data/{kernels,presets,transport}.json,
  scripts/{example.py, example_transport.py}, README.md, pointer.example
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
