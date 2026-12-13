# cuda-gdb DAP path (planned)

## Goal

Provide one external `cuda-gdb (MI) -> DAP` adapter that both integration points reuse:

- **CLion 2025.3+** built-in DAP run configuration/profile (native IDE DAP client).
- **OpenIDE / IntelliJ** via **LSP4IJ** debug adapter server integration.

The adapter is the single owner of the MI-to-DAP translation. IDE-specific layers only configure how to launch/connect to it; they do not reimplement cuda-gdb protocol handling.

This is separate from the plugin's existing interactive local/remote cuda-gdb session (terminal/MI-driven Run tab). The DAP path is for IDE-native debugging UX (breakpoints, stack, variables, stepping) through a standard DAP client.

## CLion 2025.3+ built-in DAP profile (sketch)

CLion 2025.3+ exposes a built-in DAP debug profile. Transport: **stdio** (2025.3+); **TCP** is available in **2026.1+** (adapter listens/connects on a port).

Example launch sketch (field names follow CLion DAP profile settings; adjust to the exact CLion UI/JSON):

```json
{
  "type": "dap",
  "name": "CUDA app (cuda-gdb DAP)",
  "request": "launch",
  "program": "${workspaceFolder}/build/my_cuda_app",
  "args": ["--flag"],
  "cwd": "${workspaceFolder}",
  "env": {
    "CUDA_VISIBLE_DEVICES": "0"
  },
  "stopOnEntry": false,
  "adapter": {
    "command": ["/path/to/cuda-gdb-dap", "--cuda-gdb", "/usr/local/cuda/bin/cuda-gdb"],
    "transport": "stdio"
  }
}
```

Example attach sketch:

```json
{
  "type": "dap",
  "name": "Attach CUDA (cuda-gdb DAP)",
  "request": "attach",
  "pid": 12345,
  "adapter": {
    "command": ["/path/to/cuda-gdb-dap", "--cuda-gdb", "/usr/local/cuda/bin/cuda-gdb"],
    "transport": "stdio"
  }
}
```

TCP (2026.1+) sketch: configure the adapter to listen on `host:port` and point the CLion DAP profile at that TCP endpoint instead of a stdio command.

## OpenIDE / LSP4IJ usage (sketch)

OpenIDE is an IntelliJ-platform fork (2025.3 base = build 253). LSP4IJ is available on its marketplace and can register a DAP debug adapter server.

Sketch (LSP4IJ Debug Adapter Server definition / settings):

- **Server name:** `cuda-gdb (DAP)`
- **Command:** `/path/to/cuda-gdb-dap --cuda-gdb /usr/local/cuda/bin/cuda-gdb`
- **Transport:** stdio (or TCP endpoint when supported/configured)
- **Launch/attach parameters:** passed as the DAP `launch`/`attach` request arguments (see schema below).

The LSP4IJ DAP client drives breakpoints/threads/stack/variables; the adapter translates them to cuda-gdb MI commands and MI/`*stopped` events back to DAP responses/events.

## Minimal launch/attach argument schema

The adapter accepts standard DAP `launch`/`attach` arguments (camelCase). Minimal fields:

| Field | Type | launch | attach | Meaning |
|---|---|---:|---:|---|
| `request` | `"launch" \| "attach"` | req | req | DAP request kind. |
| `program` | string | req | no | Absolute path to the CUDA executable to debug. |
| `args` | string[] | opt | no | Program arguments (argv after `--args`). |
| `cwd` | string | opt | no | Working directory for the inferior. |
| `env` | object (string->string) | opt | no | Environment variables for the inferior (merged/overridden per adapter policy). |
| `pid` | number | no | req | Process ID to attach to. |
| `cudaGdbPath` | string | opt | opt | Path to `cuda-gdb`; defaults to `cuda-gdb` on `PATH`. |
| `stopOnEntry` | boolean | opt | no | Stop at entry/main before user continues (default: false). |

Notes:
- `launch` requires `program`; `attach` requires `pid`.
- Adapter-specific extensions (e.g. cuda-gdb startup `-ex` commands, remote MI target) are out of scope for the minimal schema and should be added as namespaced optional fields once needed.

## CUDA-specific UI scope

CUDA-specific debugger UI — **warps, lanes, kernel focus / current CUDA focus** — remains a **separate native XDebugger track** in the plugin. The DAP adapter provides standard debugger semantics (breakpoints, threads, stack frames, variables, evaluate, stepping). Rich CUDA state visualization is not modeled as generic DAP UI and should be delivered by native IntelliJ/XDebugger components that query cuda-gdb (or a side channel) for CUDA focus/warp/lane data.

## Platform / availability notes

- **OpenIDE** is an IntelliJ-platform fork (2025.3 base = build 253), which matches this plugin's target platform (`platformVersion=2025.3`, `sinceBuild=253`).
- **LSP4IJ** is available on the OpenIDE/JetBrains marketplace and provides the DAP client surface for the IntelliJ/OpenIDE side.
- CLion's built-in DAP profile is available starting with **CLion 2025.3** (stdio); **TCP** transport follows in **2026.1+**.
