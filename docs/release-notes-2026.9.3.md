# Release notes draft — 2026.9.3

> **DRAFT — not published; version stays 2026.9.2.**
> Nothing in this file authorises a version bump, tag, push, Marketplace upload or release.
> `gradle.properties:2` is still `pluginVersion = 2026.9.2`, `README.md:3` still shows the
> 2026.9.2 badge, and `plugin.xml:78` still tops out at `<h3>2026.9.2</h3>` — all intentional.
> The 2026.9.2 Marketplace moderation state is unverified (`docs/release-readiness-2026.9.3.md`
> §6.4, §8 G13), so the next upload must not be assumed.

## Provenance

| Item | Value | Source |
| --- | --- | --- |
| Tree | `main` @ `3abe1e6` (`fix(debug): align cuda-gdb MI/DAP with real 12.9 output`) | `git rev-parse --short HEAD` |
| Tag baseline | `v2026.9.2` → `39d9a2f` | `git log -1 v2026.9.2`; readiness §6.1 |
| Commits since tag | 49 | `git rev-list --count v2026.9.2..HEAD` |
| Current version | `2026.9.2`, since-build `253`, platform `2025.3`, Java 21 | `gradle.properties:2-6` |
| Green CI run | `49141599325` on `3abe1e6` | GitHub Actions; readiness §11 |
| Release line remote | `lexasub` (`origin` is 89 commits behind) | readiness §6.1 |
| Feature source of truth | `CHANGELOG.md:3-21` (`[Unreleased]`) | this repo |

---

# Part 1 — GitHub release body

> Paste the block below as the release body (`gh release create … --notes-file`).
> Remove the first line (`> DRAFT …`) at release time, and refresh the verification/QA
> status if the gates in Part 3 closed after this draft was written.

---

> **DRAFT — not published; version stays 2026.9.2.** Remove this line before publishing.

## 2026.9.3 — cuda-gdb over DAP, a native CUDA focus tree, and profiling from the IDE

This release makes CUDA debugging a first-class IDE workflow. Source-level debugging runs on a
real `cuda-gdb` through the Debug Adapter Protocol, a second native surface renders the CUDA
kernel → block → warp → lane focus tree from a `cuda-gdb` MI session, and Nsight Compute/Systems
can be launched from a dialog with the resulting report imported automatically. Vulkan graphics
debugging gains a vendor-neutral provider extension point with a bundled RenderDoc adapter.

**This release raises the minimum IDE to IntelliJ Platform 2025.3 (build 253) on Java 21.**
See *Upgrade notes* first: users on 2023.2–2025.2 stay on 2026.9.2 and will not receive this
update.

### What's new

#### CUDA debugging over DAP

- A `cuda-gdb --interpreter=mi2` → DAP adapter ships with the plugin and is driven from IntelliJ
  IDEA/OpenIDE through the optional LSP4IJ plugin.
- Launch, or attach by PID with a **GPU attach process picker**: processes are discovered locally
  and over the plugin SSH backend (`ps`, `nvidia-smi`), listed GPU-first, and the picker fills the
  PID and copies the LSP4IJ `{"pid":N}` attach JSON.
- Line, conditional, hit-count and log breakpoints; stepping; threads; stack; expandable variables
  with `setVariable`; `evaluate`; `readMemory`; `disassemble`; CUDA/host exception filters
  (`cuda`, `cuda-memory`, `cuda-api`, `host-signals`, `cpp-throw`); terminate.
- Shared-filesystem SSH profiles run the adapter and `cuda-gdb` on the remote host with
  local↔remote path mapping. CLion's default SSH toolchain without a shared filesystem is
  refused up front with an explanation.
- New **CUDA GDB** run configuration with launch/attach modes, startup presets and local or
  shared-FS remote execution.

#### Native CUDA focus tree

- The **GPU CUDA Debug** tool window drives its own `cuda-gdb --interpreter=mi2` session and shows
  kernels → blocks → warps → lanes, plus stack frames and expandable variables from the same
  session.
- Switch cuda-gdb focus from the tree and run step/continue/interrupt against the same session.
  Plain `gdb` degrades to a stack-only tree.
- The tool window has a **Configuration:** picker listing every `CUDA GDB` run configuration, with
  **New…** (opens Run | Edit Configurations on a fresh configuration) and **Edit…**. Start errors
  are reported in the status line, and pressing Start without a configuration opens the creation
  dialog instead of doing nothing.

#### Profile from IDE

- Run Nsight Compute (metric set) or Nsight Systems (trace domains) on an executable from a
  dialog, with arguments and working directory. The dialog states that **Executable** is the
  program to profile, not `ncu`/`nsys`.
- The **GPU Profiler** tool window has **Profile from IDE…**, **Import NCU…** and **Import NSYS…**
  buttons, so a session can be started without hunting through the menu.
- Local runs stream stdout/stderr into a Run tab with a working **Stop** button.
- Attach-to-PID is offered only where the installed CLI documents it: `ncu --mode=attach` is
  verified; Nsight Systems 2026.3 has no CLI attach and the dialog says so before running.
- Every run writes to its own `<project>/.gpudev/profiler/<timestamp>-<tool>/` directory and the
  report is imported into the Profiler tool window automatically. A failed, empty or canceled run
  never replaces the current report.
- **Tools | Clean Up Profiling Runs…** lists the old run directories with tool, start time, size and
  file count, and deletes only a confirmed selection. It refuses symlinks, out-of-root paths and
  unreadable trees, pre-checks the whole selection, and stops at the first failure.

#### Vulkan debugger providers and tooling

- Vendor-neutral `vulkanDebuggerProvider` extension point with a bundled RenderDoc adapter,
  provider availability detection and graceful degradation; the provider captures a frame and
  opens the `.rdc`.
- Validation-layer path (`VK_LAYER_PATH`), report flags and a message-id filter are configurable
  per profile instead of being fixed.
- Vulkan tools resolve through one external tool registry, and a CPU-side debug action can launch
  a workload with the selected tooling.
- SPIR-V → ISA disassembly extension point with NVIDIA and AMD vendor slots and explicit
  "tool not available" diagnostics instead of fabricated disassembly.
- One unified GPU compile/disassemble action dispatches by source or artifact kind (CUDA, SPIR-V,
  ISA); the legacy action IDs keep working.
- A tool/artifact capability abstraction is shared by CUDA and Vulkan profiles, with flavor-aware
  UI gating so CUDA-hardwired actions and wording disappear on Vulkan-only profiles.

#### Platform and CI

- Minimum IDE is IntelliJ Platform 2025.3 (build 253) on Java 21.
- CI builds and verifies on Java 21 and resolves the platform from the IntelliJ Maven archive
  instead of installer coordinates. Offline builds opt in explicitly with `-PlocalPlatformPath` /
  `-PlocalLsp4ijPath`.
- A separate CI job gates the Python DAP adapter: byte-compile, `--self-test` (44/44) and a real
  `gdb` `initialize`/`launch`/`disconnect` smoke test.
- Release archives are only signed when `CERTIFICATE_CHAIN`, `PRIVATE_KEY` and
  `PRIVATE_KEY_PASSWORD` are set; check the signature before publishing.

### Upgrade notes

- **New minimum: IntelliJ Platform 2025.3 (build 253), Java 21.** 2026.9.2 was built against
  2023.2.5 / build 232. Users on **2023.2 – 2025.2 stay on 2026.9.2** and will not receive this
  update or any further updates on those IDEs.
- There is no upper IDE bound (`untilBuild` is `null`).
- CUDA source-level debugging over DAP needs the optional
  [LSP4IJ](https://plugins.jetbrains.com/plugin/23257-lsp4ij) plugin in IntelliJ IDEA/OpenIDE.
- Remote tool execution through CLion's SSH toolchain needs CLion 2025.3+.
- Settings written before named toolchain profiles existed migrate on load into a `Local` and a
  `CLion SSH (default)` profile; saved profiles are preserved.

### Known limitations

- **LSP4IJ is required** for the DAP debugger; the adapter is registered through LSP4IJ only and
  implements stdio, not TCP.
- **CLion's built-in DAP client is not verified and is not claimed.** A class scan of CLion
  2026.2.1 found no DAP run-configuration type; CUDA DAP debugging is documented for IntelliJ
  IDEA/OpenIDE + LSP4IJ.
- **CLion SSH without a shared filesystem is refused** for the DAP path, explicitly and before a
  session starts. Use the plugin SSH backend with the project mounted at mapped paths, or run
  locally.
- **Nsight Systems 2026.3 has no CLI attach.** `nsys profile --attach` / `--attach-pid` are
  rejected by the installed 2026.3.2 CLI, so attach mode is offered for Nsight Compute only; the
  gated `nsys` argv is kept for a future release, and the GUI remains the way to attach.
- **AMD/Intel Vulkan QA is blocked** by hardware availability: no AMD or Intel Vulkan device was
  reachable during QA, so no AMD/Intel result is claimed. NVIDIA validation-layer and RenderDoc
  paths are covered by the repo's E2E notes.
- The native focus tree does not register an XDebugger `XDebugProcess`/breakpoint mapping, does
  not show a dedicated per-lane register/lane-local view, and has no source navigation from the
  tree — use the DAP path for those. Configurations with a `runOnStart` (`-ex run`) preset may
  show the first table refresh as warnings; prefer a configuration without it. The MI and DAP
  paths were exercised against real cuda-gdb 12.9 on an RTX 3060; the GUI matrix is still `azx`.
- Remote profiling does not live-stream: CLion SSH and plugin SSH output is captured and printed
  after exit, and CLion-deployment profiling has not been verified end to end.
- CUDA exception filters are not exposed in the IDE launch-configuration UI; set
  `exceptionFilters` in the DAP launch JSON or rely on `setExceptionBreakpoints`.

### Verification

| Gate | Result | Evidence |
| --- | --- | --- |
| CI run `49141599325` on `3abe1e6` | **green** | GitHub Actions |
| `buildPlugin` | passed | same run |
| `detekt` | 0 findings | same run |
| JVM test suite | 1028 tests, 0 failures/errors/skips | local `test` + same CI run |
| `verifyPlugin` | passed against IC 2025.3 **and** CL 2025.3 | same run; `build.gradle.kts:97-98` |
| DAP adapter job (Python) | `py_compile`, `--self-test` 44/44, gdb `initialize`/`launch`/`disconnect` smoke test `rc=0`, no `BrokenPipeError` | same run; `.github/workflows/verify.yml:33-160` |
| Real cuda-gdb 12.9 (RTX 3060) | MI transcript parsed; DAP 36/36 checks pass | `docs/qa/cuda-gdb-real-2026-12-13.md` |

- Superseded red runs on the same branch before the fix wave: `49102931697` and `49104586165`
  (coroutines `DebugProbesImpl` test-JVM crash; fixed by `5a9659b`), plus `49107191291`, which was
  still in progress when the audit snapshot was taken.
- `49141599325` covers the code state at `3abe1e6`. A green run on the **exact release commit** is
  still required by the release checklist.
- The GUI-level manual matrix (OpenIDE + LSP4IJ, CLion, real `cuda-gdb`/GPU, real SSH) is tracked
  as `azx` and is **not claimed** by this draft; see Part 3.

---

# Part 2 — `plugin.xml` `<change-notes>` draft

> **Release-commit draft — not applied.** `src/main/resources/META-INF/plugin.xml` is untouched
> and `plugin.xml:78` still starts at `<h3>2026.9.2</h3>`. Insert this block immediately **above**
> that line in the release commit (`b7264dd` did the same for 2026.9.2), keeping the compact
> one-block-per-release style used by the existing entries.

```html
<h3>2026.9.3</h3><ul><li><b>cuda-gdb debugging over DAP</b> — launch or attach by PID with a GPU process picker, conditional/hit-count/log breakpoints, stepping, threads, stack, expandable variables with <code>setVariable</code>, evaluate, <code>readMemory</code>, <code>disassemble</code>, CUDA/host exception filters and terminate. Shared-filesystem SSH runs the adapter and <code>cuda-gdb</code> on the remote host; CLion SSH without a shared filesystem is refused with an explanation. Requires the optional LSP4IJ plugin in IntelliJ IDEA/OpenIDE.</li><li><b>GPU CUDA Debug</b> — native <code>cuda-gdb --interpreter=mi2</code> tool window with a kernel to block to warp to lane focus tree, stack frames and expandable variables, focus switching and step/continue/interrupt, plus a configuration picker with New…/Edit… and Start errors in the status line.</li><li><b>Profile from IDE</b> — run Nsight Compute or Nsight Systems from a dialog with arguments and working directory, launched from a <b>Profile from IDE…</b> button in the GPU Profiler tool window; local runs stream into a Run tab with Stop, each run writes its own <code>.gpudev/profiler/</code> directory and the report is imported automatically. <b>Tools | Clean Up Profiling Runs…</b> removes old runs only after a confirmed, symlink-safe selection.</li><li><b>Vulkan debugger providers</b> — vendor-neutral <code>vulkanDebuggerProvider</code> extension point with a bundled RenderDoc adapter; validation-layer path, report flags and message-id filter are configurable per profile.</li><li><b>Unified GPU actions</b> — one compile/disassemble action for CUDA, SPIR-V and ISA, a shared tool/artifact capability model with flavor-aware UI, and a SPIR-V ISA disassembly extension point with NVIDIA and AMD slots.</li><li><b>Platform</b> — minimum IDE is now 2025.3 (build 253) on Java 21. Users on 2023.2–2025.2 stay on 2026.9.2 and receive no further updates.</li></ul>
```

Notes for the release commit:

- Do not claim CLion built-in DAP support in this block; the description already says it is
  unverified (`plugin.xml:34`).
- The 2023.2–2025.2 cut-off must stay in the block: Marketplace change-notes are what users see
  before updating, and `CHANGELOG.md:19` is the only other place it is stated.

---

# Part 3 — Release checklist for the actual release commit

Everything here is **not done** unless the status says otherwise. `BLOCKED` means an external
state (Marketplace moderation, manual QA, credentials) must change first; do not mark it done from
repository evidence alone.

| # | Step | Anchor / command | Status |
| --- | --- | --- | --- |
| 0 | Confirm 2026.9.2 Marketplace/moderation state (G13) — no upload or moderation record exists in the repo or `bd` | readiness §6.4, §8 G13; `bd show 9k1` | **BLOCKED** — check the Marketplace console first; versions are immutable once approved, so re-uploading 2026.9.2 is not an option |
| 1 | Close the manual QA gate `azx`: OpenIDE 2025.3 + LSP4IJ and CLion 2025.3/2026.1 matrix, real `cuda-gdb`/GPU, real SSH | `docs/qa/dap-qa-2026-12-13.md` (verdict), readiness §10/§11 | **BLOCKED** — manual IDE/GPU/SSH matrix not executed; `azx` open |
| 2 | Green CI on the **exact release commit** (run `49141599325` covers `3abe1e6`, not the release commit) | `gh run list -R lexasub/gpu-dev-accelerator-ultimate` | **NOT DONE** |
| 3 | Bump `pluginVersion` to `2026.9.3`; move `[Unreleased]` to `[2026.9.3] - <date>`; README version badge | `gradle.properties:2`, `CHANGELOG.md:3`, `README.md:3` | **NOT DONE** — date is a placeholder; do not invent one |
| 4 | Insert the Part 2 `<change-notes>` block above the 2026.9.2 entry (G6) | `src/main/resources/META-INF/plugin.xml:78` | **NOT DONE** — release commit only |
| 5 | Add the Part 1 body as the GitHub release body, with the DRAFT line removed and QA status refreshed (G9) | `--notes-file docs/release-notes-2026.9.3.md` after stripping Part 2/3 or a dedicated body file | **NOT DONE** |
| 6 | Sign the archive: export `CERTIFICATE_CHAIN`, `PRIVATE_KEY`, `PRIVATE_KEY_PASSWORD`, then `./gradlew signPlugin`; confirm `META-INF/*.SF`/`*.RSA` before upload | `CHANGELOG.md:21`, readiness §6.3, §8 G10 | **BLOCKED** — credentials/keys not available; 2026.9.2 shipped unsigned, so this is a change in practice, not a repeat |
| 7 | Checksum the **signed** zip you will upload and attach the `.sha256` file (`sha256sum … > …-signed.zip.sha256`) | readiness §7 step 5; 2026.9.2 shipped no checksum asset (readiness §6.1) | **NOT DONE** — compute at release time; never reuse a checksum |
| 8 | Annotated tag `v2026.9.3` (convention `vX.Y.Z`; `v2026.9.2` → `39d9a2f`), pushed to the release-line remote `lexasub` only | readiness §6.1–6.2, §7 step 6 | **BLOCKED** — after steps 0–7; `origin` is 89 commits behind and does not own the release line |
| 9 | Marketplace upload with `PLUGIN_TOKEN`, then confirm the version is pending moderation in the console; never re-upload the same version | `build.gradle.kts:110`, readiness §6.3 | **BLOCKED** — after moderation check (step 0) |
| 10 | Remove stale Python bytecode before packaging | readiness §8 G1 | **Done by build** — `processResources` excludes `dap/__pycache__/**` and `**/*.pyc` (readiness §11); the old `rm -rf …/__pycache__` step is no longer required |
| 11 | Re-verify the published artifact (download, sha256, signature, `__pycache__` absence) | readiness §6.1 precedent | **NOT DONE** |

Release commit message (suggested, matching `b7264dd chore(release): 2026.9.2`):

```
chore(release): 2026.9.3
```

---

# Appendix — traceability of the release body

| Claim in Part 1 | Source |
| --- | --- |
| DAP adapter, launch/attach, breakpoints, variables, memory, disassembly, exception filters, shared-FS, CLion refusal | `CHANGELOG.md:6`; `docs/dap/cuda-gdb-dap.md:13-24,63-141,171-269` |
| GPU attach process picker | `CHANGELOG.md:6`; `docs/dap/cuda-gdb-dap.md:63-85` |
| CUDA GDB run configuration | `CHANGELOG.md:10`; `docs/debug-xdebugger.md:15-17,53` |
| Native focus tree (kernels→lanes, stack frames, variables, focus switch, plain-gdb fallback) | `CHANGELOG.md:8`; `docs/debug-xdebugger.md:11-27`; `63a4c33` |
| Focus-tree limits (no XDebugger, no lane values, no source nav, `runOnStart` race) | `docs/debug-xdebugger.md:60-77` |
| Profile from IDE, streaming, per-run directories, auto-import, failure safety, explicit cleanup | `CHANGELOG.md:9`; `docs/profiling-from-ide.md:8-79,124-180` |
| ncu attach verified, nsys 2026.3 no CLI attach | `docs/profiling-from-ide.md:81-122,173-180` |
| Remote profiling limits (no live stream, CLion deployment unverified) | `docs/profiling-from-ide.md:78-79,149-171` |
| Vulkan debugger provider + RenderDoc, validation settings, tool registry, SPIR-V ISA EP, unified actions, capability gating | `CHANGELOG.md:11-16`; `plugin.xml:26-28,113-121` |
| Minimum 2025.3 / Java 21, cut-off for 2023.2–2025.2 | `CHANGELOG.md:19`; `gradle.properties:2-6`; `README.md:72`; `plugin.xml:63` |
| Java 21 CI, Maven archive, `-PlocalPlatformPath`/`-PlocalLsp4ijPath` | `CHANGELOG.md:20`; `.github/workflows/verify.yml:20-29` |
| Conditional signing | `CHANGELOG.md:21`; readiness §11 (G10 closed) |
| DAP adapter CI job (44/44, gdb smoke) and real cuda-gdb 12.9 QA | `.github/workflows/verify.yml:33-160`; `docs/qa/cuda-gdb-real-2026-12-13.md` |
| CI run `49141599325`, detekt 0, 1028 tests, verifyPlugin IC+CL 2025.3 | GitHub Actions; `build.gradle.kts:97-98` |
| Superseded runs `49102931697`, `49104586165`, `49107191291` | readiness §9 risk 1 |
| 45 commits since `v2026.9.2`; docs-only tail | `git rev-list --count`, `git show --stat cd5c575 db44605 ebb7dc7` |
| AMD/Intel Vulkan QA blocked | `docs/qa/vulkan-amd-intel-2026-12-13.md:1-5,202-220` |
| azx still the manual gate | `docs/qa/dap-qa-2026-12-13.md:211-216,252-260`; readiness §10/§11 |
