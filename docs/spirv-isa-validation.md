# SPIR-V / ISA disassembly adapters: validation against real tools

Status: **SPIR-V assembly is verified end-to-end. NVIDIA and AMD shader ISA remain explicit stubs,
with runtime evidence for why no honest CLI wiring exists yet.** Task: `bd` issue `gkd`.

## What the adapters promise

`SpirvDisassemblyAdapters` maps `DisassemblyTarget` to a `SpirvBinaryDisassemblyAdapter`:

| Target | Adapter | State |
|---|---|---|
| `SPIRV_ASM` | `SpirvAsmDisassemblyAdapter` | implemented: `spirv-dis <file.spv>` |
| `VULKAN_ISA` | `ExternalToolSpirvDisassemblyAdapter` | stub: no portable tool exists |
| `AMD_ISA` | `ExternalToolSpirvDisassemblyAdapter` | stub: RGA / pipeline dump not verified |
| `NV_SHADER_ISA` | `ExternalToolSpirvDisassemblyAdapter` | stub: `nvdisasm` is CUDA-only |

A stub is detected through `SpirvToolCandidate(executable, identityMarkers, installHint)`. Presence on
`PATH` is checked with `command -v`; if identity markers are declared they must also appear in
`<tool> --version` (case-insensitive). This exists because validation found a real collision:
`/usr/bin/rga` on the Linux workstation is **ripgrep-all 0.10.10**, not AMD's Radeon GPU Analyzer.
A name-only probe would have enabled the AMD path against the wrong binary.

## Environment used for validation

| Host | Details |
|---|---|
| Local workstation | Arch Linux; `spirv-dis` SPIRV-Tools v2026.4; `glslc` 2026.4 (package `1:1.4.363.0`); `spirv-val`; `llvm-objdump`; no `nvdisasm`, no RGA |
| Remote NVIDIA host `root@192.168.2.109` (reachable over `ssh -o BatchMode=yes`) | Arch Linux; 3x NVIDIA GeForce RTX 3060, driver 580.65.06; CUDA toolkit in `/opt/cuda` (`nvdisasm`, `nvcc`, `cuobjdump`, `cuda-gdb`); `spirv-dis`, `spirv-val`, `glslc`, `glslangValidator`, `nsys`, `ncu`, `vulkaninfo`; no `spirv-cross`, no RGA |

Read-only use: the host was only queried and used for `/tmp` scratch builds. No credentials, keys or
host-specific paths are committed.

## Verified: compile -> validate -> disassemble

Reproduce with the fixture pair in `src/test/resources/spirv/disasm/`:

```bash
glslc -fshader-stage=compute -O -o vector-add.spv vector-add.comp   # exit 0
spirv-val vector-add.spv                                           # exit 0, no output
spirv-dis vector-add.spv > vector-add.dis.spvasm                    # exit 0
```

Observed output (73 lines) starts with the real header and ends with `OpFunctionEnd`:

```
; SPIR-V
; Version: 1.0
; Generator: Google Shaderc over Glslang; 11
; Bound: 44
; Schema: 0
               OpCapability Shader
          %1 = OpExtInstImport "GLSL.std.450"
               OpMemoryModel Logical GLSL450
               OpEntryPoint GLCompute %4 "main" %gl_GlobalInvocationID
               OpExecutionMode %4 LocalSize 64 1 1
```

The same pipeline was repeated on the remote NVIDIA host (RTX 3060, driver 580.65.06): `glslc`,
`spirv-val` and `spirv-dis` produced the same header/entry-point/`LocalSize 64 1 1` lines. The
fixture is copied verbatim from that real run; the tests assert those lines, the full-text
`SpirvDisassemblyResult.text` passthrough, and that command construction is
`[spirv-dis, <.spv path>]` with no extra flags.

Failure behavior was also checked against real `spirv-dis` output:

| Input | Real result | Adapter behavior |
|---|---|---|
| corrupt `.spv` (not a multiple of 4) | `exit 1`, `error: file size should be a multiple of 4; file 'bad.spv' corrupt` | no text; stderr shown in the console |
| missing `.spv` | `exit 1`, `error: file does not exist 'missing.spv'` | same |

## NVIDIA shader ISA: not wired, and provably so

`nvdisasm` is installed on the remote host but is a CUDA ELF disassembler, not a Vulkan SPIR-V
disassembler:

```
$ /opt/cuda/bin/nvdisasm --version
nvdisasm: NVIDIA (R) CUDA disassembler
Copyright (c) 2005-2025 NVIDIA Corporation
...
$ /opt/cuda/bin/nvdisasm vadd.spv
nvdisasm fatal   : File vadd.spv does not appear to be an Elf file
```

It does work on CUDA output, which is why a naive name-based wiring would look plausible:

```
$ /opt/cuda/bin/nvcc -arch=sm_86 -cubin -o k.cubin k.cu
$ /opt/cuda/bin/nvdisasm -c k.cubin | head -5      # real SASS (.text._Z3addPKfS0_Pf, SHI_REGISTERS=12)
```

That is the **CUDA SASS** path, not `NV_SHADER_ISA` from `spirv-dis` output. `spirv-cross` is not
installed on either host, and no public NVIDIA CLI turns Vulkan SPIR-V into shader ISA. The adapter
therefore keeps `NV_SHADER_ISA_CANDIDATES` empty and reports:

> NVIDIA shader ISA disassembly is not available: Vulkan SPIR-V cannot be turned into NVIDIA shader
> ISA with public NVIDIA tooling: `nvdisasm` only disassembles CUDA Cubin/fatbin ELF and rejects
> `.spv`. Provide a verifiable NVIDIA Vulkan ISA disassembler on PATH to enable this adapter.

No SASS text is fabricated for the Vulkan path.

## AMD shader ISA: defined as best-effort, unverified

`rga` (Radeon GPU Analyzer CLI) and hardware are unavailable here, so **nothing about the AMD path is
verified**. Two candidate routes, both requiring identity checks and real hardware/ASIC targets:

1. **RGA CLI offline ISA dump** — RGA can compile a shader for a named `gfx` target and emit ISA
   (`--isa`). Exact flags depend on the RGA version and were not exercised; wiring it requires the
   `--version` banner to contain `Radeon GPU Analyzer` (see above: `rga` is ripgrep-all locally).
2. **Driver pipeline dump / `VK_AMD_shader_info`** — requires a live AMD driver and a capture, not a
   portable CLI.

`llvm-objdump` is not a SPIR-V disassembler either (`llvm-objdump: error: ...
not recognized as a valid object file` on both hosts), so it cannot substitute for a missing RGA.
`AMD_ISA` and `VULKAN_ISA` stay explicit stubs; the message points users at `spirv-dis` instead.

## Verification gaps

- AMD ISA: not run (no AMD GPU, no RGA, no pipeline capture). Command syntax above is a candidate
  description, not a tested invocation.
- NVIDIA Vulkan ISA: no tool exists; only CUDA SASS was demonstrated with `nvdisasm`.
- Remote paths: the remote host was used read-only for validation; no remote integration test is
  committed because CI has no such host.
- `spirv-dis` version differences: fixtures pin SPIRV-Tools v2026.4 output; tests assert stable
  semantic lines rather than exact whitespace of every instruction.

## Tests

`SpirvDisassemblyAdaptersTest` covers registry wiring, honest stub diagnostics, candidate ordering,
identity rejection of same-named look-alikes (ripgrep-all vs RGA), install hints, the real fixture
output, and real failure text. Unit tests do not invoke external tools, so CI stays hermetic.
