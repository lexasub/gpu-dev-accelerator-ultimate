# cuda-gdb DAP path

## Goal

Provide one external `cuda-gdb (MI) -> DAP` adapter with one verified integration point:

- **OpenIDE / IntelliJ** via the **LSP4IJ** `debugAdapterServer` extension over **stdio**.

The adapter is the single owner of the MI-to-DAP translation. IDE-specific layers only configure how to launch/connect to it; they do not reimplement cuda-gdb protocol handling.

This is separate from the plugin's existing interactive local/remote cuda-gdb session (terminal/MI-driven Run tab). The DAP path is for IDE-native debugging UX (breakpoints, stack, variables, stepping) through a standard DAP client.

## Supported IDE and transport

- **LSP4IJ** (verified API: the installed 0.19.4.6 `debugAdapterServer` extension point with
  `id`/`name`/`factoryClass`). The server is registered in `META-INF/lsp4ij-dap.xml` as
  `gpudev.cuda-gdb-dap` / `CUDA-GDB (DAP)`.
- **Transport: stdio only.** The factory starts `python3 <adapter> --cuda-gdb <cuda-gdb>` and speaks
  DAP over its stdin/stdout. The adapter has no TCP listener/connector.
- **CLion built-in DAP run configuration: not supported or claimed.** A class scan of the installed
  CLion 2026.2.1 (`lib/` and `plugins/`) found `DapProgramRunner` only — no DAP run-configuration
  type. Without that type the adapter cannot be selected in CLion's run configuration UI. Do not
  document or configure a CLion DAP profile until a CLion build with a DAP configuration type is
  verified.

Example LSP4IJ launch parameters (put them in the run configuration's launch JSON):

```json
{
  "request": "launch",
  "program": "/path/to/build/my_cuda_app",
  "args": ["--flag"],
  "cwd": "/path/to/project",
  "env": {
    "CUDA_VISIBLE_DEVICES": "0"
  },
  "stopOnEntry": false
}
```

Example attach JSON:

```json
{
  "request": "attach",
  "pid": 12345
}
```

## OpenIDE / LSP4IJ usage (sketch)

OpenIDE is an IntelliJ-platform fork (2025.3 base = build 253). LSP4IJ is available on its marketplace and registers the DAP debug adapter server from this plugin.

Sketch (LSP4IJ Debug Adapter Server definition / settings):

- **Server name:** `CUDA-GDB (DAP)`
- **Command:** `python3 /path/to/cuda_gdb_dap_adapter.py --cuda-gdb /usr/local/cuda/bin/cuda-gdb`
- **Transport:** stdio (the only transport the adapter implements)
- **Launch/attach parameters:** passed as the DAP `launch`/`attach` request arguments (see schema below).

The LSP4IJ DAP client drives breakpoints/threads/stack/variables; the adapter translates them to cuda-gdb MI commands and MI/`*stopped` events back to DAP responses/events.

## Attaching to a running process (discovery)

Attach no longer requires a manually typed PID:

- **Run configuration** (`cuda-gdb`): choose *Attach to PID* and click **Select process…**. The picker
  lists CUDA processes first — PID, name, device memory and full command line — followed by the other
  processes on the host. Rows come from `nvidia-smi --query-compute-apps=pid,process_name,used_memory
  --format=csv,noheader` merged with `ps -eo pid,comm,args`. The search field matches PID, name and
  command line, *GPU processes only* narrows the list, and **Copy DAP Attach JSON** copies
  `{"pid":N}` for the DAP configuration below.
- **LSP4IJ DAP configuration**: put `{"pid":N}` in the attach configuration (or use
  `"processId"`); the picker's copy action produces exactly that object. CLion's built-in DAP
  client is not verified and is not claimed as a supported path.

Discovery starts processes, so it runs in a background task, never on the EDT. Local toolchains run
both commands locally; plugin SSH toolchains run the same read-only commands over BatchMode SSH. If
`nvidia-smi` is missing or fails, every process is listed together with a warning ("GPU ownership is
unknown"); if `ps` fails, the picker reports the host and the error instead of an empty list.

The adapter is not started for an unusable PID. A missing, zero or non-numeric `pid` throws before
`startServer`, with a message that names the field, shows an example and the `nvidia-smi` discovery
command. A PID that is syntactically valid is handed to cuda-gdb unchanged: only cuda-gdb can decide
whether the process is still alive and whether `ptrace` is permitted.

## Toolchains and remote hosts

The DAP plan is selected from the active toolchain profile:

| Toolchain kind | DAP path |
|---|---|
| Local | Adapter script from the temp directory, cuda-gdb from the toolchain/PATH. |
| Plugin SSH (shared filesystem) | Same commands over `ssh -T` (no remote PTY, see below); the adapter script, `program`, `cwd` and absolute program arguments are translated with the profile's path mapping, and an already host-resolved cuda-gdb path is kept as-is. |
| CLion default SSH | Refused (see below). |

Every path handed to a remote shell must resolve on both machines. A relative path or a bare command
name (`cuda-gdb`) is left to the remote shell; an absolute `program`/`cwd`/argument outside the
profile's mapping fails early for `program`/`cwd` and stays unchanged for ordinary program arguments.
`cuda-gdb` is resolved on the host first: an absolute path outside the local root is treated as a
remote tool path and is not re-mapped. In a remote plan a user-supplied `cudaGdbPath`/`miDebuggerPath`
is dropped so it cannot override the mapped `--cuda-gdb` argument. Attach only needs a PID, so it does
not map `program`/`cwd` — but the adapter script itself still comes from the shared tree.

The DAP stdio channel runs without a remote PTY (`ssh -T`): a PTY echoes the client's own DAP JSON
back on stdout and rewrites line endings. Interactive cuda-gdb terminal sessions keep using `-tt`;
gdb/MI itself does not need a tty.

### Shared-filesystem limitations

- Both machines must see the project at paths covered by the profile mapping (NFS/SMB or an
  identical mount). Local-only debug sessions do not need a mapping.
- The adapter script is extracted to `<project>/.gpudev/dap/cuda_gdb_dap_adapter.py` so it is visible
  on the remote mount. `.gpudev/` is git-ignored but writes into the project tree.
- An absolute program argument that falls outside the mapping is passed through unchanged, so the
  remote process resolves it on the remote host (or fails there); it is never silently rewritten to
  a local path.
- The CLion default SSH toolchain remains refused (next section).

### CLion SSH toolchain without a shared filesystem

**Decision: the CLion default SSH toolchain stays unsupported for the DAP path, explicitly.**

Reason: this path runs `cuda_gdb_dap_adapter.py`, which in turn spawns `cuda-gdb`; both must exist on
the machine that runs the debuggee, and the adapter must keep an interactive stdio session open for
the whole debug run. CLion's deployment API synchronizes project files only — it does not deploy
plugin resources (the extracted Python adapter), does not expose a plugin-owned pseudo-terminal, and
its path remapping cannot be expressed in the stdio adapter command. An upload-based implementation
would therefore appear to work during configuration and fail mid-session with an opaque error, which
is worse than an early refusal.

The refusal message (shared verbatim by the DAP factory and process discovery) says this and points to
the supported alternative: **Plugin SSH (shared filesystem)** with the project mounted at the same
absolute paths on both machines. Note that a plain *local* session remains fully supported.

Tests: `CudaGdbDapSupportTest` pins the refusal wording (CLion, deployment, adapter + cuda-gdb on the
remote host, Plugin SSH alternative, docs pointer), `CudaGdbProcessDiscoveryTest` proves the refusal
happens without contacting a host, `CudaGdbDapPathsTest` pins the shared-filesystem mapping shape for
the adapter script, cuda-gdb (`remoteTool`, identity and prefix maps), `program`, `cwd` and absolute
program arguments, `CudaGdbDapSshTest` pins the no-PTY (`-T`) stdio argv, and `PluginXmlFqnTest`
resolves every `com.gpudev.*` class in both `plugin.xml` and `lsp4ij-dap.xml`.

## Minimal launch/attach argument schema

The adapter reads exactly these camelCase keys from the DAP `launch`/`attach` arguments:

| Field | Type | launch | attach | Meaning |
|---|---|---:|---:|---|
| `program` | string | req | no | Absolute path to the CUDA executable to debug. |
| `args` | string[] | opt | no | Program arguments. On the shared-FS plan only absolute path-like values are mapped. |
| `cwd` | string | opt | no | Working directory for the inferior. |
| `workingDirectory` | string | opt | no | Alias for `cwd`; used only when `cwd` is absent. |
| `setupCommands` | string[] \| {text}[] | opt | no | gdb console commands executed after the program is loaded and before `run`. |
| `env` | object (string->string) | opt | no | Environment variables for the inferior. |
| `stopOnEntry` | boolean | opt | no | Stop at entry/main before user continues (default: false). |
| `pid` | number | no | req | Process ID to attach to. |
| `processId` | number | no | req | DAP-standard alias for `pid`; either one is accepted. |
| `cudaGdbPath` | string | opt | opt | Path to cuda-gdb; defaults to `cuda-gdb` on `PATH`. Ignored in shared-FS remote plans. |
| `miDebuggerPath` | string | opt | opt | Alias for `cudaGdbPath`; takes precedence when both are set. Ignored in shared-FS remote plans. |
| `exceptionFilters` | string[] \| string | opt | opt | Default exception filters (see below) applied at launch; `setExceptionBreakpoints` overrides them. |

Notes:
- `launch` requires `program`; `attach` requires `pid`/`processId` > 0.
- In LSP4IJ, `program` and `cwd` may also come from the run configuration's file/working-directory
  fields. A `program`/`cwd` key in the launch JSON wins over those fields.
- `setupCommands` entries are sent to gdb as console commands (plain strings or objects with a
  `text` field). Unknown keys are ignored by the adapter.
- `exceptionFilters` accepts the filter ids below (comma/space separated string or array). Users who
  cannot configure exception filters in the IDE UI can put them in the DAP launch configuration JSON.

## Capabilities advertised

`initialize` reports only what the adapter implements:

| Capability | Value | Notes |
|---|---|---|
| `supportsConfigurationDoneRequest` | true | Launch/attach starts here. |
| `supportsFunctionBreakpoints` | true | Also supports `condition`/`hitCondition`/`logMessage`. |
| `supportsConditionalBreakpoints` | true | Maps DAP `condition` to `-break-condition`. |
| `supportsHitConditionalBreakpoints` | true | Numeric `hitCondition` maps to `-break-after id N-1`. |
| `supportsLogPoints` | true | DAP `logMessage` maps to `-break-commands` (`silent`/`output`/`printf`/`continue`). |
| `supportsTerminateRequest` | true | `terminate` and `disconnect` stop cuda-gdb. |
| `supportsEvaluateForHovers` | true | `evaluate` also returns `variablesReference` for aggregates. |
| `supportsSetVariable` | true | `setVariable` maps to `-var-assign`. |
| `supportsReadMemoryRequest` | true | `readMemory` maps to `-data-read-memory-bytes`. |
| `supportsDisassembleRequest` | true | `disassemble` maps to `-data-disassemble`. |
| `supportsExceptionFilterOptions` | true | `filterOptions[].filterId` accepted (conditions ignored). |
| `supportsExceptionInfoRequest` | true | Returns the last exception stop details. |
| `exceptionBreakpointFilters` | 5 filters | `cuda`, `cuda-memory`, `cuda-api`, `host-signals`, `cpp-throw`. |

## Breakpoints

`setBreakpoints` / `setFunctionBreakpoints` map each DAP breakpoint to `-break-insert -f` and then:

- `condition` → `-break-condition <id> (<expr>)`. A condition rejected by gdb leaves the breakpoint
  inserted but reports `verified=false` with the gdb message.
- `hitCondition` (numeric) → `-break-after <id> <N-1>`: gdb ignores the first N-1 crossings, then stops
  on every later crossing (gdb hit-count semantics, not "only the Nth"). Non-numeric hit conditions are
  rejected with a message.
- `logMessage` → `-break-commands <id> "silent" ... "continue"`. Literal text is emitted with `printf`
  (`%`, `"` and `\` escaped); each `{expr}` is emitted with gdb's `output (expr)`, which works for any
  type. One trailing newline is added. Log points never stop the target.
- `verified` is returned per breakpoint. Breakpoints requested before the executable is loaded are
  pending; once `configurationDone` loads symbols the adapter emits a DAP `breakpoint` event
  (`reason: "changed"`) with the resolved state.
- Breakpoints may also arrive **before** `launch`/`attach`. Those requests are kept by the adapter and
  inserted when gdb starts, so a client that restores breakpoints before starting the session gets
  them on the first run. When gdb exits its breakpoint ids are dropped and the same requests are
  replayed on the next launch in the same adapter process.

## Variables, memory and disassembly

- `scopes` exposes `Locals` and `Registers`; both are backed by a handle table
  (`variablesReference` → frame/varobj/expression descriptor).
- Locals are listed with `-stack-list-variables --simple-values`. Aggregates grow lazily: expanding a
  struct/pointer creates `-var-create - @ <expr>`, then `-var-list-children --all-values`.
  `hasVariables`/`variablesReference` is derived from the MI `numchild` and the type (`struct`, pointer,
  array, `std::...`). `start`/`count` paging is forwarded to `-var-list-children` when MI supports it.
- `variables` on a varobj handle forwards paging as `FROM TO`; the frame-locals list is sliced locally.
- `setVariable` resolves the child varobj recorded by the previous `variables` response and calls
  `-var-assign <varobj> <value>`; it returns the new value/type.
- All varobj handles are dropped when the target resumes (continue/step/pause), because gdb
  invalidates them; clients must re-request `scopes` after each stop. On `disconnect`/`terminate` the
  adapter deletes every live varobj.
- `readMemory` resolves `memoryReference` (hex, decimal or an expression such as `&p`/`$pc`), adds
  `offset`, reads `count` bytes (default 32, capped at 64 KiB) with `-data-read-memory-bytes` and
  returns base64 `data` plus `unreadableBytes` when the target cannot supply everything.
- `disassemble` resolves the address, requests a generous window with `-data-disassemble`, and slices
  `instructionOffset`/`instructionCount` instructions (cap 1000). `resolveSymbols` selects mixed mode
  (source + asm) and falls back to asm-only when mixed mode fails. Instructions carry `address`,
  `instruction`, `symbol`, and `location` when source is known.

## Exception breakpoints

| Filter | Mapping |
|---|---|
| `cuda` | `set cuda api_failures stop`; device faults surface as `*stopped,signal-name="CUDA_EXCEPTION_*"` or console text `CUDA Exception: ...`. |
| `cuda-memory` | `set cuda memcheck on` + `set cuda api_failures stop`. |
| `cuda-api` | `set cuda api_failures stop`. |
| `host-signals` | `handle SIGSEGV SIGABRT SIGFPE SIGILL SIGBUS stop print`. |
| `cpp-throw` | `-catch-throw` (catchpoint deleted when the filter is removed). |

When a stop matches, the adapter sends `stopped` with `reason: "exception"`, a descriptive
`description` (e.g. `CUDA exception: out of range address (CUDA_EXCEPTION_12_OUT_OF_RANGE_ADDRESS)`) and
`exceptionInfo` answers with `exceptionId`, `description` and `breakMode: "always"`. CUDA-specific
settings are only sent when the debugger path looks like cuda-gdb, so plain `gdb` can be used for
testing. Filter `condition`s in `filterOptions` are not supported (gdb catchpoints have no per-filter
condition here) and are ignored.

## Robustness and self-test

- Unknown request names, malformed JSON frames, missing/typed-wrong arguments and rejected MI commands
  return a DAP error response; the request loop keeps running.
- `python3 cuda_gdb_dap_adapter.py --self-test` runs stdlib-only checks for log-point command
  construction, filter aliases, address parsing, the variablesReference handle table, CUDA/host
  exception classification and disassembly parsing (no cuda-gdb required).

## Known limitations

- Numeric `hitCondition` follows gdb `-break-after` semantics (stop on every hit after the Nth); there
  is no per-breakpoint hit counter.
- Log-point expressions are rendered by gdb (`output`), not formatted with `printf` conversions.
- Exception filter `condition`s are ignored; CUDA exception detection depends on cuda-gdb emitting
  `CUDA_EXCEPTION_*` signal names or a `CUDA Exception:` console line.
- `exceptionInfo` only describes the most recent exception stop.
- After resume all `variablesReference` values are stale; clients must request `scopes` again.
- `readMemory` on device memory depends on cuda-gdb's current CUDA focus; unsupported reads return a
  clean DAP error.
- `disassemble` assumes at most 16-byte instructions when sizing its window; SASS output depends on the
  cuda-gdb build. Address resolution failures return a clean DAP error.
- The plugin's launch-configuration model (`CudaGdbDapLaunchConfig`) does not expose exception filters
  in the IDE UI yet; set `exceptionFilters` in the DAP launch JSON or rely on
  `setExceptionBreakpoints`.

## CUDA-specific UI scope

CUDA-specific debugger UI — **warps, lanes, kernel focus / current CUDA focus** — is delivered by the plugin's own **GPU CUDA Debug** tool window, which drives a separate `cuda-gdb --interpreter=mi2` session (see `docs/debug-xdebugger.md`). It is not modeled as generic DAP UI: the DAP adapter provides standard debugger semantics (breakpoints, threads, stack frames, variables, evaluate, stepping), while the native MI tree adds stack frames, expandable variables and CUDA focus/warp/lane data. The two paths are independent and can run side by side.

## Platform / availability notes

- **OpenIDE** is an IntelliJ-platform fork (2025.3 base = build 253), which matches this plugin's target platform (`platformVersion=2025.3`, `sinceBuild=253`).
- **LSP4IJ** is available on the OpenIDE/JetBrains marketplace and provides the DAP client surface for the IntelliJ/OpenIDE side. This plugin registers its server through the LSP4IJ `debugAdapterServer` extension point and talks to the adapter over stdio.
- **CLion's built-in DAP run configuration is not verified and not claimed.** The installed CLion 2026.2.1 was scanned (`lib/`, `plugins/`) and has no DAP run-configuration type, and the adapter implements no TCP transport. Do not document a CLion DAP profile until both the configuration type and a transport are confirmed against a concrete build.
