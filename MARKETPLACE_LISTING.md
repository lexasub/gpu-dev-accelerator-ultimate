# JetBrains Marketplace Listing — GPU Dev Accelerator Ultimate

| Field | Value |
|---|---|
| **Name** | GPU Dev Accelerator Ultimate |
| **Plugin ID** | com.jakubjirak.gpudev.ultimate |
| **Category** | Languages & Frameworks |
| **Tags** | CUDA, Vulkan, Metal, OpenCL, GPU, profiling, debugging |
| **License** | Apache-2.0, free |

## Short description

> CUDA, Vulkan, Metal and OpenCL support for IntelliJ-based IDEs: highlighting, completion and quick docs,
> nvcc/glslc compilation with clickable errors, PTX/SASS and SPIR-V views, compute-sanitizer, Nsight
> Compute/Systems and Vulkan validation layers, cuda-gdb debugging over DAP, GPU topology, kernel
> heuristics, an occupancy calculator, kernel port starting points, per-project plugins with strict
> validation, and a KV Transport tab for budget and per-request reports.

## Full description

The plugin's description is maintained in `src/main/resources/META-INF/plugin.xml` and mirrors the
[README](README.md) feature list. Keep the three in sync and list only what the plugin actually does —
there is no AI component; CUDA debugging is real `cuda-gdb` over DAP, and Vulkan debugging is
capture-based through RenderDoc rather than a mock UI.

## Compatibility

- IntelliJ-based IDEs 2025.3 (build 253) and later, running on Java 21
- Verified with the JetBrains Plugin Verifier against IntelliJ IDEA Community 2025.3 and CLion 2025.3 in CI

## Vendor

Jakub Jirák — https://github.com/JirakJ/gpu-dev-accelerator-ultimate
