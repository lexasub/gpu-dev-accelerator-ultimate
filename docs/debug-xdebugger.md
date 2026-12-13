# Native cuda-gdb MI debugger (CUDA focus tree)

## Goal

The DAP path (`docs/dap/cuda-gdb-dap.md`, `src/main/resources/dap/cuda_gdb_dap_adapter.py`)
is the generic IDE transport: breakpoints, stack, scopes and variables via DAP. DAP has no
vocabulary for CUDA-specific state (devices, kernels, blocks, warps, lanes, focus), so this track
adds a second, native surface that drives `cuda-gdb --interpreter=mi2` directly and renders the CUDA
focus tree. The DAP adapter remains the generic transport; both are exercised against real cuda-gdb
12.9 in `docs/qa/cuda-gdb-real-2026-12-13.md`.

## What works

- `GPU CUDA Debug` tool window (`CudaFocusToolWindowFactory`) with a kernel → block → warp → lane
  tree, a focus switch action, and Step Into / Step Over / Continue / Interrupt / Terminate.
- The session resolves the selected `CUDA GDB` run configuration through `CudaGdbRunSpec`
  (local launch, local attach, and the plugin SSH shared-filesystem backend) and injects
  `--interpreter=mi2` after the cuda-gdb executable. Command construction is not duplicated.
- MI console output is parsed for the tables cuda-gdb 12.9 actually prints:
  `info cuda devices`, `info cuda kernels`, `info cuda blocks`, `info cuda warps`,
  `info cuda lanes`, `info cuda threads`, plus `cuda device sm warp lane block thread`
  (current focus) and `[Switching focus ...]` announcements. There is no `info cuda focus`
  command in cuda-gdb; the `cuda ...` form is the focus query.
- Kernel names and arguments are split from the real `Invocation` column
  (`probeKernel(,args=[{name="out",value="0x..."}])`), and the warp parser tolerates the
  `First Active ThreadIdx` column added in 12.9.
- After every stop (`*stopped`) the whole table set is refreshed. The structured
  `CudaFocus={device=…,sm=…,warp=…,lane=…,kernel=…,blockIdx=…,threadIdx=…}` field is applied first,
  so focus is correct even when no displayed row carries a `*` marker. A rejected table becomes a
  warning in the status line instead of killing the session.
- Stack frames and frame variables are shown under the selected frame. Device-side types are
  normalized across address spaces (`@local`, `@generic`, `@register`, `@parameter`) and cv-qualifiers,
  so structs and pointers are expandable. gdb's synthetic `public` node is auto-expanded and flattened to the real
  members.
- Coalesced and per-thread (`set cuda coalescing off`) output are both accepted. Warps without
  `info cuda threads` rows fall back to `info cuda lanes`.

## Layout

| File | Responsibility |
| --- | --- |
| `CudaFocusModel.kt` | IDE-free device/kernel/block/warp/lane/thread records, `CudaFocusPath`, snapshot |
| `CudaMiText.kt` | GDB/MI record parser, C-string escape/decode, response collector |
| `CudaMiInfoParser.kt` | Pure parsers for the `info cuda ...` tables |
| `CudaFocusParser.kt` | Pure parser for current-focus output, switch announcements and `CudaFocus=` stop field |
| `CudaFocusCommands.kt` | Focus command strings, MI wrappers, execution commands |
| `CudaMiLaunchPlanner.kt` | `--interpreter=mi2` injection for local argv and remote shell commands |
| `CudaMiCommandQueue.kt` | One-command-at-a-time MI queue |
| `CudaSnapshotAssembler.kt` | Merges the tables, the structured stop focus and frame variables |
| `CudaMiSession.kt` | Session state machine over a `CudaMiChannel` |
| `CudaMiProcessChannel.kt` | Plain-pipe `cuda-gdb` process (MI is line oriented, no PTY) |
| `CudaMiSessionStarter.kt` | Resolves `CudaGdbRunSpec` into a launch plan |
| `CudaFocusTree.kt` | Pure tree builder (also covers the lane fallback) |
| `CudaFocusService.kt` | Project service: configuration list/selection, session lifecycle, state |
| `CudaFocusConfigurationBar.kt` | "Configuration:" row: combo, New… (Run Manager) and Edit… |
| `CudaFocusPanel.kt` | Swing tree, toolbar and status line; renders snapshots only |

Everything except the panel, service and process channel is pure JVM code with no IDE fixture,
covered by `src/test/kotlin/com/gpudev/toolchain/debug/xdebugger/`.

## Usage

1. Open **GPU CUDA Debug** (bottom tool window). Its **Configuration:** row lists every `CUDA GDB`
   run configuration in the project.
2. If the list is empty, or you want another configuration, click **New…**. This opens
   **Run | Edit Configurations** on a fresh `CUDA GDB` configuration; the same dialog is reachable
   from **Run | Edit Configurations… → + → CUDA GDB**. Choose **Launch** (executable, arguments,
   working directory) or **Attach** (PID), set the cuda-gdb path if it is not on `PATH`, and press
   **OK**.
3. Pick the configuration in the combo. The panel also makes it the Run Manager selection, so the
   standard Run menu agrees. Press **Start**. If no configuration exists, **Start** offers the same
   creation dialog instead of silently doing nothing.
4. Press **Continue** (first press runs the inferior), wait for a stop, then select a node and press
   **Set Focus**. Refresh happens automatically on every stop; **Refresh** re-reads the tables while
   stopped.
5. Step Into/Step Over drive the same MI process; the tree refreshes on the next stop.

## Deferred / not implemented

- **XDebugger `XDebugSession` integration.** This pass ships a working MI session and a dedicated
  tool-window UI; it does not register an `XDebugProcess`/`XDebuggerTree` in the platform debug tabs,
  nor breakpoint mapping there. The debugger tab is the plugin tool window, not the XDebugger
  frames/variables tabs.
- **Registers and lane-local views.** Frame variables are expandable; a dedicated per-lane register
  or lane-local view is not built. DAP `Registers` remains available on the generic path.
- **Breakpoints.** No CUDA breakpoint mapping in this surface; use the DAP/terminal path.
- **Source navigation from the tree.** Thread rows carry file/line, but clicking a lane does not open
  the source editor yet.
- **`local`-memory aggregate reads.** cuda-gdb's varobj occasionally returns empty member values for
  an `@local` struct; `-data-evaluate-expression` on the aggregate still works, and the DAP
  `evaluate` request is unaffected. This is a cuda-gdb limitation.
- **`runOnStart` preset.** If the run configuration has `-ex run`, the initial table refresh races
  the inferior; the first tables may arrive as warnings until the first stop. Prefer a
  configuration without `runOnStart` for focus-tree work.

## Real-host verification

Verified on 2026-12-13 against `/opt/cuda/bin/cuda-gdb` 12.9, nvcc 12.9.86 and an RTX 3060
(sm_86, 3 devices). The captured MI transcript, the DAP request matrix and the exact commands are in
`docs/qa/cuda-gdb-real-2026-12-13.md`. Covered: `-stack-list-frames`,
`-stack-list-variables --simple-values`, `-var-create - @ "<expr>"`,
`-var-list-children --all-values`, all six `info cuda ...` tables, focus query/switch, device and host
memory reads, SASS disassembly, conditional breakpoints and a `CUDA_EXCEPTION_14` fault.

Still manual: the OpenIDE 2025.3 + LSP4IJ and CLion GUI matrices (`azx`).
