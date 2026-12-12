# Vulkan scope note (NSYS importer)

Status: candidate scopes for making profiler report support Vulkan-capable. Only scope A is
implemented today.

## Explicit non-goal

**No CUDA → Vulkan source migration.** The plugin does not rewrite kernels, does not compile or
disassemble SPIR-V, and adds no new external tools. Existing CUDA behavior is the compatibility
baseline: same events, kinds, lanes and labels for CUDA reports.

## Candidate scopes

| Scope | What it means | Status |
|-------|----------------|--------|
| **A. NSYS Vulkan event visibility** | Import Nsight Systems JSON Lines tables for Vulkan API / GPU work and show them in the timeline like CUDA activity. | **Implemented** (see below) |
| **B. SPIR-V compile / disasm / view** | Add a SPIR-V viewer or compile pipeline. Requires a new toolchain dependency and shader-compilation work. | Not started; out of scope for A |
| **C. Full Vulkan compute workflow** | Launch, debug and profile Vulkan compute end to end from the IDE. | Not started; large, separate project |

## What scope A implements

- `NsysEventKind` keeps `KERNEL`, `MEMCPY`, `CUDA_API` and adds generic `API` and `GPU_WORK`.
- `NsysTableCatalog` maps table names to kinds/families. CUPTI names stay first-class; unknown
  activity tables with a self-describing name (`*_API`, `*GPU_WORK*`, `*KERNEL*`, `*MEMCPY*`)
  are surfaced with a generic kind and a `table` detail instead of being silently dropped.
- Names/lanes are derived from the table family (CUDA / Vulkan / generic), so CUDA lane strings
  are unchanged and Vulkan lanes read `Vulkan API · thread N` or `GPU N · queue N`.
- Malformed, inverted, negative or unrelated rows are ignored exactly as before.
- Timeline colors and an event-kind legend no longer assume CUDA-only vocabulary.

## Table names: verified vs candidate

Verified (existing fixtures / historical behavior):

- `CUPTI_ACTIVITY_KIND_KERNEL` → `KERNEL`
- `CUPTI_ACTIVITY_KIND_MEMCPY` → `MEMCPY`
- `CUPTI_ACTIVITY_KIND_RUNTIME` → `CUDA_API`

Candidate, **not verified** (plausible naming, no sample yet):

- `VULKAN_API` → `API`, family Vulkan
- `VULKAN_GPU_WORK` → `GPU_WORK`, family Vulkan

## What is needed to verify candidates

A real `.nsys-rep` captured with `nsys profile --trace=vulkan` plus its
`nsys export --type jsonlines` output. Confirm the actual table names and time/identity fields
(`start`, `end`, `globalTid`, `deviceId`, `queueId`/`streamId`, `nameId`), then promote the
matching candidates to first-class mappings in `NsysTableCatalog` and add a fixture test.
