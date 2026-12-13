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

Nsight Systems:

```
nsys profile --trace=<domains> --force-overwrite=true \
    -o <project>/.gpudev/profiler/<timestamp>-nsys/profile <exe> <args...>
```

Trace domains are validated against the documented names (`cuda`, `vulkan`, `osrt`, `nvtx`,
`cublas`, and friends), so a typo fails in the dialog instead of after a long run.

## Output and import

Reports are written below the project root:

```
<project>/.gpudev/profiler/<yyyyMMdd-HHmmss>-<ncu|nsys>/
```

That location matters twice: the existing importer only accepts reports inside the project root,
and shared-filesystem SSH profiles see the same path on both machines. On success the VFS is
refreshed and the report is imported automatically. On failure, timeout, a missing report, or a
zero-byte report the artifact stays on disk for inspection and the currently imported report is
left untouched.

## Remote hosts

| Profile | Supported | Notes |
| --- | --- | --- |
| Local | Yes | Everything runs on this machine. |
| Plugin SSH (shared filesystem) | Yes | The working directory and report path are mapped; the tool writes directly into the shared mount. |
| CLion SSH (deployment) | Best effort | The program input and report are declared as transfer artifacts; the run only imports if CLion deploys `.gpudev` back to the local project. |

## Not included

- No live line-by-line streaming: output is printed when the process finishes.
- No attach-to-PID workflow; the session always launches the executable.
- No automatic report cleanup. Delete old `.gpudev/profiler/` directories when they are no longer
  useful.

The legacy **Profile Executable (Nsight Compute)** action keeps its own ID and behavior.
