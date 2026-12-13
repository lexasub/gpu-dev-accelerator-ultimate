# Vulkan QA on AMD (RADV/AMDVLK) and Intel (ANV): BLOCKED at hardware availability

- Task: `gpu-dev-accelerator-ultimate-j5c`
- Verdict: **BLOCKED** — no AMD or Intel Vulkan device is reachable from either host this session
  is allowed to touch. No AMD/Intel result is claimed, and none is fabricated.
- Date: 2026-12-13 (session local, UTC+03:00)
- Procedure followed: `docs/qa/vulkan-e2e-2026-12-12.md` (checks 2–4) and
  `docs/qa/nsys-vulkan-tables-2026-12-13.md` (Vulkan trace tables)
- Hosts checked: **this VM** (local) and **`root@192.168.2.109`** (the established NVIDIA QA host)
- Access policy: `ssh -o BatchMode=yes -o ConnectTimeout=8`. The remote was queried read-only; the
  only writes were scratch files in `/tmp` (created and deleted in the same session, see *Cleanup*).
  Nothing was installed, renamed, enabled or upgraded on either host.

## Verdict matrix

| # | Check | AMD (RADV/AMDVLK) | Intel (ANV) |
|---|-------|-------------------|-------------|
| 1 | Vendor device reachable | **BLOCKED** — no AMD GPU on either host | **BLOCKED** — no Intel GPU on either host |
| 2 | Validation layer run + VUID parsing | **BLOCKED** (no device; no layer installed locally) | **BLOCKED** (same) |
| 3 | `vulkaninfo --summary` parsing | **BLOCKED** — forced AMDVLK ICD reports `Found no drivers!` | **BLOCKED** — forced ANV ICD reports `Failed to detect any valid GPUs` |
| 4 | `glslc` / `spirv-val` / `spirv-dis` | **PASS (device-free, local)** — see below; no driver in the loop | **PASS** (identical toolchain, same run) |
| 5 | NSYS Vulkan trace (`VULKAN_API` / `VULKAN_WORKLOAD`) | **BLOCKED** — no AMD GPU, and `nsys` exists only on the NVIDIA host | **BLOCKED** (same) |

Check 4 passes because the SPIR-V toolchain never touches a Vulkan driver; it does **not** satisfy
`j5c`, whose acceptance criteria are per-vendor driver/ICD evidence, parser fixes and docs. The
issue therefore stays open.

## Host 1 — local VM (no Vulkan device at all)

```
$ lspci -nn | grep -iE 'vga|3d|display'
00:01.0 VGA compatible controller [0300]: Red Hat, Inc. Virtio 1.0 GPU [1af4:1050] (rev 01)

$ cat /sys/class/drm/card1/device/uevent
DRIVER=virtio-pci
PCI_CLASS=30000
PCI_ID=1AF4:1050
PCI_SLOT_NAME=0000:00:01.0

$ lsmod | grep -iE 'virtio_gpu|amdgpu|radeon|i915|xe|nvidia'
virtio_gpu            118784  2
virtio_dma_buf         12288  1 virtio_gpu

$ vulkaninfo --summary
MESA: info: could not get caps: Function not implemented
ERROR: [Loader Message] Code 0 : setup_loader_term_phys_devs:  Failed to detect any valid GPUs in the current config
ERROR ... vkEnumeratePhysicalDevices failed with ERROR_INITIALIZATION_FAILED

$ vkcube --c 1
Do you have a compatible Vulkan installable client driver (ICD) installed?

$ ls /usr/share/vulkan/explicit_layer.d/ /etc/vulkan/explicit_layer.d/
ls: ... No such file or directory      (no validation layer manifest anywhere)
```

Installed software that only *looks* ready:

```
$ ls /usr/share/vulkan/icd.d/
intel_hasvk_icd.json   intel_icd.json   nvidia_icd.json
$ pacman -Q vulkan-tools vulkan-intel mesa glslang spirv-tools vulkan-validation-layers vulkan-radeon
vulkan-tools 1.4.363.0-1
vulkan-intel 1:26.3.1-3          # ANV ICD present, no Intel GPU behind it
mesa 1:26.3.1-3
glslang 1:1.4.363.0-1
spirv-tools 1:1.4.363.0-1
error: package 'vulkan-validation-layers' was not found
error: package 'vulkan-radeon' was not found
```

Forcing the Intel ICD changes nothing — there is no Intel display device, and the box has no
`/dev/dri` node other than the virtio one:

```
$ VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/intel_icd.json vulkaninfo --summary
MESA: info: could not get caps: Function not implemented
ERROR ... Failed to detect any valid GPUs in the current config ... ERROR_INITIALIZATION_FAILED
```

There is also no software fallback (no `lvp`/lavapipe ICD, no `libvulkan_lvp.so`), so even a
vendor-neutral run on a non-NVIDIA device is impossible here.

## Host 2 — `root@192.168.2.109` (NVIDIA-only, with a dead AMD ICD)

```
$ hostname; uname -r
archlinux
6.18.59-1-lts

$ lspci -nn | grep -iE 'vga|3d|display'
03:00.0 VGA compatible controller [0300]: NVIDIA Corporation GA106 [GeForce RTX 3060 Lite Hash Rate] [10de:2504] (rev a1)
83:00.0 VGA compatible controller [0300]: NVIDIA Corporation GA106 [GeForce RTX 3060 Lite Hash Rate] [10de:2504] (rev a1)
84:00.0 VGA compatible controller [0300]: NVIDIA Corporation GA106 [GeForce RTX 3060 Lite Hash Rate] [10de:2504] (rev a1)

$ vulkaninfo --summary   (Devices section)
GPU0/GPU1/GPU2: vendorID = 0x10de, driverID = DRIVER_ID_NVIDIA_PROPRIETARY,
                driverName = NVIDIA, driverInfo = 580.65.06, apiVersion = 1.4.312
```

Platform check for an Intel iGPU: the machine is a Xeon E7 v4 / C610 (Broadwell-EP) board
(`00:00.0 ... Xeon E7 v4 ... DMI2 [8086:6f00]`, `00:1f.0 ... C610/X99 LPC [8086:8d44]`). That
chipset generation has **no integrated GPU**, so Intel ANV cannot be exercised by enabling anything
here.

AMD userspace is partially present, hardware is not:

```
$ ls -l /usr/lib/amdvlkpro64.so
-rw-r--r-- 1 root root 111824744 Nov 30  2024 /usr/lib/amdvlkpro64.so
$ ls /usr/share/vulkan/icd.d/
amd_pro_icd64.json.disabled     # points at /usr/lib/amdvlkpro64.so, api_version 1.3.280
nvidia_icd.json
$ ls /usr/lib/libvulkan_radeon.so /usr/lib/libvulkan_amdvlk.so
ls: cannot access ... No such file or directory   (both missing)
$ lsmod | grep -iE 'amdgpu|radeon|i915|xe'
(no amd/intel kernel modules loaded)
$ ls /dev/dri/
by-path  card0          # NVIDIA nodes only
$ pacman -Q amdvlk vulkan-radeon vulkan-intel
error: package 'amdvlk' was not found
error: package 'vulkan-radeon' was not found
error: package 'vulkan-intel' was not found
```

The decisive experiment (read-only: environment override only, the manifest was **left**
`.disabled` and no file was touched) — load the AMDVLK Pro ICD and see what it enumerates:

```
$ VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/amd_pro_icd64.json.disabled vulkaninfo --summary
rc=1
--- stderr
ERROR: [Loader Message] Code 0 : vkCreateInstance: Found no drivers!
Cannot create Vulkan instance.
This problem is often caused by a faulty installation of the Vulkan driver or attempting to use a GPU
that does not support Vulkan.
ERROR at ...vulkaninfo.h:627:vkCreateInstance failed with ERROR_INCOMPATIBLE_DRIVER
--- stdout bytes: 0
```

The library resolves cleanly (`ldd /usr/lib/amdvlkpro64.so` → no "not found"), so this is not a
broken ICD install: it is an ICD with **zero AMD PCI devices** behind it. That is the blocker in one
line — the AMD/Intel gap is hardware, not userspace.

Incidental confirmation of a parser path: this exact output is classified by
`VulkanInfoParser.KNOWN_FAILURES` (`"Found no drivers"` → `NO_DRIVER`, matched before
`ERROR_INCOMPATIBLE_DRIVER`), i.e. the plugin would report "no driver" rather than a generic error.

## What was actually executed (device-free only)

### SPIR-V compile / validate / disassemble — local, PASS

Identical commands to check 2 of `vulkan-e2e-2026-12-12.md`, in `/tmp/opencode/j5c`:

```
$ glslc -fshader-stage=vert t.vert -o t.spv
glslc rc=0 size=752
$ spirv-val t.spv
spirv-val rc=0
$ spirv-dis t.spv | head -6
; SPIR-V
; Version: 1.0
; Generator: Google Shaderc over Glslang; 11
; Bound: 21
; Schema: 0
               OpCapability Shader
```

Toolchain versions on this host: `glslc 2026.4`, `spirv-val`/`spirv-dis` SPIRV-Tools v2026.4
(package `1:1.4.363.0`), `vulkaninfo` 1.4.363, `vulkan-tools 1.4.363.0-1`, `mesa 1:26.3.1-3`.
This is vendor-neutral and driver-free — it would behave the same on RADV/ANV, and is therefore not
AMD/Intel evidence.

### Validation-layer "layer missing" path — negative control, device-free

The local host has no layer manifest, which lets the **failure** path be exercised with the real
loader (no GPU required, the error is raised before device enumeration):

```
$ VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation VK_LOADER_DEBUG=error,warn vulkaninfo --summary
WARNING: [Loader Message] Code 0 : env var 'VK_INSTANCE_LAYERS' defined and adding layers "VK_LAYER_KHRONOS_validation"
ERROR:   [Loader Message] Code 0 : Layer "VK_LAYER_KHRONOS_validation" was not found but was requested by env var VK_INSTANCE_LAYERS!
```

`VulkanValidationParser.layerMissing()` matches this line (`LAYER_NAME` present **and**
`LAYER_FAILURE` = "not found"), so the plugin reports a missing layer instead of an empty report.
Note this is the *negative* control: the positive path (layer inserted, VUIDs parsed) still needs a
real device, which neither host has for AMD/Intel.

### Not run, and why

- Validation-layer run with `vkcube` on AMD/Intel — no device (matrix rows 2–3).
- `vulkaninfo --summary` device parsing on RADV/ANV — no device; only the synthetic fixtures in
  `VulkanFixtures.kt` cover those vendor strings (see assumptions below).
- NSYS Vulkan trace on AMD/Intel — `nsys` is installed **only** on the NVIDIA host
  (`NVIDIA Nsight Systems 2026.3.2.476`); that host has no AMD/Intel GPU, and neither host has both.
- `./gradlew test --offline --tests 'com.gpudev.gpu.vulkaninfo.*'` — could not be run in this
  session: the Gradle daemon would not start (`Could not receive a message from the daemon`,
  reproducible with and without `--no-daemon`, while `./gradlew --version` succeeds). Environment
  issue, unrelated to Vulkan; the parser claims below are therefore from code reading, not a test
  run.

## Provisioning ask (what must exist before `j5c` can run)

1. **AMD host** — any GCN/RDNA GPU (RX 5000/6000/7000 dGPU, or a Ryzen APU), with:
   - `amdgpu` kernel module loaded and a `/dev/dri/renderD*` node;
   - **RADV** via `vulkan-radeon` (primary target: `driverName = radv`, `driverInfo = Mesa <ver>`) —
     and, for the AMDVLK half of the acceptance criteria, `amdvlk` as a second run selected with
     `VK_ICD_FILENAMES` (do not rely on both being enabled at once).
2. **Intel host** — Gen9+ iGPU (Skylake and newer) or an Arc dGPU, with `vulkan-intel` (ANV).
   `intel_hasvk` covers Gen7.5–8 (Broadwell/Braswell) if that is what is on offer.
   Note: the existing QA box's Xeon E7 v4 board cannot provide this; a desktop/NUC/Arc host is needed.
3. **Tooling on whichever host is provided** (read-only SSH with `BatchMode=yes`, same policy as
   `192.168.2.109`): `vulkan-tools` (`vulkaninfo`, `vkcube`), `vulkan-validation-layers`
   (`VK_LAYER_KHRONOS_validation`), `glslang`/`shaderc` (`glslc`), `spirv-tools`
   (`spirv-val`, `spirv-dis`), and `xvfb` for headless WSI.
4. **NSYS decision** — either confirm that `nsys --trace=vulkan` collects `VULKAN_API`/
   `VULKAN_WORKLOAD` on RADV/ANV (unverified; see assumption 6), or provide one host that carries an
   NVIDIA GPU **and** an AMD/Intel GPU so the trace can be taken on the same machine, or explicitly
   scope the NSYS check to NVIDIA only.
5. A VM is acceptable only with real GPU passthrough: AMD dGPU passthrough is routine; Intel iGPU
   passthrough needs GVT-g/SR-IOV (Gen12+) and is not worth the effort — prefer bare metal.

Nothing about the plugin needs to change to *become* runnable; this is purely missing hardware.

## Ready-to-run command set once hardware exists

```sh
# 0. inventory + which ICD actually served the device
lspci -nn | grep -iE 'vga|3d|display'
ls -1 /usr/share/vulkan/icd.d/
vulkaninfo --summary | sed -n '/^Devices:/,$p'          # expect driverName radv | amdvlk | Intel

# 1. force a specific vendor ICD (AMD: RADV vs AMDVLK; Intel: ANV)
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/radeon_icd.x86_64.json vulkaninfo --summary
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/amd_icd64.json          vulkaninfo --summary
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/intel_icd.x86_64.json   vulkaninfo --summary

# 2. validation layer: prove insertion, then look for VUIDs
VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation VK_LOADER_DEBUG=layer \
  timeout 20 xvfb-run -a vkcube --c 2 > vkcube.out 2> vkcube.err; echo "rc=$?"
grep -iE "VUID|Validation Error|Validation Warning" vkcube.err      # expect (none) on a clean run
grep -i "Inserted device layer" vkcube.err                          # proves the layer loaded

# 3. a VUID-positive control (only if a non-empty report must be demonstrated)
VK_INSTANCE_LAYERS=VK_LAYER_KHRONOS_validation \
VK_KHRONOS_VALIDATION_REPORT_FLAGS=error,warn \
  sh -c 'your-deliberately-invalid-sample'   # or run vulkaninfo under the layer and keep whatever it emits

# 4. SPIR-V chain (vendor-neutral, but run it on the AMD/Intel host for version parity)
glslc -fshader-stage=vert t.vert -o t.spv && spirv-val t.spv && spirv-dis t.spv | head -12

# 5. NSYS (only if nsys is available and Vulkan tracing is supported on that GPU)
nsys profile --trace=vulkan -o /tmp/j5c/vk --force-overwrite true xvfb-run -a vkcube --c 3
nsys export --type json --output /tmp/j5c/vk.json /tmp/j5c/vk.nsys-rep
python3 -c "import json,sys;print(sorted({json.loads(l).get('type') for l in open('/tmp/j5c/vk.json') if l.strip()}))"
```

Record for each vendor: driver name/ID (`driverName`, `driverID`, `driverInfo`), ICD manifest path,
loader version, validation-layer version, `glslc`/SPIRV-Tools versions, plus the raw outputs.

## Code assumptions to revisit on AMD/Intel (reading only — no source changed)

1. **`VulkanVendor.decodeDriverVersion` non-NVIDIA branch** (`VulkanVendor.kt`, the
   `if (vendorId != NVIDIA) decodeApiVersion(...)` path) assumes the generic
   `VK_MAKE_VERSION` 10/10/12 layout for AMD and Intel. That is correct for RADV/ANV (Mesa packs its
   release version that way) and for AMDVLK, but the branch is only reached when `vulkaninfo` prints a
   **bare packed** number (i.e. the loader could not query `VK_KHR_driver_properties`). Every AMD/Intel
   fixture uses an already-dotted value (`24.1.0`, `24.0.9`), so this branch has **no vendor-specific
   test coverage** — one real packed RADV/ANV capture would close it.
2. **`VulkanDevice` has no `driverID`/`driverName` fields** (`VulkanInfo.kt`). The parser drops those
   lines entirely (`grep driverID` in `gpu/vulkaninfo/` → nothing). Consequence on AMD: RADV and
   AMDVLK both resolve to `vendorLabel = "AMD"` from `vendorID = 0x1002`, and on a host with both
   ICDs enabled the summary cannot say which device belongs to which driver. Today only `driverInfo`
   ("Mesa 26.3.1" vs an AMDVLK version) and the `deviceName` parentheses hint at it. This is the most
   likely UX change `j5c` will ask for; it is not a bug on NVIDIA, where one vendor = one driver.
3. **`VulkanInfoParser` assumes loader-neutral formatting.** `GPU<N>:` headers, `key = value` fields
   and `PHYSICAL_DEVICE_TYPE_*` values come from `vulkaninfo` itself, not from the driver, so RADV/ANV
   output should parse unchanged; `INTEGRATED_GPU` is already mapped (`VulkanDeviceType`). The real
   risk is diagnostic noise: ANV prints `MESA-INTEL: warning: ... FINISHME: ...` on stderr, which is
   tolerated (a fixture already contains exactly that line), but an ANV "no device" error is not in
   `KNOWN_FAILURES` and would surface as `UNKNOWN` plus the first diagnostic line rather than a
   specific kind. Cosmetic, worth confirming on the real host.
4. **Validation-layer detection is vendor-neutral by construction** (`VulkanValidationLayers.kt`
   probes `/usr/share/vulkan/explicit_layer.d`, `/etc/vulkan/explicit_layer.d`,
   `/usr/local/share/vulkan/explicit_layer.d`, then any SDK root) — the Khronos layer is the same
   binary for RADV/ANV/NVIDIA, so no path change is expected. Two things to re-check on the real
   hosts: the layer must be installed at all (`vulkan-validation-layers` on Arch is a separate
   package and was **absent** on the local VM), and AMD/Intel runs may emit VUIDs in areas NVIDIA
   never hits (`VK_KHR_surface`/WSI, device-feature VUIDs). The VUID regex is text-shaped
   (`VUID-...`), so new message shapes are the only real risk.
5. **SPIR-V ISA targets remain stubs** (`SpirvDisassemblyAdapters.kt`): `AMD_ISA_CANDIDATES` is
   empty and the stub diagnostic literally says "until AMD tooling/hardware is available"
   (`docs/spirv-isa-validation.md`, task `gkd`). `j5c` does not require ISA disassembly, but an AMD
   host is exactly the machine that could unblock it (RGA vs pipeline dump — note the documented
   `rga`-is-ripgrep-all collision, so identity markers, not names, must decide).
6. **NSYS Vulkan table names** (`NsysTableCatalog.kt`): `VULKAN_API` → `API` and `VULKAN_WORKLOAD` →
   `GPU_WORK` are verified only against an NVIDIA 2026.3.2 export; the file's own KDoc says no
   RADV/AMDVLK export has ever been captured. Vulkan interception in `nsys` is loader-level, so the
   table names should be identical on RADV/ANV — but GPU-side rows are a different matter, and
   whether `nsys` collects Vulkan GPU activity on a non-NVIDIA GPU at all is **unknown**. If it
   yields `VULKAN_API` only, `NsysTableCoverage` will emit its "no Vulkan activity" diagnostic, and
   that path is currently not wired to the UI (per `docs/qa/nsys-vulkan-tables-2026-12-13.md`).
7. **Tool resolution is vendor-neutral** (`VulkanTool` enum: `glslc`, `glslangValidator`, `spirv-dis`,
   `spirv-val`, `vulkaninfo`, `renderdoccmd`; roots in `VulkanKnownLocations`). No AMD- or
   Intel-specific binary is expected or probed, which is correct for checks 2–4 — AMD/Intel hosts
   install the same packages, usually in `/usr/bin`, so the known-location probe simply falls through
   to PATH as it did for `nsys`/`ncu` on the NVIDIA host.

## Cleanup

Local scratch `/tmp/opencode/j5c` (shader, `.spv`) is disposable and outside the repo. On the remote,
`/tmp/j5c-amdvlk.out` and `/tmp/j5c-amdvlk.err` were created by the forced-ICD probe and removed in the
same command (`cleaned`); nothing else was written. `amd_pro_icd64.json.disabled` was not renamed or
enabled, and no package was installed on either host.

## Bottom line

`j5c` cannot be satisfied from this session: the VM is a virtio-GPU guest with no Vulkan device, and
`192.168.2.109` is a 3× RTX 3060 box whose only AMD artifact is an orphaned AMDVLK Pro ICD
(`/usr/lib/amdvlkpro64.so`, manifest `.disabled`) that provably enumerates **no drivers**. The blocker
is hardware; the ask is one AMD host (RADV, plus AMDVLK for the second pass) and one Intel ANV host,
with the same read-only tooling as the existing QA host.
