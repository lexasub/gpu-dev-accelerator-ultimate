# Example project plugin template

This directory is the skeleton a project copies to describe itself to `gpu-dev`. It is not loaded
from the plugin zip; only `plugin.json` is mandatory, everything else is referenced from it by a
relative path.

## Use it

1. Copy this directory out of the IDE and into the project or a sibling checkout.
2. Open `plugin.json` and change `id`, `name` and `requiresGpuDev`. The id must match
   `[a-z0-9][a-z0-9-]{1,31}` and must be unique for the project.
3. Edit `data/kernels.json`, `data/presets.json` and `data/transport.json` for the real sources,
   artifacts, presets and log lines. Remove a capability from `provides` and its key if the project
   does not have it; a listed capability without a payload is an error.
4. Point `gpu-dev` at the directory: either the IDE setting, or a git-ignored pointer file inside the
   project (see `pointer.example`). One plugin path per project; two is refused.
5. Run the validator (the `gpu-dev` status panel or `PluginValidator` in CI) before relying on it.

Keep the pointer file out of version control: it names a machine-local path.

## Rules that bite

- **JSON is strict.** Unknown keys are errors, not ignored, in the manifest and in every payload.
  Comments are not allowed; only standard JSON.
- Paths are relative to the plugin directory, never absolute; `..` and symlinks that leave the
  directory are rejected.
- Regexes are Java regexes and must compile. `patterns` match the demangled kernel name, first match
  wins, order matters.
- Every command has a mandatory `timeoutMs` (1 s … 30 min), runs without a shell, and must write one
  JSON document to stdout. Placeholders are `{out}`, `{project}`, `{plugin}`, `{temp}`, `{log}`.
- The plugin never writes into the project repository and never accesses the network.

## Scripts

`scripts/example.py` is the `hello` command: stdlib only, one JSON object, exit 2 on unknown
arguments. Replace it with the project's own script or drop the command.
