# Example project plugin template

This directory is the skeleton a project copies to describe itself to `gpu-dev`. It is not loaded
from the plugin zip; only `plugin.json` is mandatory, everything else is referenced from it by a
relative path.

## Use it

1. Copy this directory out of the IDE and into the project or a sibling checkout.
2. Open `plugin.json` and change `id`, `name` and `requiresGpuDev`. The id must match
   `[a-z0-9][a-z0-9-]{1,31}` and must be unique for the project.
3. Edit `data/kernels.json`, `data/presets.json` and `data/transport.json` for the real sources,
   artifacts, presets and log lines. `data/transport.json` also carries an optional `transport`
   block (`kind`, `source`, `destination`, e.g. `ram->vram`, `ssd->vram`, `vram->vram`,
   `vram->net->vram`) that the report can copy into its header. Remove a capability from
   `provides` and its key if the project does not have it; a listed capability without a payload is
   an error.
4. Attach the directory in the GPU Profiler tool window header: press `Plugin ▾ → Attach plugin…`
   and pick the folder that contains `plugin.json` (the `KV Transport` tab opens the same menu
   action). The path is stored per project. There is no automatic file watcher; press
   `Plugin ▾ → Reload` after editing files and `Plugin ▾ → Detach` to unload it.
5. Run the validator (the `gpu-dev` status panel or `PluginValidator` in CI) before relying on it.

Pointer-file discovery is not implemented; `pointer.example` is only a leftover template document.

## Rules that bite

- **JSON is strict.** Unknown manifest keys are errors. Unknown top-level payload keys are warnings,
  not errors, but fix them anyway. Comments are not allowed; only standard JSON.
- Paths are relative to the plugin directory, never absolute; `..` and symlinks that leave the
  directory are rejected.
- Regexes are Java regexes and must compile. `patterns` match the demangled kernel name, first match
  wins, order matters.
- Every command has a mandatory `timeoutMs` (1 s … 30 min) and runs without a shell. `argv` and
  `timeoutMs` are required; `workdir` defaults to `.` and must be an existing directory inside the
  plugin directory.
- Placeholders in `argv` are `{out}`, `{project}`, `{plugin}`, `{temp}`, and `{log}`. Anything else
  that looks like a placeholder is a validation error.
- Command output is file-based, not stdout-based. The host creates a per-run temp directory and
  substitutes its path into `{out}`; the first declared `outputs` entry names the file reserved there.
  The command must write the output document to `{out}` and exit 0. stdout and stderr are kept only
  as diagnostics.
- `{log}` is the log file selected with `Log file…` in the `KV Transport` tab. It must be an
  existing, readable regular file; a command using `{log}` refuses to run until one is chosen.
- The plugin never writes into the project repository and never accesses the network.

## Scripts

- `scripts/example.py` is the `hello` command: stdlib only, prints one JSON object on stdout, exits 2
  on unknown arguments. Replace it with a useful project command or drop it.
- `scripts/example_transport.py` is the `transport-report` command. It accepts `--log FILE --out OUT`,
  validates that the log exists and is a regular file, scans it in bounded chunks, and writes a
  minimal schema-1 transport report to `--out` with empty `requests`/`phases`, `evidence.timestamp`
  `"none"`, and a warning that no transport log lines matched. It is a runnable example, not a real
  parser: replace it with the project's own parser or extend it to match the project's log format.

## Run the transport report

1. Attach this plugin (or your edited copy) with `Plugin ▾ → Attach plugin…` in the GPU Profiler
   tool window header. The status line in `KV Transport` must show it as valid.
2. Press `Log file…` and pick a log file (any readable file works with the example script).
3. Press `Run transport-report`. The host runs the declared command with `{plugin}`, `{log}` and
   `{out}` substituted, reads the schema-1 report from the `{out}` file named by `outputs`, and shows
   its warnings and counters. A missing `{out}` file, invalid JSON, or a wrong schema fails the run
   with a clear message.
4. If your plugin also declares a command named `capture`, the `Capture & report` button runs it
   first, takes its declared `{out}` file as the log (it must be a non-empty regular file), then
   runs `transport-report` automatically.
