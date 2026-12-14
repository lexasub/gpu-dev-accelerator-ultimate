# Profiling from the IDE

**Profile from IDE…** runs Nsight Compute (`ncu`) or Nsight Systems (`nsys`) on a program and
opens the report in the **GPU Profiler** tool window. It is the session workflow that complements
the one-shot **Profile Executable (Nsight Compute)** action, which prints `ncu --print-summary` to
the console only.

## Quick start

1. Open the **GPU Profiler** tool window (bottom) and click **Profile from IDE…**. The same action
   is in **Tools | Profile from IDE…**.
2. Pick **Nsight Compute** or **Nsight Systems**.
3. Set **Executable** to the program you want to profile — not `ncu`/`nsys` itself. Arguments and
   working directory are optional.
4. Press **OK**. A Run tab streams the profiler; when it exits, the report under
   `<project>/.gpudev/profiler/<timestamp>-<tool>/` is imported into the Profiler tool window
   automatically.

To profile a process that is already running, tick **Attach to an already running process** and
enter the PID. Nsight Compute needs the target to have been started with `ncu --mode=launch`;
Nsight Systems 2026.3 has no CLI attach and says so before running. Details are below.

## What runs

The dialog collects the executable, program arguments, working directory, profiler tool and its
options. The exact command is echoed to the GPU Dev console and, for local runs, to the Run tab. A
separate mode attaches to an already running PID (see below); the executable and arguments are
then not used.

Nsight Compute:

```
ncu --set <basic|full|detailed> --target-processes all \
    --export <project>/.gpudev/profiler/<timestamp>-ncu/profile.ncu-rep \
    --force-overwrite <exe> <args...>
```

Checked against the Nsight Compute CLI documentation:

- `--set` takes a section set. `basic` (the tool default) and `full` are named in the docs;
  `detailed` is the standard intermediate set. `ncu --list-sets` on the installed version is
  authoritative.
- `--target-processes all` is a valid launch option (it is also the current default), so a child
  process that launches the kernels is profiled too.
- `--export <file>` writes the stored report. Including `.ncu-rep` in the name is correct — the
  NVIDIA filtered-export example does exactly that — and the suffix is not doubled.
- `--force-overwrite` is only relevant when the target exists; every run gets a fresh directory.
- No `--page` is needed for a stored report. `--page` selects console output only; importing the
  report later uses `ncu --import <report> --page raw`.

Nsight Systems:

```
nsys profile --trace=<domains> --force-overwrite=true \
    -o <project>/.gpudev/profiler/<timestamp>-nsys/profile <exe> <args...>
```

- `-o` / `--output` takes a base name; nsys appends the extension, producing
  `<prefix>.nsys-rep` (here `profile.nsys-rep`). The prefix itself is not a report.
- `--force-overwrite` is documented as a `true|false` switch; `--force-overwrite=true` is the
  long-option form and `-f` is the short form.
- Trace domains are validated against the current User Guide list: `cuda`, `cuda-sw`, `cudnn`,
  `cublas`, `cublas-verbose`, `cusolver`, `cusolver-verbose`, `cudla`, `cudla-verbose`,
  `cusparse-verbose`, `nvtx`, `osrt`, `opengl`, `vulkan`, `openacc`, `openmp`, `mpi`, `nccl`,
  `ucx`, `gds`, `python-gil`, `s3`, `s3-verbose`, `wddm`, `dx11`, `dx12`,
  `dx11-annotations`, `dx12-annotations`, `opengl-annotations`, `openxr`,
  `openxr-annotations`, `oshmem`, `tegra-accelerators`, `nvvideo`, `vulkan-annotations`.
  `syscalls` is no longer a `--trace` domain (current nsys uses `--syscall=<scope>`, which this
  dialog does not expose). `cudahwc` and `vpi` are not documented domains: `cuda` selects CUDA
  hardware tracing where supported and `cuda-sw` forces the software-instrumented trace.

## Live output and cancel

Local runs stream the profiler's stdout and stderr into a dedicated Run tab while the process is
alive. The tab shows the exact command, renders ANSI output, and keeps source references clickable
through the same `GpuSourceLineFilter` used by the GPU Dev console.

Cancel from either place in that tab:

- the standard **Stop** button of the Run tool window, or
- the **stop the profiler** link printed in the tab header.

Both routes destroy the profiler process recursively (`setShouldDestroyProcessRecursively`), so the
profiled program and its children do not survive the stop. A short grace period lets the handler
report the final exit code. The session is classified as `Canceled` — not failed and not importable
— so even when the profiler left a partial report on disk, the report already imported in the GPU
Profiler tool window is left untouched. The artifact stays under `.gpudev/profiler/` for inspection.

Closing the Run tab disposes the same process handler. The GPU Dev console receives a compact
summary after the run (command, exit code, report path) instead of repeating the full streamed
output.

Remote runs (CLion SSH and plugin SSH) keep the captured execution path: staging and remote path
mapping stay in one place, and their output is printed after exit. Live streaming is local-only.

## Attaching to a running process

The dialog has **Attach to an already running process** plus a PID field. Attach support is decided
per installed CLI, never assumed: before building attach argv the action runs the tool's own help
(`ncu --help` or `nsys profile --help`) through the active toolchain and only then proceeds.

Verified against the QA host `root@192.168.2.109`:

| Tool | Installed version | Attach contract | Result |
| --- | --- | --- | --- |
| Nsight Compute | 2026.3.1 (build 38829034) | `--mode=attach --hostname <host> --process-id <pid>` | Supported by the CLI; the target must have been started with `ncu --mode=launch`. |
| Nsight Systems | 2026.3.2.476 | none | `nsys profile --attach <pid>` and `--attach-pid` are rejected as **unrecognised options**; `nsys start` has no attach switch either. CLI attach to an arbitrary PID does not exist in this release. |

Nsight Compute attach argv:

```
ncu --set <basic|full|detailed> \
    --export <project>/.gpudev/profiler/<timestamp>-ncu/profile.ncu-rep \
    --force-overwrite --mode=attach --hostname 127.0.0.1 --process-id <pid>
```

- `127.0.0.1` is the loopback of the machine that runs `ncu`, which is also where the target must
  run. On a remote profile this is the remote host, not the IDE workstation.
- ncu's attach mode is the IPC half of **launch-and-attach**, not an arbitrary-process injector.
  Start the target with `ncu --mode=launch <exe>` first; `--process-id` selects it when several
  applications are waiting. Without such a launch target, ncu cannot connect and the run fails.
- `--target-processes all` is deliberately omitted in attach mode because process selection is
  `--process-id`.

Nsight Systems attach argv (built only when the installed help advertises `--attach`):

```
nsys profile --attach <pid> --trace=<domains> --force-overwrite=true \
    -o <project>/.gpudev/profiler/<timestamp>-nsys/profile
```

- With nsys 2026.3.2 this mode stops before running and explains that the CLI has no such switch.
  The argv is kept gated for a future release that adds one; the GUI remains the way to attach on
  the verified host. This limitation is real, not a plugin configuration problem.
- Attach runs declare no program `INPUT` artifact — the process is already running. The report is
  still an `OUTPUT`, and the NSYS `-o` prefix is still a `PATH_REFERENCE`, so remote adapters
  rewrite and retrieve exactly the same paths as in launch mode.

## Output and import

Reports are written below the project root:

```
<project>/.gpudev/profiler/<yyyyMMdd-HHmmss>-<ncu|nsys>/
```

If a second run starts within the same second, `-2`, `-3`, … is appended to the directory name,
so a new run never reuses an older report. The directory is created before the tool starts; if it
cannot be created, the run fails with the path and a permissions hint instead of letting the
profiler write nowhere.

That location matters twice: the existing importer only accepts reports inside the project root,
and shared-filesystem SSH profiles see the same path on both machines.

On success the VFS is refreshed on the background task and the report is imported automatically.
On failure, timeout, a missing report, or a zero-byte report the artifact stays on disk for
inspection and the currently imported report is left untouched. A failed import also keeps the
current report, because the profiler service only swaps state after a successful parse.

Classification uses the real output names: `profile.ncu-rep` (ncu does not append a second
suffix when the name already ends in `.ncu-rep`) and `profile.nsys-rep` (nsys appends it to the
bare prefix). A bare `profile` file or a zero-byte report is never imported.

## Cleaning up old runs

**Tools | Clean Up Profiling Runs…** lists every run below `.gpudev/profiler/` and deletes only
the ones you tick. Each row shows the run directory, the tool, the start time, the total size and
the file count; rows are sorted newest first and the footer shows how much space the current
selection would reclaim. The action then asks for confirmation before deleting anything.

Cleanup is explicit and never part of a profiling run. If a run is currently imported or still
being written, that directory must not be selected; the deletion API accepts a protected set for
that state, which the current UI does not populate because the profiler service does not expose
the imported report's path.

Safety rules:

- The profiler root must be a real directory. A symlinked `.gpudev/profiler` is refused.
- Only direct children whose name matches `<yyyyMMdd-HHmmss>-<ncu|nsys>[-<n>]` are considered.
  Anything else — notes, logs, hand-made folders — is ignored.
- Symbolic links are never followed. A symlinked run directory is skipped, and a run that
  contains a symlink is listed with a lock note and refused for deletion.
- Every selected path is re-validated at delete time: it must still be a direct child of the
  profiler root, still match the run pattern, and still be a real directory.
- Rows that cannot be read or contain links stay visible but cannot be ticked.
- The whole selection is validated before the first directory is touched, so an invalid
  selection deletes nothing. Deletion then stops at the first failure, leaving the remaining
  runs intact and reporting the exact path and reason.
- Missing or unreadable paths produce a notification with the path and a permissions hint; they
  never surface as an exception or a stack trace.

Scanning and deletion run on a background task; the list, the confirmation and the final summary
appear on the EDT. The result reports how many runs were deleted and how many bytes were
reclaimed, and the VFS is refreshed so the project view stops showing removed directories.

## Remote hosts

| Profile | Supported | Notes |
| --- | --- | --- |
| Local | Yes | Everything runs on this machine. |
| Plugin SSH (shared filesystem) | Yes | The working directory and report path are mapped; the tool writes directly into the shared mount and no transfer is performed. |
| CLion SSH (deployment) | Partial, not verified | Output is downloaded only when the profile enables plugin-managed transfers; the deployment must also create/sync the run directory and send `.gpudev` back to the local project. |

Remote path handling details:

- argv paths are rewritten only for declared artifacts. In launch mode the program is an `INPUT`,
  the report an `OUTPUT`, and for NSYS the `-o` prefix is declared as a `PATH_REFERENCE` too.
  Without that, `-o` would keep the local path on a remote host while the report `OUTPUT` points
  somewhere else. Attach runs drop the program `INPUT` (nothing is launched or uploaded) and keep
  the `OUTPUT`/`PATH_REFERENCE` mapping unchanged.
- CLion transfers `OUTPUT` only when `transferRemoteFiles` is enabled for the profile. With
  transfers off, the executable must already be deployed and the report must be written back by
  the deployment configuration.
- The run directory is created on the local filesystem. On a CLion remote host the matching
  remote directory must already exist (the adapter has no pre-command hook), so this workflow has
  not been verified end to end against a live CLion host.
- Import requires the report to be readable locally inside the project root, which holds after a
  successful download or through the shared mount.

## Project plugins, presets and kernels

The **KV Transport** tab in the same **GPU Profiler** tool window attaches a project plugin with
**Attach plugin…**, re-reads it with **Reload**, and clears it with **Detach**. The tab also shows
the plugin's transport report and can derive GPU busy/idle bubbles from the currently imported NSYS
report, so transport context sits next to the profiling reports. The plugin is attached only through
the per-project setting edited in that tab; no pointer file is read. See
[project-plugins-quickstart.md](project-plugins-quickstart.md) for the plugin directory layout.

- **Profiler presets** (`presets.json`, `presets` capability): when the attached plugin declares a
  profiler preset, **Profile from the IDE** can opt in to prefilling the tool, executable, arguments
  and NCU/NSYS options from it. A preset never runs on its own and never bypasses that dialog; an
  explicit user value still wins over the preset.
- **Kernel mapping** (`kernels.json`, `kernels` capability): kernel→source navigation falls back to
  the plugin's declared mapping when the report has no mapped source path and the plugin declares
  `kernels`. A matching literal source that exists opens; glob or missing sources are not guessed.
- Plugin files are not watched for changes: press **Reload** in the **KV Transport** tab after
  editing them. Presets and kernel mappings are local metadata and add no remote execution path;
  remote profiling still follows the profiles and limits in [Remote hosts](#remote-hosts).

## Not included

- No live streaming for remote runs: CLion SSH and plugin SSH output is captured and printed when
  the process finishes. The local Run tab and its Stop button are not used there.
- No automatic report cleanup. Old `.gpudev/profiler/` directories are removed only through
  **Clean Up Profiling Runs…**, one confirmed selection at a time.
- No Nsight Systems CLI attach on 2026.3: the installed CLI has no switch. The gated argv exists
  for a later release; use the GUI in the meantime.

The legacy **Profile Executable (Nsight Compute)** action keeps its own ID and behavior.
