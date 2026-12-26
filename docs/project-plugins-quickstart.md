# Project plugins: quickstart

A project plugin is a directory of JSON and small scripts that teaches `gpu-dev` the facts it cannot
guess about one repository: which sources contain kernels, which binaries to inspect, which run and
profiler presets make sense, and how to read that project's transport log. This page is the practical
path; the full schema, validation rules and failure model are in [project-plugins.md](project-plugins.md).

## What it is and is not

| It is | It is not |
| --- | --- |
| a local directory you own | an IDE plugin from Plugin Manager |
| attached to one project, inert elsewhere | application-wide configuration |
| loaded, reloaded and removed without a restart | something that needs a restart to take effect |
| copied from a template that ships with `gpu-dev` | downloaded, resolved or updated over the network |
| data plus declared commands | code that runs inside the IDE |

One project has at most one attached plugin path. Attaching a different directory replaces the previous one.

## Five-minute path

1. Copy the shipped template out of the plugin zip (or `src/main/resources/project-plugin-template/`)
   into a directory outside this repository. Keep it whole: `plugin.json`, `data/`, `scripts/`,
   `README.md`. (`pointer.example` is only a leftover template example; pointer-file discovery is
   not implemented.)
2. Open `plugin.json` and change `id` and `name`. The `id` must match `[a-z0-9][a-z0-9-]{1,31}` and
   be unique for the project. Leave `apiVersion` at the supported value; the template already does.
   `requiresGpuDev` is optional metadata and is currently not enforced at load time.
3. Point the project at that directory from the GPU Profiler tool window header: press
   `Plugin ▾ → Attach plugin…` and pick the folder that contains `plugin.json`. The path is stored per project.
4. The `KV Transport` status line should name the plugin and show whether it is valid. It reports the
   plugin id and directory as valid (including any warning count) or invalid with the first error. If
   it says the directory is not a plugin, `plugin.json` is missing, unreadable, or invalid.
5. After editing the plugin on disk, press `Plugin ▾ → Reload`. Delete or rename a payload, reload,
   and confirm the status becomes invalid with a clear reason. Use `Plugin ▾ → Detach` to clear the
   stored path and stop using the plugin. There is no automatic file watcher; reload is always the
   explicit action.

## Editing data

Each capability in `provides` needs a payload key in the manifest pointing at a relative file. Payloads
are validated before anything is exposed, so a broken file disables the plugin instead of half-loading it.
Unknown top-level payload keys are warnings, not errors—fix them anyway.

**Kernels** (`kernels.json`) map kernel names to sources:

- `sources` and `artifacts` are globs relative to the project root. `*` never crosses `/`, `**` does.
- `patterns` are regular expressions matched against the demangled kernel name, with a fallback to
  the simple name.
- First match wins; order is significant. Put the specific pattern above the general one.
- The validator checks that each regex compiles and that `source` is non-blank; it does not report an
  error for a pattern that matches no current kernel, because kernels come and go between builds.

**Presets** (`presets.json`) describe runs and the profilers that target them:

- `runs` need a unique `id` and a `program`; relative programs resolve from the project root.
- `profilers` need a unique `id`, a `target` run id, and `tool` equal to `ncu` or `nsys`, plus the
  tool's options (`ncuSet`, `nsysTrace`).
- Presets are declarative data: they never bypass the existing dialogs and never run on their own.

**Transport** (`transport.json`) reads logs the project already writes:

- `roles` entries need `id` and `host` and may name the SSH profile used to reach them.
- `budget` is a required object of patterns that extract named fields from matching lines. Unmatched
  lines are ignored, and a field missing from the log is reported as missing, not guessed.

## Commands

A command is the only way a plugin runs code. It is a process, not a plugin hook.

- `argv` is executed without a shell. There is no globbing, no pipes, no `&&`, no environment
  expansion. If you need a shell, invoke it explicitly as the first argument and own the quoting.
- Placeholders are substituted: `{out}`, `{project}`, `{plugin}`, `{temp}`, and `{log}`. `{log}` is
  the log selected with `Log file…` in the `KV Transport` tab; it must be an existing, readable
  regular file, and a command that uses `{log}` refuses to run until one is chosen. Anything else
  that looks like a placeholder is an error.
- `argv` and `timeoutMs` are required. `timeoutMs` is milliseconds (1 s to 30 min), with no default and no unlimited run. `workdir` is optional (default `.`, relative, must resolve to an existing directory inside the plugin directory). `outputs` is an optional list of plain file names (non-blank, not `.` or `..`, no path separators, no duplicates).
- Output is file-based: the host creates a per-run temp directory and puts its path into `{out}`. The
  first declared output names the file reserved there (default `transport-report.json` for the
  transport command). The `transport-report` command must write one schema-1 transport report JSON
  document to that `{out}` file and exit 0; it is read only from the file (max 4 MiB), not from
  stdout. stdout and stderr are kept only as diagnostics.
- On failure the error names the command, its exit code and summaries of stdout/stderr. Missing
  `{out}` files, oversized files, invalid JSON and unsupported schemas also fail with a clear
  message. The temp directory is cleaned up after the run. Nothing is retried and nothing is guessed
  from partial output.
- Commands run locally as direct child processes (`ProcessBuilder`, no shell). The same `argv` runs
  unchanged wherever the runner is used.

## Running the transport report

In `GPU Profiler → KV Transport`:

1. Attach a valid plugin whose `commands` object declares `transport-report` (via
   `Plugin ▾ → Attach plugin…` in the profiler header).
2. If the command uses `{log}`, click `Log file…` and choose the transport log file. The selection is
   remembered per project; a directory or unreadable file is rejected with a status message.
3. Click `Run transport-report`. The command writes its report JSON to `{out}`; the tab loads it and
   shows budget bars, per-request rows, counters and warnings.
4. If the plugin also declares a `capture` command, `Capture & report` runs it first, uses its
   non-empty `{out}` file as the log, then runs `transport-report` automatically.
5. `Load JSON…` loads a previously written report JSON manually as a fallback. `Import NSYS…` (in the
   profiler header) and `Refresh NSYS bubbles` derive GPU busy/idle bubbles from the current Nsight
   Systems report.

## Strictness

JSON is parsed strictly: comments are refused. Unknown manifest keys are errors; unknown top-level payload keys are warnings (fix them anyway).

Errors name the file and the path inside it, so a message like

```
data/kernels.json:patterns[2].regex
```

means the third element of the `patterns` array in `data/kernels.json`, and the bad value is `regex`
there. `[2]` is zero-based. Fix that field; do not rename the file to shake the error.

The same validator is available to CI and agents as `plugin-validator <pluginDir> [--quiet]`, with
exit code 0 for valid, 1 for invalid and 2 for a usage error.

## Precedence

Every value that can come from more than one place resolves in this order:

```
explicit user setting  >  project plugin  >  autodetection
```

The plugin model carries the winning layer (`Provenance`), so a plugin value is never presented as
your setting, and your setting is never overridden by a plugin. When something looks ignored, check
which layer won before editing the plugin.

## Do and do not

- Do keep the plugin anywhere local you like; the loader stores the attached directory in project
  state (`ProjectPluginSettings`), not in the project. Pointer-file discovery is not implemented, so
  a pointer file in the repository is not read. The loader never writes into the project, and
  neither should you.
- Do not add sampling, tracing or instrumentation to the project to feed the plugin. It reads what the
  project already produces; missing data is reported, not fabricated.
- Do not expect the plugin to draw its own UI. It may name a built-in view and supply its data; the
  view itself belongs to `gpu-dev`.
- Do not encode a build system in the plugin. Commands are commands.
- Do not rely on hidden execution: commands are explicit declared processes, and the KV Transport
  view runs only `transport-report` when you press its button.

## Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| Status line shows no plugin | no path set | use `Plugin ▾ → Attach plugin…` in the profiler header |
| Status says `plugin.json` is missing/unreadable | attached directory has no valid manifest, or the path is wrong | pick the folder that contains `plugin.json`; check the file |
| Error names `id` as invalid | id violates `[a-z0-9][a-z0-9-]{1,31}` or collides in this project | rename the id; ids are per project |
| Error says capability and payload disagree | a name in `provides` has no payload key, or a payload key is not in `provides` | make the two lists identical |
| Error says a path escapes the directory | an absolute path, a `..` segment, or a symlink leaving the plugin directory | use a plain relative path inside the plugin |
| `transport-report` refuses to run | plugin is invalid, no `transport-report` command is declared, or `{log}` is used without a chosen log | fix validation, declare the command, or choose `Log file…` |
| `Capture & report` refuses to run | no `capture` command declared, or capture exits non-zero / writes no non-empty `{out}` file | declare a `capture` command that writes the log to `{out}` and exits 0 |
| Command times out or fails | `timeoutMs` missing/out of bounds, non-zero exit, or timeout | set a bounded timeout; move diagnostic chatter to stderr |
| Report is not loaded | `{out}` file was not written, is over 4 MiB, is invalid JSON, or has the wrong schema | write one schema-1 report JSON document to `{out}` and exit 0 |

Full manifest, capability schemas and validation list: [project-plugins.md](project-plugins.md).
