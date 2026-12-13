# Native cuda-gdb MI debugger (CUDA focus tree)

## Goal

The DAP path (`docs/dap/cuda-gdb-dap.md`, `src/main/resources/dap/cuda_gdb_dap_adapter.py`)
is the generic IDE transport: breakpoints, stack, scopes and variables via DAP. DAP has no
vocabulary for CUDA-specific state (devices, kernels, blocks, warps, lanes, focus), so this track
adds a second, native surface that drives `cuda-gdb --interpreter=mi2` directly and renders the CUDA
focus tree. The DAP adapter is not modified and remains the generic transport.

## What works

- `GPU CUDA Debug` tool window (`CudaFocusToolWindowFactory`) with a kernel → block → warp → lane
  tree, a focus switch action, and Step Into / Step Over / Continue / Interrupt / Terminate.
- The session resolves the selected `CUDA GDB` run configuration through `CudaGdbRunSpec`
  (local launch, local attach, and the plugin SSH shared-filesystem backend) and injects
  `--interpreter=mi2` after the cuda-gdb executable. Command construction is not duplicated.
- MI console output is parsed for the documented tables:
  `info cuda devices`, `info cuda kernels`, `info cuda blocks`, `info cuda warps`,
  `info cuda lanes`, `info cuda threads`, plus `cuda device sm warp lane block thread`
  (current focus) and `[Switching focus ...]` announcements.
- Focus switches use the documented cuda-gdb commands: `cuda kernel N`, `cuda block (x,y,z)`,
  `cuda thread (x,y,z)`, `cuda device D sm S warp W`, `cuda device D sm S warp W lane L`.
- After every stop (`*stopped`), the whole table set is refreshed. A rejected table becomes a
  warning in the status line instead of killing the session.
- Coalesced and per-thread (`set cuda coalescing off`) output are both accepted. Warps without
  `info cuda threads` rows fall back to `info cuda lanes`.

## Layout

| File | Responsibility |
| --- | --- |
| `CudaFocusModel.kt` | IDE-free device/kernel/block/warp/lane/thread records, `CudaFocusPath`, snapshot |
| `CudaMiText.kt` | GDB/MI record parser, C-string escape/decode, response collector |
| `CudaMiInfoParser.kt` | Pure parsers for the `info cuda ...` tables |
| `CudaFocusParser.kt` | Pure parser for current-focus output and switch announcements |
| `CudaFocusCommands.kt` | Focus command strings, MI wrappers, execution commands |
| `CudaMiLaunchPlanner.kt` | `--interpreter=mi2` injection for local argv and remote shell commands |
| `CudaMiCommandQueue.kt` | One-command-at-a-time MI queue |
| `CudaSnapshotAssembler.kt` | Merges the seven tables and derives the starred focus |
| `CudaMiSession.kt` | Session state machine over a `CudaMiChannel` |
| `CudaMiProcessChannel.kt` | Plain-pipe `cuda-gdb` process (MI is line oriented, no PTY) |
| `CudaMiSessionStarter.kt` | Resolves `CudaGdbRunSpec` into a launch plan |
| `CudaFocusTree.kt` | Pure tree builder (also covers the lane fallback) |
| `CudaFocusService.kt` | Project service: selected run configuration, session lifecycle, state |
| `CudaFocusPanel.kt` | Swing tree, toolbar and status line; renders snapshots only |

Everything except the panel, service and process channel is pure JVM code with no IDE fixture,
covered by `src/test/kotlin/com/gpudev/toolchain/debug/xdebugger/`.

## Usage

1. Create or select a `CUDA GDB` run configuration (launch or attach; local or plugin SSH).
2. Open **GPU CUDA Debug** in the bottom tool window and press **Start**.
3. Press **Continue** (first press runs the inferior), wait for a stop, then select a node and press
   **Set Focus**. Refresh happens automatically on every stop; **Refresh** re-reads the tables while
   stopped.
4. Step Into/Step Over drive the same MI process; the tree refreshes on the next stop.

## Deferred / not implemented

- **XDebugger `XDebugSession` integration.** This pass ships a working MI session and a dedicated
  tool-window UI; it does not register an `XDebugProcess`, `XDebuggerTree`, stack frames or
  breakpoint mapping. The debugger tab is the plugin tool window, not the XDebugger frames/variables
  tabs.
- **Values for the selected lane.** No `-var-create`/`-data-evaluate-expression` pipeline yet, so
  localized variables and registers for the focused lane are not shown. The existing DAP path
  remains the way to inspect values.
- **Breakpoints.** No CUDA breakpoint mapping in this surface; use the DAP/terminal path.
- **Source navigation from the tree.** Thread rows carry file/line, but clicking a lane does not open
  the source editor yet.
- **Manual QA on the NVIDIA host.** Runtime verification against a real 3× RTX 3060 host was not
  possible here (no cuda-gdb on the development machine). Everything below the process is unit
  tested with real-shaped output and a fake channel.
- **`runOnStart` preset.** If the run configuration has `-ex run`, the initial table refresh races
  the inferior; the first tables may arrive as warnings until the first stop. Prefer a
  configuration without `runOnStart` for focus-tree work.

## Manual QA script (NVIDIA host)

1. Run `cuda-gdb --interpreter=mi2 --args ./app` and confirm `~"..."` console records for
   `-interpreter-exec console "info cuda kernels"`.
2. Start the panel with a run configuration that uses `set cuda break_on_launch on`; verify three
   GPUs, kernels per device, blocks, warps and lanes match `info cuda ...` in a terminal.
3. Switch focus to a lane; verify `[Switching focus to CUDA kernel ..., lane ...]` and that
   `print threadIdx.x` (in the terminal) agrees.
4. Step over/into and confirm the tree refreshes after each stop and the tab survives a stop at a
   different kernel.
5. Attach to a running CUDA process by PID and repeat steps 2–4.
