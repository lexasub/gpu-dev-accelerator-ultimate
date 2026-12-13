# cuda-gdb 12.9 real-output QA — native MI tree + DAP adapter, 2026-12-13

Issues: `gpu-dev-accelerator-ultimate-hgo` (native MI/XDebugger focus tree),
`gpu-dev-accelerator-ultimate-azx` (DAP path QA).
This record replaces the earlier "manual only / never run against real cuda-gdb" caveats with
evidence from an actual GPU host. Source changes caused by the real output are listed at the end.

## Environment

| Item | Value |
|---|---|
| Host | `ssh root@192.168.2.109`, Linux `archlinux 6.18.59-1-lts` x86_64 |
| GPU | NVIDIA GeForce RTX 3060, compute capability 8.6, 3 devices visible (`info cuda devices`) |
| cuda-gdb | `/opt/cuda/bin/cuda-gdb` → `cuda-gdb-minimal`; **NVIDIA (R) cuda-gdb 12.9**, build 2025 |
| nvcc | `/opt/cuda/bin/nvcc`, **Cuda compilation tools release 12.9, V12.9.86** |
| `command -v cuda-gdb` | empty (not on `PATH`); absolute path used everywhere |
| Scratch dir | `/tmp/gpudev-qa-main` on the host (never inside the user's project) |
| Repo | `/mnt/nfs/src/external_git/gpu-dev-accelerator-ultimate` |

The host exposes three RTX 3060s; the focused device is device 0 (`*` in `info cuda devices`).

## Test program

`/tmp/gpudev-qa-main/mi_probe.cu` — one kernel with 4 blocks × 8 threads, a `struct Point` local, a
pointer local (`alias`), and a second kernel that writes through a null pointer for the exception
checks. Compiled with:

```
$ /opt/cuda/bin/nvcc -g -G -lineinfo -arch=sm_86 -o mi_probe mi_probe.cu
nvcc warning : '--device-debug (-G)' overrides '--generate-line-info (-lineinfo)'
ptxas warning : Conflicting options --device-debug and --generate-line-info specified, ignoring '--generate-line-info' option
```

`-G` alone is sufficient here; cuda-gdb still resolves source lines, device variables and SASS.

## Part 1 — native MI tree

Driver: a token-synchronised MI client (`mi_driver2.py`) that starts
`/opt/cuda/bin/cuda-gdb --interpreter=mi2 --quiet -nx ./mi_probe`, sets pagination/confirm off,
inserts `main` and `probeKernel` breakpoints, runs to the device breakpoint, then issues the commands
below. Full verbatim transcript: `mi2.txt` (243 lines).

### Captured commands

```
-gdb-set pagination off
-gdb-set confirm off
-break-insert main
-exec-run
-stack-list-frames
-stack-list-variables --simple-values
-break-insert probeKernel
-exec-continue
-stack-list-frames
-stack-list-variables --simple-values
-data-evaluate-expression local
-data-evaluate-expression local.x
-data-evaluate-expression alias
-var-create - @ "local"
-var-create - @ "alias"
-var-list-children --all-values var2
-var-list-children --all-values var2.public
-interpreter-exec console "ptype local"
-interpreter-exec console "ptype alias"
-interpreter-exec console "info cuda kernels"
-interpreter-exec console "info cuda blocks"
-interpreter-exec console "info cuda warps"
-interpreter-exec console "info cuda lanes"
-interpreter-exec console "info cuda threads"
-interpreter-exec console "info cuda focus"
-interpreter-exec console "info cuda devices"
-interpreter-exec console "help info cuda"
-interpreter-exec console "cuda thread (0,0,0)"
-data-list-register-names
-data-list-register-values x 0 1 2
-interpreter-exec console "disassemble $pc, $pc+32"
-interpreter-exec console "x/4xb 0x7fffd1400000"
```

### Verbatim output that changed the parsers

Device stop carries structured focus (previously ignored):

```
*stopped,CudaFocus={device="0",sm="0",warp="0",lane="0",kernel="0",grid="1",blockIdx="(0,0,0)",threadIdx="(0,0,0)"},reason="breakpoint-hit",disp="keep",bkptno="2",locno="2",frame={addr="0x00007fffd527d290",func="probeKernel",args=[{name="out",value="0x7fffd1400000"},{name="points",value="0x7fffd1400200"},{name="n",value="32"}],file="mi_probe.cu",fullname="/tmp/gpudev-qa-main/mi_probe.cu",line="13",arch="m68k"},thread-id="1",stopped-threads="all",core="64"
```

Device variables carry address-space qualifiers and no `numchild`:

```
^done,variables=[{name="local",type="@local Point"},{name="alias",type="@generic Point * @local",value="0x0 <faultKernel(int*)>"},{name="tid",type="@register int",value="<optimized out>"},{name="out",arg="1",type="@generic int * @parameter",value="0x7fffd1400000"},{name="points",arg="1",type="@generic Point * @parameter",value="0x7fffd1400200"},{name="n",arg="1",type="@parameter int",value="32"}]
```

`-var-create` works with the `- @ "expr"` locals form, and gdb inserts a synthetic `public` node:

```
15^done,name="var1",numchild="1",value="{...}",type="@local Point",has_more="0"
16^done,name="var2",numchild="1",value="0x0 <faultKernel(int*)>",type="@generic Point * @local",has_more="0"
17^done,numchild="1",children=[child={name="var2.public",exp="public",numchild="3",value=""}],has_more="0"
18^done,numchild="3",children=[child={name="var2.public.x",exp="x",numchild="0",value="",type="@generic int"},child={name="var2.public.y",exp="y",numchild="0",value="",type="@generic int"},child={name="var2.public.w",exp="w",numchild="0",value="",type="@generic float"}],has_more="0"
```

`info cuda kernels` — the `Invocation` column embeds an MI argument list:

```
  Kernel Parent Dev Grid Status   SMs Mask GridDim BlockDim Invocation
*      0      -   0    1 Active 0x00000055 (4,1,1)  (8,1,1) probeKernel(,args=[{name="out",value="0x7fffd1400000"},{name="points",value="0x7fffd1400200"},{name="n",value="32"}])
```

`info cuda warps` — trailing `First Active ThreadIdx` column (12.9):

```
  Wp Active Lanes Mask Divergent Lanes Mask          Active PC Kernel BlockIdx First Active ThreadIdx
Device 0 SM 0
*  0        0x000000ff           0x00000000 0x00007fffd527d290      0  (0,0,0)                (0,0,0)
```

The other tables match the existing parsers:

```
  BlockIdx To BlockIdx Count   State
Kernel 0
*  (0,0,0)     (3,0,0)     4 running

  Ln  State         PC         ThreadIdx Exception
Device 0 SM 0 Warp 0
*  0 active 0x00007fffd527d290   (0,0,0)    None

  BlockIdx ThreadIdx To BlockIdx To ThreadIdx Count                 PC    Filename  Line
Kernel 0
*  (0,0,0)   (0,0,0)     (3,0,0)      (7,0,0)    32 0x00007fffd527d290 mi_probe.cu    13

  Dev PCI Bus/Dev ID                    Name Description SM Type SMs Warps/SM Lanes/Warp Max Regs/Lane Active SMs Mask
*   0        03:00.0 NVIDIA GeForce RTX 3060     GA106-A   sm_86  28       48         32           255      0x00000055
    1        83:00.0 NVIDIA GeForce RTX 3060     GA106-A   sm_86  28       48         32           255      0x00000000
    2        84:00.0 NVIDIA GeForce RTX 3060     GA106-A   sm_86  28       48         32           255      0x00000000
```

Focus: the console command used by `CudaInfoKind.FOCUS` works and returns parseable text; the
`info cuda focus` spelling does **not** exist:

```
-interpreter-exec console "cuda device sm warp lane block thread"
~"block (0,0,0), thread (0,0,0), device 0, sm 0, warp 0, lane 0\n"
^done

-interpreter-exec console "info cuda focus"
&"Unrecognized option: 'focus'.\n"
27^error,msg="Unrecognized option: 'focus'."

-interpreter-exec console "cuda block (1,0,0)"
~"[Switching focus to CUDA kernel 0, grid 1, block (1,0,0), thread (0,0,0), device 0, sm 2, warp 0, lane 0]\n"
^done
```

`help info cuda` lists `devices, sms, warps, barriers, lanes, kernels, contexts, blocks, threads,
launch trace, launch children, managed, line` — no `focus`.

### Parsers versus real output

`PASS` = already correct; `FIXED` = changed in this pass.

| Area | Real shape | Before | Result |
|---|---|---|---|
| devices | 3 rows, `GA106-A sm_86 28 48 32 255 ...` | parsed | PASS |
| blocks | coalesced `(0,0,0) (3,0,0) 4 running` | parsed | PASS |
| lanes | `0 active 0x… (0,0,0) None` | parsed | PASS |
| threads | coalesced `(x,y,z)×4 count pc file line` | parsed | PASS |
| focus text | `block (…), thread (…), device 0, …` | parsed | PASS |
| focus switch | `[Switching focus to CUDA kernel 0, …]` | parsed | PASS |
| kernels | `probeKernel(,args=[{name=…,value=…}])` | name included the whole invocation, `args` empty | **FIXED** |
| warps | trailing `First Active ThreadIdx` column | regex anchored after `BlockIdx`, zero warps | **FIXED** |
| variables | `@local Point`, `@generic Point * @local`, `@parameter int` | qualifier tokens hid pointers/structs, nothing expandable | **FIXED** |
| stop focus | `CudaFocus={device=…,blockIdx=…}` | ignored; only starred rows | **FIXED** |
| `-var-list-children` | single synthetic `public` child, empty `type`/`value` | surfaced as an extra blank node | **FIXED** (flattened) |

Regression coverage: `CudaRealOutputRegressionTest` (8 tests, verbatim snippets above) plus a
session test for the structured stop focus and the access-specifier flatten.

## Part 2 — DAP adapter against real cuda-gdb

Adapter launched as `python3 adapter.py --cuda-gdb /opt/cuda/bin/cuda-gdb` and driven over stdio by
`dap_probe.py` (initialize → launch `stopOnEntry` → setBreakpoints [plain + `tid == 3`] →
setExceptionBreakpoints [`cuda-memory`] → configurationDone → threads/stackTrace/scopes/variables →
evaluate → readMemory → disassemble → continue → fault → exceptionInfo → disconnect).

Result: **36 checks, 0 failed**, adapter exit `rc=0`, full log `dap3.txt`.

| Request | Result |
|---|---|
| initialize | PASS — 5 exception filters advertised |
| launch / configurationDone | PASS — temp `main` breakpoint with `stopOnEntry` |
| setBreakpoints plain + conditional | PASS — both verified (`breakpoint` `reason=changed` events) |
| threads | PASS — host + `cuda00001400006` + `cuda-EvtHandlr` |
| stackTrace at main | PASS — `main` at `mi_probe.cu:34` |
| scopes / variables at main | PASS — `argc, argv, n, dOut, dPoints, hOut` |
| readMemory `&hOut` (host) | PASS — `address=0x00007fffffffe9a0`, 16 bytes |
| continue → kernel stop | PASS — device frame `probeKernel` at `mi_probe.cu:19` |
| variables in kernel | PASS — `local, alias, tid, out, points, n`; `tid=3` |
| expand struct `local` | PASS — `x=3, y=6, w=1.5` (access node flattened) |
| expand pointer `points` | PASS — `x=0, y=0, w=0` |
| evaluate `tid` / `local.x` / hover `local` | PASS — `3` / `3` / `{...}` |
| readMemory device `points` | PASS — `address=0x7fffd1400200`, 16 bytes |
| disassemble around `$pc` | PASS — SASS (`ISETP.LT.AND`, `PLOP3.LUT`, `@P0 BRA`, …) |
| continue with `cuda-memory` filter | PASS — stop `reason=exception` |
| exceptionInfo | PASS — `CUDA_EXCEPTION_14`, `CUDA exception: warp illegal address (CUDA_EXCEPTION_14)` |
| disconnect | PASS — adapter exits |

Conditional breakpoint proof (separate run `dap_cond.py`, only `tid == 5` set):

```
initialize True
launch True
setBreakpoints True
configurationDone True
main stop breakpoint
kernel stop {"reason": "breakpoint", "threadId": 1, "allThreadsStopped": true, "hitBreakpointIds": [1], ...}
frame {"id": 65536, "name": "probeKernel", "source": {"path": "/tmp/gpudev-qa-main/mi_probe.cu", "name": "mi_probe.cu"}, "line": 19, "column": 0}
tid {"result": "5", "type": "@register int", "variablesReference": 0}
```

The real fault stop (same shape the adapter now classifies):

```
~"1 \"mi_probe\" received signal CUDA_EXCEPTION_14, Warp Illegal Address.\n"
*stopped,exception_name="Warp Illegal Address",pc="0x7fffd527e9b0",function="faultKernel(int*)",filename="mi_probe.cu",line="30",reason="signal-received",signal-name="CUDA_EXCEPTION_14",signal-meaning="Warp Illegal Address",CudaFocus={device="0",sm="0",warp="1",lane="0",kernel="0",grid="2",blockIdx="(0,0,0)",threadIdx="(0,0,0)"},frame={addr="0x7fffd527e9d0",func="faultKernel",args=[{name="out",value="0x7fffd1400000"}],file="mi_probe.cu",fullname="/tmp/gpudev-qa-main/mi_probe.cu",line="31",arch="m68k"},thread-id="1",stopped-threads="all",core="38"
```

### Adapter defects fixed (real-output only)

1. **`-thread-select` destroyed the CUDA focus.** On a device stop cuda-gdb reports
   `thread-id="1"` while `-stack-list-frames` (without a selection) returns the device frame; sending
   `-thread-select 1` — even for the already-current thread — switches to `libcuda` frames, makes
   every local vanish and disassembles x86 host code. The adapter now tracks the current thread and
   only selects on a real change (`_ensure_thread`, used by `stackTrace`, `_select_frame`,
   `evaluate`). Before the fix the probe returned 5 × `??` frames, empty variables and x86
   disassembly instead of `probeKernel`.
2. **Device types were not expandable.** `_has_children` used the raw type, so `@local Point` and
   `@generic Point * @local` never produced a `variablesReference`. Address-space tokens are now
   stripped, and a capitalised bare type (`Point`) counts as an aggregate. DAP now returns
   `variablesReference` for `local`, `alias`, `out`, `points` and expands them.
3. **Real CUDA exception shape was not recognised.** cuda-gdb 12.9 stops with
   `signal-name="CUDA_EXCEPTION_14"` and `signal-meaning="Warp Illegal Address"`; the classifier only
   matched `CUDA_EXCEPTION_<n>_<SLUG>`, so a real fault arrived as a plain `signal` stop and
   `exceptionInfo` failed. Both forms are accepted now, and the console text is captured from
   `CUDA_EXCEPTION_`.
4. **Synthetic `public` node and blank aggregate values.** `-var-list-children` returns one
   `public` child with empty `type`/`value`; the adapter now flattens it to the real members and
   shows `{...}` for an expandable value that MI leaves blank.

`--self-test` grew from 33 to **44** checks (all pass): address-space and cv-qualifier stripping,
qualified device types, user-defined type heuristic, real CUDA signal mapping, thread-selection guard.

## Part 3 — remote transport (`ssh -T`) and remote profilers

Same host, but the adapter is driven **remotely**: the DAP JSON travels over `ssh -T` without a PTY,
which is the shape the plugin uses for a Plugin SSH (shared filesystem) plan.

| Item | Value |
|---|---|
| Adapter command | `ssh -T root@192.168.2.109 python3 /tmp/gpudev-remote/cuda_gdb_dap_adapter.py --cuda-gdb /opt/cuda/bin/cuda-gdb` |
| Debuggee | `/tmp/gpudev-remote/vec.cu`, `nvcc -g -G -O0`, kernel `add` over `1 << 20` elements |
| Profilers | `/usr/bin/ncu` 2026.3.1, `/usr/bin/nsys` 2026.3.2 (not in `/opt/cuda/bin`) |
| Shared mount | **none** between the workstation and the host; all paths are host-absolute |

The host does not see `/mnt/nfs`, so this proves the remote *transport and tool invocation*, not the
plugin's path-mapping arithmetic (that stays covered by `CudaGdbDapPathsTest`).

### DAP over `ssh -T`

Probe A (breakpoints before launch):

| Check | Result |
|---|---|
| `initialize` → `initialized` | ok |
| `setBreakpoints` on `vec.cu:4` **before** `launch` | ok, `verified=false` (no gdb yet, expected) |
| `launch` → `stopped` | `reason=breakpoint`, `hitBreakpointIds=[1]` |
| `stackTrace` | frame `add`, `vec.cu:4` |
| `scopes` + `variables` | `i=0`, `a=0x7fffca000000`, `b=0x7fffca400000`, `c=0x7fffca800000`, `n=1048576` |
| `setBreakpoints` with an empty list, `continue` | `exited` `exitCode=0` |
| `disconnect` | response ok, adapter exits `0`, no `BrokenPipeError` |

Probe B (`stopOnEntry: true`): stops at `main`, then `continue` stops at the device breakpoint in
`add` — both paths end with a clean exit.

### Bug found and fixed by this pass

Breakpoints sent **before** `launch`/`attach` were silently dropped: `req_launch` assigned
`self._launch_args = args`, replacing the dict that held the stashed `_pending_bps`. The client got
`verified=false` and no breakpoint was ever inserted, so a device breakpoint never hit. The stash
now lives in its own `_pending_bps` attribute, `_reapply_breakpoints()` reads it without arguments,
and gdb-side ids are cleared on gdb exit so a relaunch replays the requests. Self-test grew from 44
to 47 checks (`breakpoints: request before gdb is kept`, `… replayed once gdb exists`,
`… replay does not duplicate`).

### Remote profiler argv

Both commands are the plugin's exact argv shape, run on the host:

```
/usr/bin/ncu --set basic --target-processes all \
    --export /tmp/gpudev-remote/run-ncu/profile.ncu-rep --force-overwrite /tmp/gpudev-remote/vec
# → Report: /tmp/gpudev-remote/run-ncu/profile.ncu-rep (94,690 bytes, 9 passes, kernel add)

/usr/bin/nsys profile --trace=cuda --force-overwrite=true \
    -o /tmp/gpudev-remote/run-nsys/profile /tmp/gpudev-remote/vec
# → /tmp/gpudev-remote/run-nsys/profile.nsys-rep (191,564 bytes)
```

Not covered here: the IDE GUI itself (tool window driven through a real SSH profile), CLion
deployment transfers, and live streaming for remote runs — remote output is still captured and
printed when the process finishes.

## Validation

```
GRADLE_USER_HOME=/home/su/.gradle ./gradlew \
  --project-cache-dir /tmp/opencode/gradle-project-cache \
  -PlocalPlatformPath=/opt/openIDE-253.28294.334.8 \
  -PlocalLsp4ijPath=/opt/openIDE-Pro-253.28294.334.1022/plugins/lsp4ij \
  compileKotlin compileTestKotlin detekt \
  -x instrumentCode -x instrumentedJar -x instrumentTestCode --console=plain
BUILD SUCCESSFUL in 20s   (detekt: 0 findings)
```

```
... test --tests 'com.gpudev.toolchain.debug.xdebugger.*' \
  -x instrumentCode -x instrumentedJar -x instrumentTestCode -x composedJar --console=plain
BUILD SUCCESSFUL in 35s
74 tests, 0 failures (11 classes; CudaRealOutputRegressionTest 8, CudaMiSessionTest 11)
```

Environment note: `composedJar` cannot be rebuilt offline — `instrumentCode` resolves
`com.jetbrains.intellij.java:java-compiler-ant-tasks` from the network and times out. The test task
puts `build/idea-sandbox/.../lib/<plugin>.jar` ahead of `build/classes/kotlin/main` on its classpath,
so an old composed jar silently shadows fresh classes. For this run the freshly built
`gpu-dev-accelerator-ultimate-2026.9.2-base.jar` was copied to the composed-jar path before `test`;
without that step the assertions load stale classes (first observed as `NoSuchMethodError:
CudaMiRecord$Async.getBody()`).

```
$ python3 src/main/resources/dap/cuda_gdb_dap_adapter.py --self-test
... 42 "ok" lines ...
self-test: all checks passed            (rc=0)
$ python3 -m py_compile src/main/resources/dap/cuda_gdb_dap_adapter.py
(rc=0; no __pycache__ left in src/main/resources/dap)
```

## What remains unsupported / unverified

- **GUI matrix** (`azx`): OpenIDE 2025.3 + LSP4IJ launch/attach and the CLion probe were not run;
  this record is process-level evidence only. `azx` stays open.
- **Attach by PID with cuda-gdb** was not exercised here (launch only); the attach path is unchanged.
- **Lane-local values / register view in the native focus tree**: the tree is built from tables; the
  DAP path is the value surface. (The old doc claim "no `-var-create` pipeline" was stale — the tree
  does expand frame variables.)
- **`local`-memory aggregate read via varobj**: at the kernel entry the `@local Point` varobj
  returns empty member values on some stops; `-data-evaluate-expression local` still prints
  `{x = 0, y = 0, w = 0}` and the DAP `evaluate` path works. This is a cuda-gdb varobj limitation,
  not an adapter guard to weaken.
- **`info cuda focus` is not a cuda-gdb command**; the code does not use it. Focus comes from
  `cuda device sm warp lane block thread` and the `CudaFocus=` stop field.
- **Memcheck did not flag a same-heap out-of-bounds write** (`out[tid+4096]`); the null-pointer
  variant produced `CUDA_EXCEPTION_14` reliably, which is what the exception checks use.

## Fixed files

- [`CudaMiInfoParser.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiInfoParser.kt) —
  kernel invocation split, warp trailing column.
- [`CudaMiStackParser.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiStackParser.kt) —
  address-space type normalization, user-defined aggregate hint.
- [`CudaFocusParser.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaFocusParser.kt) —
  `parseStopFocus`.
- [`CudaMiText.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiText.kt) — async
  body retained.
- [`CudaMiSession.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiSession.kt) —
  stop focus, auto-expand access wrapper.
- [`CudaSnapshotAssembler.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaSnapshotAssembler.kt) —
  `acceptFocus`, access-specifier flatten.
- [`CudaStackModel.kt`](../../src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaStackModel.kt) —
  `{...}` display, access-specifier predicate.
- [`CudaRealOutputRegressionTest.kt`](../../src/test/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaRealOutputRegressionTest.kt)
  (new).
- [`CudaMiSessionTest.kt`](../../src/test/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiSessionTest.kt),
  [`CudaMiTextTest.kt`](../../src/test/kotlin/com/gpudev/toolchain/debug/xdebugger/CudaMiTextTest.kt).
- [`cuda_gdb_dap_adapter.py`](../dap/cuda_gdb_dap_adapter.py) — thread-selection guard, device types,
  real CUDA signals, access flatten, self-test.
- [`debug-xdebugger.md`](../debug-xdebugger.md) — caveats replaced with this evidence.
