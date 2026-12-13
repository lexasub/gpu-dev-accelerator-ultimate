# NSYS Vulkan tables: real NVIDIA export evidence (2026-12-13)

- Task: `gpu-dev-accelerator-ultimate-mwb`
- Code under test: `NsysTableCatalog` from `c291c92`, hardened in the working tree
- Capture date: 2026-12-13 (session local, UTC+03:00)
- Host: Arch Linux, 3× NVIDIA GeForce RTX 3060, driver 580.65.06, Vulkan instance 1.4.363
- Access: `ssh -o BatchMode=yes -o ConnectTimeout=8 root@<test-host> '<cmd>'`
- Host policy: read-only; artifacts stayed under `/tmp/gpudev-nsys-vk-1129` on the host and are
  not copied into the repository except as the trimmed fixture below.

## Verdict

The table names and columns already handled by `NsysTableCatalog` are confirmed by a **fresh real
export**, not only by the NVIDIA-produced export from `c291c92`:

| Claim | Result |
|-------|--------|
| `VULKAN_API` exists and has `start`/`end` | PROVEN |
| `VULKAN_WORKLOAD` exists and has `start`/`end` | PROVEN |
| API rows use `globalTid` / `nameId` / `correlationId` | PROVEN |
| GPU rows use `gpu` / `contextId` / `nameId` / `correlationId` | PROVEN |
| Case/whitespace-tolerant lookup and alias handling | PROVEN by unit tests (`NsysTableCatalogTest`) |
| Absent-Vulkan diagnostics logic | PROVEN by unit tests (`NsysTableCoverage`); **not yet wired** (see below) |
| RADV / AMDVLK export parses | **NOT PROVEN — no AMD hardware available** |

## Capture

```sh
xvfb-run -a nsys profile --trace=vulkan --sample=none --cpuctxsw=none \
  --force-overwrite=true -o vk vkcube --c 3
nsys export --type=jsonlines --force-overwrite=true -o vk.jsonl vk.nsys-rep
```

- `nsys --version`: `NVIDIA Nsight Systems version 2026.3.2.476-263238834031v0`
- Export metadata: `EXPORT_PRODUCT_VERSION=2026.3.2.476`, `EXPORT_SCHEMA_VERSION=3.28.0`
- Export size: 4383 JSON Lines records.
- Capture metadata: `CAPTURE_EVENT_TYPE=Vulkan`, `VULKAN_OPTIONS:COLLECT_GPU_WORKLOAD=true`.

Table counts in the export (only the activity-relevant rows):

| Table | Rows | Mapped? |
|-------|------|---------|
| `VULKAN_API` | 87 | yes → `API` |
| `VULKAN_WORKLOAD` | 4 | yes → `GPU_WORK` |
| `VULKAN_MEMORY_OPERATION` | 18 | no (`start`/`end` absent) |
| `VULKAN_MEMORY_TYPES` | 18 | no (no timing columns) |
| `VULKAN_PIPELINE_STAGE_EVENTS` | 2 | no (`start`/`end` absent) |
| `VULKAN_PIPELINE_CREATION_EVENTS` | 1 | no (`start`/`end` absent) |

Observed columns, exactly as emitted:

```json
{"correlationId":4,"end":420051039,"eventClass":53,"globalTid":295190854924666,
 "id":37,"interfaceAddress":94773440170560,"nameId":967,"start":420016773,"table":"VULKAN_API"}
{"contextId":2,"correlationId":4,"end":420068695,"endCorrelationId":4,"eventClass":54,
 "globalTid":295190854107136,"gpu":0,"nameId":967,"start":420066774,"table":"VULKAN_WORKLOAD"}
```

`nameId` resolves through `StringIds` (`967 = vkQueueSubmit`). `VULKAN_API` rows also carry
`contextId`, `interfaceAddress` and zero-duration marker rows
(`945 = "Vulkan profiling started"`, `980 = "Vulkan profiling finished"`); the
`end == start` rows are valid and should not be dropped.

## Fixture

`src/test/resources/nsys-vulkan-2026.3.2-nvidia-trimmed.jsonl` contains **verbatim lines copied
from this export** (StringIds, the relevant `META_DATA_EXPORT`/`META_DATA_CAPTURE` lines, 3 API
rows and 2 workload rows). It is a trim, not a hand-written reconstruction. The older
`nsys-vulkan.jsonl` fixture from `c291c92` stays as-is; its values are synthetic and only its
verified-name assertion is meaningful.

## Defect found: 64-bit `globalTid` is truncated in the lane label

`ProfilerReportImportService.eventLane` reads `globalTid` with the `Int` helper:

```kotlin
"${mapping.family.displayName} API · thread ${record.int("globalTid") ?: 0}"
```

Real Vulkan rows carry `globalTid = 295190854107136` (64-bit). Gson 2.10.1 truncates it via
`asInt()` to `2046820352` (verified with a standalone JVM check), so the lane reads
`Vulkan API · thread 2046820352` instead of the real id. CUDA rows use small ids and are
unaffected in practice, but the CUDA output is also only correct by accident of magnitude.
Fix: read every lane identity with `record.long(...)` in `eventLane`.

## Defect found: no Vulkan-specific "tables absent" diagnostic

`NsysJsonLinesParser` only emits "NSYS report contains no supported GPU or API activity events."
A user who imported a CUDA-only export and a user whose Vulkan layer was not injected see the same
message. `NsysTableCoverage` now derives a precise message from table names + capture metadata
(pure, unit-tested): Vulkan tracing requested but no `VULKAN_API`/`VULKAN_WORKLOAD`, or Vulkan
tables present but none is an activity table. Wiring it is a two-line change in
`NsysJsonLinesParser.parse` (a file outside this task's ownership list):

```kotlin
val seenTables = mutableSetOf<String>()          // first pass: seenTables += table
...
diagnostics.addAll(NsysTableCoverage.diagnostics(seenTables, metadata))
```

## Open: AMD / RADV / AMDVLK

The only reachable host has NVIDIA GPUs (`vendorID 0x10de`, driver 580.65.06). There is **no
RADV/AMDVLK/Mesa hardware or ICD** in this environment, so no honest AMD capture can be produced
here. The catalog is hardened against naming/version drift (case/whitespace normalization,
`*WORKLOAD*` inference, non-activity tables ignored) but that is risk reduction, not AMD proof.
Acceptance criterion "captured export from a non-NVIDIA driver" remains **unmet**; it needs a
Mesa/RADV or AMDVLK host running `nsys profile --trace=vulkan` and the same export/parse check.
