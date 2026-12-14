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
   `README.md`.
2. Open `plugin.json` and change `id` and `name`. The `id` must match `[a-z0-9][a-z0-9-]{1,31}` and
   be unique for the project. Leave `apiVersion` at the supported value; the template already does.
3. Point the project at that directory from the GPU Profiler tool window: open the `KV Transport` tab
   and use `Attach plugin…` to pick the folder that contains `plugin.json`. The path is stored per project.
4. The status line should name the plugin and show whether it is valid. If it says the directory is not
   a plugin, `plugin.json` is missing, unreadable, or invalid.
5. After editing the plugin on disk, click `Reload`. Delete or rename a payload, reload, and confirm the
   status becomes invalid with a clear reason. Use `Detach` to stop using the plugin.

## Editing data

Each capability in `provides` needs a payload key in the manifest pointing at a relative file. Payloads
are validated before anything is exposed, so a broken file disables the plugin instead of half-loading it.

**Kernels** (`kernels.json`) map kernel names to sources:

- `sources` and `artifacts` are globs relative to the project root. `*` never crosses `/`, `**` does.
- `patterns` are regular expressions matched against the demangled kernel name.
- First match wins; order is significant. Put the specific pattern above the general one.
- A pattern that matches nothing is a warning, not an error, because kernels come and go between builds.

**Presets** (`presets.json`) describe runs and the profilers that target them:

- `runs` name a program and its arguments; relative programs resolve from the project root.
- `profilers` name a `tool`, the run `target`, and the tool's options (`ncuSet`, `nsysTrace`).
- Presets prefill the existing dialogs. They never bypass them: you still review and press OK.

**Transport** (`transport.json`) reads logs the project already writes:

- `budget` patterns extract named fields from matching lines. Unmatched lines are ignored, and a field
  missing from the log is reported as missing, not guessed.
- `roles` name hosts and the SSH profile used to reach them.
- `dataPathCidr` and `managementCidr` enforce one rule: a rate measured over the management subnet is
  never presented as a transport result.

## Commands

A command is the only way a plugin runs code. It is a process, not a plugin hook.

- `argv` is executed without a shell. There is no globbing, no pipes, no `&&`, no environment
  expansion. If you need a shell, invoke it explicitly as the first argument and own the quoting.
- Placeholders are substituted: `{out}`, `{project}`, `{plugin}`, `{temp}`, and `{log}` (the selected
  transport log; a command that uses it refuses to run until a log file is chosen). Anything else that
  looks like a placeholder is an error.
- `argv` and `timeoutMs` are required. `timeoutMs` is milliseconds (1 s to 30 min), with no default and no unlimited run. `workdir` is optional (default `.`, relative, must stay inside the plugin directory). `outputs` is an optional list of declared output names.
- The process must write exactly one JSON document to stdout. Diagnostic chatter belongs on stderr.
- On failure the error names the command, its exit code and the tail of stderr. Nothing is retried
  and nothing is guessed from partial output. The same `argv` runs locally or over SSH.

## Strictness

JSON is parsed strictly: comments are refused. Unknown manifest keys are errors; unknown top-level payload keys are warnings (fix them anyway).

Errors name the file and the path inside it, so a message like

```
data/kernels.json:patterns[2].regex
```

means the third element of the `patterns` array in `data/kernels.json`, and the bad value is `regex`
there. `[2]` is zero-based. Fix that field; do not rename the file to shake the error.

## Precedence

Every value that can come from more than one place resolves in this order:

```
explicit user setting  >  project plugin  >  autodetection
```

The UI shows the winning layer for each value. A plugin value is never presented as your setting, and
your setting is never overridden by a plugin. When something looks ignored, check which layer won
before editing the plugin.

## Do and do not

- Do keep the plugin out of the repository, or commit only a git-ignored pointer to its directory.
  The loader never writes into the project, and neither should you.
- Do not add sampling, tracing or instrumentation to the project to feed the plugin. It reads what the
  project already produces; missing data is reported, not fabricated.
- Do not expect the plugin to draw its own UI. It may name a built-in view and supply its data; the
  view itself belongs to `gpu-dev`.
- Do not encode a build system in the plugin. Commands are commands.
- Do not rely on hidden execution: every declared command is shown before its first run.

## Troubleshooting

| Symptom | Likely cause | Fix |
| --- | --- | --- |
| Status line shows no plugin | no path set, or path points at a directory without `plugin.json` | set one path; check the file name and location |
| Error names `id` as invalid | id violates `[a-z0-9][a-z0-9-]{1,31}` or collides in this project | rename the id; ids are per project |
| Error says capability and payload disagree | a name in `provides` has no payload key, or a payload key is not in `provides` | make the two lists identical |
| Error says a path escapes the directory | an absolute path, a `..` segment, or a symlink leaving the plugin directory | use a plain relative path inside the plugin |
| Command times out, or its output is not JSON | `timeoutMs` missing/out of bounds, or stdout is not one JSON document | set a bounded timeout; move logging to stderr |

Full manifest, capability schemas and validation list: [project-plugins.md](project-plugins.md).
