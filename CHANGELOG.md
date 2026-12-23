# Changelog

## [Unreleased]

## [2026.9.3] - 2026-12-23

### Added
- **Project plugins**: attach a local project-plugin directory (`plugin.json` plus optional kernels, presets and transport payloads and declared commands) to one project from **GPU Profiler → KV Transport → Attach plugin…**. Includes strict manifest/payload validation with warnings for unknown top-level payload keys, a `plugin-validator` CLI for CI, manual Reload/Detach without a restart, and a shipped skeleton template (`src/main/resources/project-plugin-template/`). See [docs/project-plugins.md](docs/project-plugins.md) and the [quickstart](docs/project-plugins-quickstart.md).
- **KV Transport tab**: inspect a plugin's `transport-report` JSON in the **GPU Profiler** tool window with budget bars, per-request rows, counters, warnings and NSYS GPU busy/idle bubbles. Supports choosing the log passed to `{log}`, manual JSON loading, and file-based report output via `{out}` (stdout/stderr remain diagnostics).
- **cuda-gdb debugging over DAP**: an external `cuda-gdb --interpreter=mi2` → DAP adapter ships with the plugin and is used from IntelliJ IDEA/OpenIDE through the optional LSP4IJ plugin. Launch and attach by PID, line/conditional/hit-count/log breakpoints, stepping, threads, stack, expandable variables with `setVariable`, evaluate, `readMemory`, `disassemble`, CUDA/host exception filters and terminate are supported. Shared-filesystem SSH profiles run the adapter and `cuda-gdb` on the remote host with local↔remote path mapping; CLion SSH without a shared filesystem is rejected with an explicit explanation.
- **GPU attach process picker**: discovers GPU processes locally and over the plugin SSH backend (`ps`, `nvidia-smi`), lists them GPU-first, fills the attach PID and copies the LSP4IJ `{"pid":N}` attach JSON.
- **Native CUDA focus tree**: a **GPU CUDA Debug** tool window drives a `cuda-gdb --interpreter=mi2` session and shows kernels → blocks → warps → lanes, plus stack frames and expandable variables from the same session, switches cuda-gdb focus, and runs step/continue/interrupt. Plain `gdb` degrades to a stack-only tree.
- **Profile from IDE**: run Nsight Compute (metric set) or Nsight Systems (trace domains) on an executable from a dialog, with arguments and working directory. Local runs stream stdout/stderr into a Run tab with a working Stop button, and attach-to-PID is offered where the installed CLI documents it (verified `ncu --mode=attach`; Nsight Systems 2026.3 has no CLI attach and says so before running). Each run writes to its own `<project>/.gpudev/profiler/<timestamp>-<tool>/` directory and the report is imported into the Profiler tool window automatically; a failed, empty or canceled run never replaces the current report.
- **CUDA GDB run configuration** with launch/attach modes, startup presets and local or shared-FS remote execution.
- **Vulkan debugger providers**: a vendor-neutral `vulkanDebuggerProvider` extension point with a RenderDoc adapter, provider availability detection and graceful degradation; the RenderDoc provider captures a frame and opens the `.rdc`.
- **Vulkan validation settings**: the validation-layer path (`VK_LAYER_PATH`), report flags and a message-id filter are configurable per profile instead of being fixed.
- **External Vulkan tool registry and CPU-side debug workflow**: Vulkan tools are resolved through one registry and a debug action can launch a workload with the selected tooling.
- **SPIR-V ISA disassembly extension point**: NVIDIA and AMD vendor slots for SPIR-V → ISA output, with explicit "tool not available" diagnostics instead of fabricated disassembly.
- **Unified GPU compile/disassemble actions**: one action dispatches by source or artifact kind (CUDA, SPIR-V, ISA); the legacy action IDs keep working.
- **Tool/artifact capability abstraction** shared by CUDA and Vulkan profiles, and flavor-aware UI gating so CUDA-hardwired actions and wording disappear on Vulkan-only profiles.

### Changed
- **GPU CUDA Debug** now has a **Configuration:** picker with **New…** and **Edit…** actions, so a `CUDA GDB` run configuration can be created from the tool window (or via Run | Edit Configurations). Start errors are shown in the status line instead of being dropped, and the empty state explains the exact next step.
- **GPU Profiler** now has **Profile from IDE… / Import NCU… / Import NSYS…** buttons in the tool window, and the profile dialog states that **Executable** is the program to profile (not `ncu`/`nsys`). The report is still imported automatically when the run finishes.
- **Minimum IDE is now IntelliJ Platform 2025.3 (build 253) on Java 21.** This is a breaking platform jump: users on 2023.2–2025.2 stay on 2026.9.2 and will not receive this update.
- CI builds and verifies on Java 21 and resolves the platform from the IntelliJ Maven archive instead of installer coordinates. Offline builds opt in explicitly with `-PlocalPlatformPath` / `-PlocalLsp4ijPath`.
- Release archives are only signed when `CERTIFICATE_CHAIN`, `PRIVATE_KEY` and `PRIVATE_KEY_PASSWORD` are set; check the signature before publishing.

### Fixed
- **cuda-gdb DAP breakpoints set before `launch`/`attach` were silently dropped.** `launch` replaced the arguments that held the pending requests, so the client got `verified=false` and the breakpoint was never inserted or hit. Pending requests now live on the adapter, and gdb-side ids are reset when gdb exits so a relaunch replays them. Verified end to end over `ssh -T` on a real host.

## [2026.9.2] - 2026-12-12

### Added
- **Vulkan profile flavor**: toolchain profiles can be `CUDA`, `VULKAN` or `BOTH`. A Vulkan-only profile requires a shader compiler and treats CUDA tools as `N/A` instead of a blocking problem; CUDA profiles keep the previous required list and diagnostics output unchanged.
- **SPIR-V tools**: compile the current GLSL/HLSL shader to SPIR-V with `glslc` (fallback `glslangValidator`), validate it with `spirv-val`, and disassemble `.spv` with `spirv-dis`. Shader compilation errors are clickable in the GPU Dev console.
- **Validation layers**: run a program with `VK_LAYER_KHRONOS_validation` and read parsed VUID diagnostics (severity, VUID, objects, `file:line`) with a per-severity summary and top VUIDs.
- **Vulkan device info**: GPU Information gains a `vulkaninfo --summary` section (vendor, device type, driver, Vulkan version, validation-layer availability), so AMD/Intel machines show devices without NVIDIA tooling.
- **RenderDoc capture**: launch a command under `renderdoccmd capture` and open or reveal the produced `.rdc`.
- **Tool discovery**: CUDA and Vulkan tools are also found in well-known install locations (`/opt/cuda*`, `/usr/local/cuda*`, `$VULKAN_SDK`, `/opt/vulkan-sdk*`, …) and diagnostics report where each tool was found.
- **Show Assembly (CUDA)** for CUDA displays source beside SASS by default, with optional PTX, source-line mapping, and syntax highlighting.
- **Occupancy Calculator** now models register and shared-memory allocation granularity, and its presets cover CC 7.0–12.1: Volta through Hopper, Jetson Orin (8.7), Blackwell B200/GB200 (10.0), Blackwell RTX 50xx (12.0) and Blackwell GB10 / DGX Spark (12.1). The configured `-arch` preselects the matching device.
- **Named toolchain profiles** with per-profile executable paths (`nvcc`, `compute-sanitizer`, `ncu`, `nsys`, `nvdisasm`, `nvidia-smi`, `cuda-gdb`), `-arch`, extra nvcc flags, `-g`/`-G` debug toggles, timeout, transfer policy, SSH settings and path mapping. Profiles can be added, duplicated, renamed, removed and selected per project; flat settings from earlier releases migrate into `Local` and `CLion SSH (default)` profiles.
- Remote tool execution through CLion's default SSH toolchain: **Compile CUDA File**, **Show Assembly**, **Memory Check**, **Profile Executable**, **GPU Information** and **Multi-GPU Topology** now run on the remote host, with local↔remote paths mapped through CLion's deployment settings.
- **Plugin-owned SSH backend for shared/NFS mounts**: runs tools on a remote host with the system `ssh` client (`BatchMode=yes`, POSIX-quoted argv, remote `mktemp` temporary files) and never uploads or downloads, for setups where CLion deployment sync is unwanted.
- **Path mapping** for remote profiles: identity when the mount has identical absolute paths on both machines, or a local-root/remote-root prefix pair when they differ, including case-sensitivity control for the local side.
- Opt-in plugin-managed remote file transfers (**Settings | Tools | GPU Dev Accelerator**) for setups without shared storage; off by default for shared mounts and CLion-synchronized projects.
- **Build CUDA Debug Executable** links selected `.cu` files into an executable for cuda-gdb and honors the profile's `-g` (host) and `-G` (device, forces `-O0` for device code) debug toggles.
- **Debug with cuda-gdb** opens an interactive cuda-gdb session in a Run tab. It is local-only for now; remote toolchain profiles are rejected with an explicit message.
- **NCU report A/B comparison**: import a second Nsight Compute report and see per-metric deltas against the current one in an `A/B Δ` tab.
- **Profiler annotations**: mapped NCU metrics are annotated on source and PTX/SASS lines, reachable from gutter markers, and exportable to CSV or Markdown.
- **NSYS Vulkan activity**: Nsight Systems timelines and aggregates now surface Vulkan API calls and Vulkan GPU queue work alongside CUDA kernels.

### Changed
- Toolchain invocations go through local/remote execution adapters; when transfers are enabled they stage artifacts explicitly: upload inputs, download outputs, clean up temporary files.
- Remote routing follows the selected profile: CLion profiles use CLion's deployment mapping, plugin SSH profiles use identity or prefix mapping, plugin transfers stay off on shared filesystems, and adapters are cached by profile plus settings fingerprint.
- Compile and PTX commands pass the project root to nvcc as an include directory so repository-relative headers resolve.
- Background tool failures are surfaced in the GPU Dev console and as a notification instead of being swallowed.

### Fixed
- Shared-filesystem SSH toolchains no longer try to download temporary PTX/SASS artifacts (which failed with "does not download files"); temp files are staged inside the mapped remote tree instead.
- A toolchain probe can no longer stay in the "Probing…" state forever: a hard watchdog derived from the profile's connect timeout restores the controls with an explicit timeout notice, and probe start/completion/cancel/supersede/timeout are logged.
- Probe results are now delivered while the modal toolchain wizard is open: completion is posted with `ModalityState.any()` instead of the default modality, so the "Probing…" state clears and the wizard no longer appears to hang (the watchdog remains the safety net).
- Remote tool discovery no longer mistakes a directory for the executable: every candidate in the well-known-location shell probe must be a regular executable file, so `/opt/cuda/compute-sanitizer` (a directory) no longer shadows `/opt/cuda/compute-sanitizer/compute-sanitizer`.
- Show PTX kept nvcc's stderr when the generated artifact could not be read, and the temporary `.ptx` file is now always removed.

## [2026.9.1] - 2026-11-12

### Removed
- The "Metal SDK (xcrun -sdk)" setting: the plugin never invokes `xcrun` or the Metal compiler, so the value had no effect. Metal support is editor-only (highlighting, completion, documentation, Migrate Kernel).

## [2026.9.0] - 2026-11-11

### Fixed
- The unchecked-CUDA-call inspection treated any preceding line containing the letters "if" or "return" (e.g. "verify", "returned") as error handling; it now matches whole keywords only.

### Removed
- CUDA/Metal run configuration types that could not run anything (no settings, no launch state).
- The CUDA "debug runner" and line-breakpoint type: debug launches only ran the program and breakpoints never hit.
- Outdated getting-started guide that described debugger, Vulkan and AI features the plugin does not have.

## [2026.8.0] - 2026-11-10

### Changed
- The plugin is now completely free — all features unlocked, no license needed.
- Source code is now open source under the Apache License 2.0: https://github.com/JirakJ/gpu-dev-accelerator-ultimate

## [2026.5.0] - 2026-07-30

### Production overhaul — every feature now backed by a real tool or deterministic analysis

### Added
- **GPU Dev console** (tool window) with clickable `file:line` links from nvcc/compute-sanitizer output — replaces all modal result dialogs
- **Show PTX** — compile the current `.cu` file to PTX and open it in the editor
- **Occupancy Calculator** — theoretical SM occupancy for CC 7.0–9.0 with limiting-factor breakdown (warps/registers/shared memory/block cap)
- **Migrate Kernel** action — CUDA ⇄ Metal/OpenCL/HIP source-port starting points, warnings in console
- **Editor basics** for all three languages: Ctrl+/ commenting, brace matching, quick documentation (Ctrl+Q) for 100+ builtins
- **8 live templates**: `cukernel`, `cugridstride`, `cucheck`, `culaunch`, `cushared`, `cutime`, `mtlkernel`, `clkernel`
- **Unchecked CUDA API call** inspection with a "Wrap in CUDA_CHECK" quick fix (inserts the macro when missing)
- **Settings page**: nvcc/compute-sanitizer/ncu paths, `-arch`, extra nvcc flags, Metal SDK, tool timeout

### Changed
- **Compile CUDA** now runs in the background (no more EDT freeze), respects configured `-arch`/flags, parses error counts into a notification
- **GPU Information** reads real data: nvidia-smi device query, Apple GPUs via `system_profiler`, nvcc version — into the console, not a dialog
- **Memory Check** runs compute-sanitizer (fallback cuda-memcheck) on a chosen executable and parses the error summary
- **Profile Executable** runs Nsight Compute (`ncu --set basic`) or nvprof and streams the report
- **Multi-GPU Topology** renders the actual topology from `nvidia-smi topo -m` (NV#/PIX/PHB/SYS links) with live utilization/memory/power
- Memory-leak and kernel-heuristic inspections now register real editor problems (previously they reported nothing)
- Code completion is catalog-based with API signatures (CUDA 50+, Metal 30+, OpenCL 25+ entries)

### Removed
- All simulated/mock "premium" outputs: fake profiler metrics, fake flame graph, fake memory reports, fake 4×RTX-4090 topology, fake distributed-GPU cluster manager, fake performance-regression tester, fake advanced debugger

## [2026.4.2] - 2026-04-18

### Changed
- Enabled freemium licensing via `<product-descriptor optional="true">`. Plugin remains fully functional without a license; premium features may be introduced in future minor releases.


All notable changes to GPU Dev Accelerator Ultimate will be documented in this file.

## [2026.3.7] - 2026-03-27

### Added
- **Freemium licensing** — Added `product-descriptor` for JetBrains Marketplace freemium model (code: `PGPUDEVACCELERA`)

## [2026.3.6] - 2026-03-13

### 🐛 Critical Bug Fix

- **Fixed: OpenCL files crash editor on open** — The OpenCL, CUDA, and Metal lexers had a critical bug where `getTokenType()` always returned `null`, causing `LexerEditorHighlighter` to throw `IllegalStateException: Unexpected termination offset`. This made `.cl`, `.cu`, `.cuh`, and `.metal` files completely unopenable.

### ✨ Improvements

- **Complete lexer rewrite** — All three GPU language lexers (CUDA, Metal, OpenCL) now properly tokenize source code with full support for:
  - Keywords, types, qualifiers, and built-in functions with semantic highlighting
  - Line comments (`//`) and block comments (`/* */`) with state restoration
  - Preprocessor directives with line continuation support
  - String and character literals with escape sequences
  - Numeric literals (decimal, hex, binary, float, scientific notation)
  - Multi-character operators (`<<`, `>>`, `<<<`, `>>>`, `==`, `!=`, etc.)
- **Proper syntax highlighting** — Token types now map to distinct editor colors (keywords, types, built-ins, comments, strings, numbers, preprocessor, operators)
- **OpenCL code completion** — Added code completion for OpenCL qualifiers, work-item functions, vector types, math functions, atomic operations, and image functions
- **Shared lexer infrastructure** — Introduced `CLikeLexer` base class for maintainable, consistent tokenization across all three GPU languages

## [1.0.0] - 2024-11-16

### 🎉 Initial Release

#### Features

**Core Language Support:**
- ✅ CUDA C/C++ syntax highlighting and parsing
- ✅ Metal Shading Language full support
- ✅ OpenCL syntax highlighting
- ✅ Smart code completion for all GPU languages
- ✅ File type icons and associations

**Debugging & Profiling:**
- ✅ Advanced CUDA debugging with cuda-gdb integration
- ✅ GPU profiling (nvprof, Nsight Compute)
- ✅ Metal debugger support
- ✅ AI-powered kernel optimization suggestions
- ✅ Memory leak detection (cuda-memcheck)
- ✅ Advanced code completion with signatures
- ✅ Multi-GPU workload visualization
- ✅ Flame graph visualization

**Developer Tools:**
- ✅ GPU Profiler tool window
- ✅ Compile CUDA action (Ctrl+Alt+C)
- ✅ Profile Kernel action (Ctrl+Alt+P)
- ✅ AI Optimize action (Ctrl+Alt+O)
- ✅ GPU Information display
- ✅ Memory Check integration

**Inspections:**
- ✅ CUDA memory leak detection
- ✅ Kernel optimization suggestions
- ✅ Real-time code analysis

**Run Configurations:**
- ✅ CUDA Application run configuration
- ✅ Metal Application run configuration

**Settings:**
- ✅ Compiler path configuration
- ✅ Profiler settings

#### Supported Platforms
- ✅ Windows 10/11
- ✅ macOS 12+ (Intel and Apple Silicon)
- ✅ Linux (Ubuntu, Fedora, etc.)

#### Supported IntelliJ Versions
- IntelliJ IDEA 2023.2+
- IntelliJ IDEA Ultimate
- IntelliJ IDEA Community Edition

#### Known Issues
- Debugger integration requires cuda-gdb to be installed separately
- Metal debugging only available on macOS
- Profiler requires CUDA Toolkit for nvprof/Nsight Compute

#### Documentation
- ✅ Comprehensive README
- ✅ Getting Started guide
- ✅ Business plan
- ✅ Marketing strategy
- ✅ Example CUDA programs
- ✅ Example Metal shaders

---

## Upcoming Features (Roadmap)

### Version 1.1.0 (Q1 2025)
- [ ] Vulkan compute shader support
- [ ] Enhanced AI optimization engine
- [ ] Kernel performance benchmarking
- [ ] Team sharing and collaboration features
- [ ] Integration with CI/CD pipelines

### Version 1.2.0 (Q2 2025)
- [ ] SYCL language support
- [ ] ROCm/HIP for AMD GPUs
- [ ] Advanced memory profiling visualization
- [ ] Multi-GPU topology viewer
- [ ] Cloud GPU integration (AWS, Azure, GCP)

### Version 2.0.0 (Q3 2025)
- [ ] Real-time collaborative debugging
- [ ] Kernel version control and diff
- [ ] AI-powered code generation
- [ ] Performance regression testing
- [ ] Enterprise dashboard and analytics

---

## Version History

| Version | Release Date | Status |
|---------|-------------|---------|
| 1.0.0   | 2024-11-16  | Current |

---

For detailed release notes and migration guides, visit:
https://docs.gpudev.com/changelog

To report issues or request features:
https://github.com/gpudev/issues
