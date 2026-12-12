# Vulkan support scope

Status: vendor-neutral Vulkan support is implemented in five vertical slices. CUDA behavior is the
compatibility baseline and stays byte-identical unless a feature is explicit Vulkan.

## Explicit non-goal

**No CUDA → Vulkan source migration.** The plugin does not rewrite kernels and does not convert a
CUDA project into a Vulkan project. Vulkan support means working with Vulkan artifacts (shaders,
validation output, device info, captures, NSYS traces), not translating CUDA code.

## Implemented

| Slice | What it does | Entry point |
|-------|--------------|-------------|
| **A. NSYS Vulkan event visibility** | Imports Nsight Systems JSON Lines tables for Vulkan API / GPU work and shows them on the timeline like CUDA activity. | Profiler import |
| **B. SPIR-V compile / disassemble** | Compiles the current GLSL/HLSL shader to SPIR-V (`glslc`, fallback `glslangValidator`), validates with `spirv-val`, disassembles `.spv` with `spirv-dis`. Stage comes from the extension, a stage suffix (`tri.frag.glsl`) or `#pragma shader_stage`. Output lands in `<shader dir>/build/spirv/<name>.spv`. | `GPUDev.CompileShader`, `GPUDev.DisassembleSpirv` |
| **C. Validation layers** | Runs a program with `VK_LAYER_KHRONOS_validation`, parses `Validation Error/Warning/Information: [ VUID-… ]` messages (objects, MessageID, spec text, `file:line`), prints a severity summary and top VUIDs, keeps the raw output. | `GPUDev.RunWithValidation` |
| **D. Vulkan device info** | Adds a Vulkan section to GPU Information from `vulkaninfo --summary`: instance API version, layer availability, per-device vendor/type/driver/API. Failure states are explicit (`vulkaninfo` missing, no ICD, incompatible driver). | **GPU Information** action |
| **E. RenderDoc capture** | Launches a command under `renderdoccmd capture`, resolves the produced `.rdc`, offers to open it in RenderDoc, reveal it, or copy the command. No `.rdc` parsing. | `GPUDev.RenderDocCapture` |

Supporting piece: **per-profile flavor** (`CUDA` / `VULKAN` / `BOTH`). A Vulkan-only profile requires a
shader compiler and treats CUDA tools as `N/A` instead of a blocking problem; a CUDA profile keeps
the historical required/optional list and diagnostics output. Old settings without a flavor load as
`CUDA`.

## Tool resolution

All tools resolve with one order: explicit per-profile path → toolkit root (`cudaRoot` /
`vulkanSdk`) → `PATH` → well-known install locations, reporting the source of the hit. Vulkan
locations include `$VULKAN_SDK`, `/opt/vulkan-sdk*`, `/usr/local/vulkan-sdk*`, `/usr`,
`/usr/local`, `/usr/lib/vulkan-tools`; CUDA locations include `/opt/cuda*`,
`/usr/local/cuda*`, `/usr/lib/cuda`, `/usr/lib/wsl/lib` and the Windows toolkit directory. On
remote profiles this is a single shell probe per tool (15 s budget), not one ssh per candidate.

## NSYS table names: verified vs candidate

Verified (existing fixtures / historical behavior):

- `CUPTI_ACTIVITY_KIND_KERNEL` → `KERNEL`
- `CUPTI_ACTIVITY_KIND_MEMCPY` → `MEMCPY`
- `CUPTI_ACTIVITY_KIND_RUNTIME` → `CUDA_API`

Candidate, **not verified** (plausible naming, no sample yet):

- `VULKAN_API` → `API`, family Vulkan
- `VULKAN_GPU_WORK` → `GPU_WORK`, family Vulkan

## What is needed to verify the NSYS candidates

A real `.nsys-rep` captured with `nsys profile --trace=vulkan` plus its
`nsys export --type jsonlines` output. Confirm the actual table names and time/identity fields
(`start`, `end`, `globalTid`, `deviceId`, `queueId`/`streamId`, `nameId`), then promote the
matching candidates to first-class mappings in `NsysTableCatalog` and add a fixture test.

## Out of scope

- Full Vulkan compute workflow (pipeline creation, runtime debugging, frame debugging beyond
  RenderDoc capture) — a separate product-sized effort.
- CUDA → Vulkan porting or automatic source translation.
- Parsing RenderDoc `.rdc` reports.
