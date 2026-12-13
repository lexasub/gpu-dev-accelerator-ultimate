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
| **B. SPIR-V compile / disassemble** | Compiles the current GLSL/HLSL shader to SPIR-V (`glslc`, fallback `glslangValidator`), validates with `spirv-val`, disassembles `.spv` with `spirv-dis`. Stage comes from the extension, a stage suffix (`tri.frag.glsl`) or `#pragma shader_stage`. Output lands in `<shader dir>/build/spirv/<name>.spv`. Vendor ISA targets (`VULKAN_ISA`, `AMD_ISA`, `NV_SHADER_ISA`) are honest stubs — see [`spirv-isa-validation.md`](spirv-isa-validation.md) for what was validated and why no CLI can be wired yet. | `GPUDev.CompileShader`, `GPUDev.DisassembleSpirv` |
| **C. Validation layers** | Runs a program with `VK_LAYER_KHRONOS_validation`, parses `Validation Error/Warning/Information: [ VUID-… ]` messages (objects, MessageID, spec text, `file:line`), prints a severity summary and top VUIDs, keeps the raw output. | `GPUDev.RunWithValidation` |
| **D. Vulkan device info** | Adds a Vulkan section to GPU Information from `vulkaninfo --summary`: instance API version, layer availability, per-device vendor/type/driver/API. Failure states are explicit (`vulkaninfo` missing, no ICD, incompatible driver). | **GPU Information** action |
| **E. RenderDoc capture** | Launches a command under `renderdoccmd capture`, resolves the produced `.rdc`, offers to open it in RenderDoc, reveal it, or copy the command. No `.rdc` parsing. | `GPUDev.RenderDocCapture` |
| **F. Graphics debugger providers** | Vendor-neutral `vulkanDebuggerProvider` extension point: each provider declares a stable id, display name, tool detection with a user-facing reason, `launch`, and `openCapture`. RenderDoc is the only bundled implementation (a thin adapter over the capture service and command builder); AMD RGP only has the interface slot. With no provider installed the actions show every reason and the install hint instead of failing. | `GPUDev.DebugVulkanFrame`, `GPUDev.OpenVulkanCapture` |

Supporting piece: **per-profile flavor** (`CUDA` / `VULKAN` / `BOTH`). A Vulkan-only profile requires a
shader compiler and treats CUDA tools as `N/A` instead of a blocking problem; a CUDA profile keeps
the historical required/optional list and diagnostics output. Old settings without a flavor load as
`CUDA`.

## Debugger providers

`com.jakubjirak.gpudev.ultimate.vulkanDebuggerProvider` is the GUI/frame-debugging seam. A provider
supplies a stable `id`, a `displayName`, `availability(project)` (tool detection plus a reason shown
verbatim when the tool is missing), `launch(request)` and `openCapture(file)`. Registration order
wins; `VulkanDebuggerRegistry` turns a provider that throws into an unavailable entry and reports
every reason when nothing can run, so a machine without a debugger sees an actionable notification
instead of an exception.

Bundled: `RenderDocDebuggerProvider` — a thin adapter that delegates capture to
`RenderDocCaptureService` and command lines to `RenderDocCommandBuilder`, which keeps it aligned with
the older `GPUDev.RenderDocCapture` action. Not implemented: AMD RGP (interface slot only; no stub).

## Tool resolution

All tools resolve with one order: explicit per-profile path → toolkit root (`cudaRoot` /
`vulkanSdk`) → `PATH` → well-known install locations, reporting the source of the hit. Vulkan
locations include `$VULKAN_SDK`, `/opt/vulkan-sdk*`, `/usr/local/vulkan-sdk*`, `/usr`,
`/usr/local`, `/usr/lib/vulkan-tools`; CUDA locations include `/opt/cuda*`,
`/usr/local/cuda*`, `/usr/lib/cuda`, `/usr/lib/wsl/lib` and the Windows toolkit directory. On
remote profiles this is a single shell probe per tool (15 s budget), not one ssh per candidate.

## NSYS table names: verified vs candidate

Verified against a real `nsys profile --trace=vulkan` → `nsys export --type=jsonlines` run
(NSYS 2026.3.2.476, export schema 3.28.0, NVIDIA RTX 3060 / driver 580.65.06, 2026-12-13):

- `CUPTI_ACTIVITY_KIND_KERNEL` → `KERNEL`
- `CUPTI_ACTIVITY_KIND_MEMCPY` → `MEMCPY`
- `CUPTI_ACTIVITY_KIND_RUNTIME` → `CUDA_API`
- `VULKAN_API` → `API`, family Vulkan
- `VULKAN_WORKLOAD` → `GPU_WORK`, family Vulkan

Candidate, **not verified** (plausible naming, no sample yet):

- `VULKAN_GPU_WORK` → `GPU_WORK`, family Vulkan (backward-compatible alias; inference also accepts
  `*WORKLOAD*` and `*GPU_WORK*` variants, marked unverified)

Table names are matched after trimming whitespace and upper-casing. Non-activity Vulkan tables in
the verified export (`VULKAN_MEMORY_OPERATION`, `VULKAN_MEMORY_TYPES`,
`VULKAN_PIPELINE_STAGE_EVENTS`, `VULKAN_PIPELINE_CREATION_EVENTS`) have no `start`/`end` range and
are intentionally not mapped.

## What is still needed to verify

A real `.nsys-rep` captured on RADV/AMDVLK over its Vulkan layer, exported with
`nsys export --type jsonlines`. Confirm the table names, the time/identity fields (`start`, `end`,
`globalTid`, `deviceId`/`gpu`, `queueId`/`contextId`, `nameId`) and whether the Vulkan layer is
present at all. Until that run exists, the Vulkan mappings are proven for NVIDIA only; see
`docs/qa/nsys-vulkan-tables-2026-12-13.md` for the evidence and the open AMD gap.

## Out of scope

- Full Vulkan compute workflow (pipeline creation, runtime debugging, frame debugging beyond
  RenderDoc capture) — a separate product-sized effort.
- CUDA → Vulkan porting or automatic source translation.
- Parsing RenderDoc `.rdc` reports.
