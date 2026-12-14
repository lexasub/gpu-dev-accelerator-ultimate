# GPU Dev Accelerator Ultimate

[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE) ![Version](https://img.shields.io/badge/version-2026.9.2-green)

> **Free & open source.** Since 2026.8.0 the plugin is completely free — every feature is unlocked for everyone, no license needed — and the source code is available under the Apache License 2.0.

**CUDA, Vulkan, Metal, and OpenCL development for IntelliJ-based IDEs**

Write, compile, inspect, and analyze GPU code in one IDE. Every feature is backed by a
real tool integration (nvcc, compute-sanitizer, Nsight Compute, nvidia-smi, glslc, spirv-val,
vulkaninfo, renderdoccmd) or by deterministic static analysis — no mock data.

## Features

### Language support (.cu, .cuh, .metal, .cl)
- Syntax highlighting for CUDA C/C++, Metal Shading Language, OpenCL C
- Code completion with API signatures for 100+ builtins (runtime API, atomics, warp/simd primitives, barriers)
- Quick documentation (Ctrl+Q) for kernel qualifiers and builtins
- Line/block commenting (Ctrl+/), brace matching
- Live templates: `cukernel`, `cugridstride`, `cucheck`, `culaunch`, `cushared`, `cutime`, `mtlkernel`, `clkernel`

### Toolchain integration (GPU Dev console, background tasks)
- **Named toolchain profiles** (**GPU Dev | GPU Toolchain**) — one local profile plus any number of remote
  hosts, each with its own tool paths (`nvcc`, compute-sanitizer, `ncu`, `nsys`, `nvdisasm`, `nvidia-smi`,
  `cuda-gdb`), `-arch`, extra nvcc flags, `-g`/`-G` debug toggles, timeout, transfer policy and SSH settings
- **Compile CUDA File** (Ctrl+Alt+C) — nvcc with the active profile's `-arch`/flags, clickable errors
- **Show Assembly** — inspect source-mapped SASS by default; enable PTX as a second pane
- **Memory Check** (Ctrl+Alt+M) — compute-sanitizer (or cuda-memcheck) on an executable
- **Profile Executable** (Ctrl+Shift+P) — Nsight Compute (`ncu`) or nvprof report
- **Profile from IDE** — open the **GPU Profiler** tool window and click **Profile from IDE…** (or
  use **Tools | Profile from IDE…**), choose the program, and the `ncu`/`nsys` report written under
  `<project>/.gpudev/profiler/` is imported automatically; see
  [Profiling from the IDE](docs/profiling-from-ide.md)
- **Profiler reports** — import `.ncu-rep`/`.nsys-rep` files; compare two NCU reports with per-metric A/B
  deltas; annotate source and PTX/SASS lines with mapped metrics and jump to them from the gutter; export
  annotations to CSV or Markdown; NSYS timelines also show Vulkan API and GPU-work activity
- **Build CUDA Debug Executable** — link selected `.cu` files into an executable for cuda-gdb, honoring
  `-g` (host debug info) and `-G` (device debug info, forces `-O0` for device code)
- **Debug with cuda-gdb** — interactive cuda-gdb session in a Run tab, plus source-level DAP debugging in
  IntelliJ IDEA/OpenIDE through the optional LSP4IJ plugin: launch or attach by PID, breakpoints, stepping,
  threads, stack, scopes and evaluate. Shared-filesystem SSH profiles run the adapter and `cuda-gdb` on the
  remote host; CLion SSH without a shared filesystem is not supported yet. The adapter is exposed through
  LSP4IJ only — CLion's built-in DAP client has not been verified
- **GPU CUDA Debug** — native cuda-gdb MI tool window with the kernel → block → warp → lane tree, focus
  switching and step/continue/interrupt on the same session. Pick a `CUDA GDB` run configuration in the
  tool window (or click **New…** / use **Run | Edit Configurations… → + → CUDA GDB**), then press **Start**
- **GPU Information** — nvidia-smi device query + Apple GPUs via system_profiler
- **Multi-GPU Topology** (Ctrl+Alt+G) — real link matrix from `nvidia-smi topo -m` with live utilization
- **Two remote backends** — CLion's default SSH toolchain (CLion deployment maps local↔remote paths) or the
  plugin-owned SSH backend for shared/NFS mounts (no sync and no transfers); see
  [Remote GPU hosts](#remote-gpu-hosts)

### Vulkan
- **Per-profile flavor** — CUDA, VULKAN, or BOTH; a Vulkan-only profile treats CUDA tools as `N/A`
- **SPIR-V** — compile GLSL/HLSL with `glslc` (fallback `glslangValidator`), validate with `spirv-val`,
  disassemble `.spv` with `spirv-dis`
- **Validation layers** — run with `VK_LAYER_KHRONOS_validation`, read parsed VUID diagnostics, and
  configure the layer path, report flags and a message-id filter per profile
- **Device info** — `vulkaninfo --summary` section in GPU Information
- **Graphics debugging** — a vendor-neutral debugger-provider extension point; the bundled RenderDoc provider
  captures a frame under `renderdoccmd capture` and opens or reveals the produced `.rdc`

### Static analysis
- Inspections: GPU memory leaks (cudaMalloc/cudaFree pairing), unchecked CUDA API calls
  (with a **Wrap in CUDA_CHECK** quick fix), kernel performance heuristics
- **Analyze Kernel** (Ctrl+Alt+O) — strided access, warp divergence, `__syncthreads()` in
  divergent branches, missing bounds checks, missing `__restrict__`, device-side malloc, and more
- **Occupancy Calculator** — theoretical SM occupancy for CC 7.0–12.1 with limiting-factor breakdown,
  register/shared-memory allocation granularity, presets through GB10 (CC 12.1), and preselection from the
  configured `-arch`
- **Migrate Kernel** — CUDA ⇄ Metal / OpenCL / HIP source-port starting points

### Project plugins and KV Transport
- **Project plugins** — attach a local directory (`plugin.json` plus optional kernel, preset and
  transport payloads and declared commands) to one project from **GPU Profiler → KV Transport →
  Attach plugin…**; strict validation, manual Reload/Detach without a restart, a `plugin-validator`
  CLI for CI, and a shipped skeleton template; see [Project plugins](docs/project-plugins.md) and the
  [quickstart](docs/project-plugins-quickstart.md)
- **KV Transport** — run a plugin's `transport-report` command (report JSON written to its `{out}`
  file) in the **GPU Profiler** tool window and inspect budget bars, per-request rows, counters and
  warnings, with a chosen log file for `{log}`, manual JSON loading and NSYS GPU busy/idle bubbles

## Requirements

- Any IntelliJ-based IDE 2025.3 or newer (build 253+) running on Java 21
- Remote execution through a CLion SSH toolchain (CLion 2025.3+) or the plugin's own SSH backend in any
  supported IDE (system `ssh` client with non-interactive key/agent auth); without either, tools run locally
- CUDA source-level debugging through `cuda-gdb` and the optional
  [LSP4IJ](https://plugins.jetbrains.com/plugin/23257-lsp4ij) DAP client in IntelliJ IDEA/OpenIDE
- NVIDIA CUDA Toolkit for compile/profile/sanitize/debug features (`nvcc`, `compute-sanitizer`, `ncu`,
  `cuda-gdb` on PATH, or set paths per toolchain profile in **Settings | Tools | GPU Dev Accelerator**)
- Vulkan SDK/tools (`glslc`, `spirv-val`, `spirv-dis`, `vulkaninfo`, `renderdoccmd`) are optional and only
  needed for the Vulkan features
- macOS for Apple GPU detection

## Quick start

1. Open a `.cu` file — highlighting, completion, and inspections are active immediately.
2. Type `cukernel` + Tab for a kernel skeleton with a bounds check.
3. `Ctrl+Alt+C` to compile; errors are clickable in the **GPU Dev** tool window.
4. **GPU Dev | Occupancy Calculator** to size your blocks before profiling.

## Remote GPU hosts

Every tool invocation runs through the **toolchain profile** selected for the project (**GPU Dev |
GPU Toolchain**), so a local machine and several remote hosts (for example an RTX 5090 and an RTX 3060) can
coexist. Each profile stores its own executable paths, `-arch`, extra nvcc flags, `-g`/`-G` debug toggles,
timeout, transfer policy and SSH settings. Settings written before profiles existed are migrated on load into
a `Local` profile and a `CLion SSH (default)` profile.

There are two remote backends:

- **CLion SSH (default toolchain)** — the plugin calls CLion's SSH toolchain and maps local↔remote paths
  through CLion's deployment settings. CLion owns file synchronization. Use this when the project is already
  deployed through CLion.
- **Plugin SSH (shared filesystem)** — the plugin runs the system `ssh` client itself and assumes the project
  is mounted on both machines (NFS/SMB). Nothing is synchronized or transferred. Use this for shared mounts
  where CLion deployment sync is unwanted or unavailable.

### Shared/NFS setup without IDE sync

1. Mount the project on the GPU host at the same absolute path, or note both roots if they differ.
2. Register the host's key once (`ssh` must work without prompts) and check that `ssh <host> nvcc --version`
   succeeds.
3. In **Settings | Tools | GPU Dev Accelerator**, add or duplicate a profile and set **Kind** to
   **Plugin SSH (shared filesystem)**.
4. Fill **Host**, **Port**, **User**, and optionally **Identity file** and **Extra ssh options**. **Connect
   timeout** defaults to 10 seconds.
5. Set the tool paths (`nvcc`, `compute-sanitizer`, `ncu`, `nsys`, `nvdisasm`, `nvidia-smi`, `cuda-gdb`) or
   leave them empty to resolve from the remote `PATH`; set **GPU architecture (`-arch`)** for the remote GPU.
6. Choose **Path mapping → Mode**:
   - **Identity (same paths)** when the mount has identical absolute paths on both machines — no translation.
   - **Prefix pair** when the roots differ — fill **Local root** and **Remote root**; everything below the
     local root is rebased onto the remote root and mapped back for clickable `file:line` output.
7. Leave **Plugin-managed remote file transfers** off. A shared-filesystem profile never needs uploads or
   downloads, and the transport rejects them instead of silently copying files.

The plugin SSH backend invokes `ssh` with `BatchMode=yes`, so it cannot prompt: authentication must be
non-interactive (an `ssh-agent` identity or the configured key file), passwords are never requested, and an
unknown host key aborts the call. Add the host to `known_hosts` first, or pass an explicit
`StrictHostKeyChecking` option in **Extra ssh options** if you accept the risk. Commands run with POSIX-quoted
arguments, temporary files come from remote `mktemp`, and each profile's adapter is cached until its settings
change.

## Development

```bash
./gradlew detekt test   # static analysis + unit tests
./gradlew runIde        # sandbox IDE
./gradlew buildPlugin   # build/distributions/*.zip
./gradlew verifyPlugin  # JetBrains Plugin Verifier (also run in CI)
```

## Support

- Issues: https://github.com/JirakJ/gpu-dev-accelerator-ultimate/issues
- Discussions: https://github.com/JirakJ/gpu-dev-accelerator-ultimate/discussions
- Email: support@jakubjirak.com

## Contributing

Issues and pull requests are welcome at https://github.com/JirakJ/gpu-dev-accelerator-ultimate.

## License

Copyright 2026 Jakub Jirák. Licensed under the [Apache License, Version 2.0](LICENSE).
