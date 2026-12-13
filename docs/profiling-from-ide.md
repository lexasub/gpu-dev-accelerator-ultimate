# Profiling from the IDE

**GPU Dev | Profile from IDE…** (also in **Tools**) runs Nsight Compute (`ncu`) or Nsight
Systems (`nsys`) on a program and opens the report in the **GPU Profiler** tool window. It is
the session workflow that complements the one-shot **Profile Executable (Nsight Compute)**
action, which prints `ncu --print-summary` to the console only.

## What runs

The dialog collects the executable, program arguments, working directory, profiler tool and its
options. The exact command is echoed to the GPU Dev console.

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

## Remote hosts

| Profile | Supported | Notes |
| --- | --- | --- |
| Local | Yes | Everything runs on this machine. |
| Plugin SSH (shared filesystem) | Yes | The working directory and report path are mapped; the tool writes directly into the shared mount and no transfer is performed. |
| CLion SSH (deployment) | Partial, not verified | Output is downloaded only when the profile enables plugin-managed transfers; the deployment must also create/sync the run directory and send `.gpudev` back to the local project. |

Remote path handling details:

- argv paths are rewritten only for declared artifacts. The program is an `INPUT`, the report an
  `OUTPUT`, and for NSYS the `-o` prefix is declared as a `PATH_REFERENCE` too. Without that,
  `-o` would keep the local path on a remote host while the report `OUTPUT` points somewhere
  else.
- CLion transfers `OUTPUT` only when `transferRemoteFiles` is enabled for the profile. With
  transfers off, the executable must already be deployed and the report must be written back by
  the deployment configuration.
- The run directory is created on the local filesystem. On a CLion remote host the matching
  remote directory must already exist (the adapter has no pre-command hook), so this workflow has
  not been verified end to end against a live CLion host.
- Import requires the report to be readable locally inside the project root, which holds after a
  successful download or through the shared mount.

## Not included

- No live line-by-line streaming: output is printed when the process finishes.
- No attach-to-PID workflow; the session always launches the executable.
- No automatic report cleanup. Delete old `.gpudev/profiler/` directories when they are no longer
  useful.

The legacy **Profile Executable (Nsight Compute)** action keeps its own ID and behavior.
