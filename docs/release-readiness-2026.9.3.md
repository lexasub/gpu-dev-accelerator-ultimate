# Release readiness — 2026.9.3 (audit only)

Audit date: 2026-12-13 (session local, UTC+03:00).
Issue: `gpu-dev-accelerator-ultimate-1mn` (P1, open, bd-blocked).
Tree audited: `main` @ `38997ef` (`feat(debug): add native cuda-gdb MI focus tree`), working tree clean.
Tag baseline: `v2026.9.2` → `39d9a2f`; `v2026.9.2` is an ancestor of HEAD.
Commits since tag: **25**.

> Nothing in this document authorises a release. Version, tag, push and Marketplace
> upload are deliberately **not** performed. The wave-2 commit `38997ef` landed while
> this audit was running, so the changelog mapping below includes it.

---

## 1. Scope and inputs

| Input | Value | Evidence |
| --- | --- | --- |
| Current plugin version | `2026.9.2` | `gradle.properties:2` |
| since-build | `253` (2025.3) | `gradle.properties:3` |
| Compile platform | `IC` `2025.3`, Java 21 | `gradle.properties:4-6` |
| Verifier IDEs | IC 2025.3, CL 2025.3 | `build.gradle.kts:95-100` |
| CI Java | 21 | `.github/workflows/verify.yml:26` |
| Releases/tags of 2026.9.2 | pushed to **`lexasub`** remote + GitHub Release asset | `gh release view v2026.9.2 -R lexasub/...` |

---

## 2. Commit → CHANGELOG mapping (`v2026.9.2..HEAD`, 25 commits)

`CHANGELOG.md:3-15` is the only `[Unreleased]` block. Line references below are into that block.

| # | Commit | Subject | Covered by | Verdict |
| --- | --- | --- | --- | --- |
| 1 | `c291c92` | profiler: verify NSYS Vulkan table names from real export | — | internal verification of the 2026.9.2 bullet; no new note needed |
| 2 | `efd1068` | toolchain: abstract tool capabilities | `CHANGELOG.md:11` | ok |
| 3 | `b56f1b2` | unify compile/disassemble pipeline | `CHANGELOG.md:10` | ok |
| 4 | `1c73f1d` | add CUDA GDB run configuration | — | **gap**: a new run-configuration type exists; `CHANGELOG.md:6` only speaks about the adapter |
| 5 | `6a3c175` | A4 CPU-side Vulkan debug workflow + tool registry | `CHANGELOG.md:8` | ok |
| 6 | `9253f7a` | gate GPU actions by toolchain flavor | `CHANGELOG.md:11` | ok |
| 7 | `29150f1` | decouple CUDA-hardwired wording (A6) | `CHANGELOG.md:11` | ok |
| 8 | `0aefeef` | validation layer path/filter settings | `CHANGELOG.md:7` | ok |
| 9 | `916bc0b` | unified GPU compile/disassemble actions | `CHANGELOG.md:10` | ok |
| 10 | `94b7e58` | SPIR-V ISA disassembly extension point | `CHANGELOG.md:9` | ok |
| 11 | `a44a6d4` | external cuda-gdb MI→DAP adapter MVP | `CHANGELOG.md:6` | ok |
| 12 | `5f17a17` | DAP launch config + LSP4IJ wiring notes | `CHANGELOG.md:6` | ok |
| 13 | `0e765fc` | bump minimum platform to 2025.3 (Java 21) | `CHANGELOG.md:14` | ok |
| 14 | `b8dfef5` | wire adapter via optional LSP4IJ | `CHANGELOG.md:6` | ok |
| 15 | `81ba6b9` | polish adapter + shared-FS remote wiring | `CHANGELOG.md:6` | ok |
| 16 | `4b74b27` | CI on Java 21 | `CHANGELOG.md:15` | ok |
| 17 | `87df60b` | CI uses the IntelliJ archive | `CHANGELOG.md:15` | ok |
| 18 | `5aff7e3` | docs: 2025.3 minimum + DAP notes | — | this **is** the changelog edit |
| 19 | `0554a24` | NSYS Vulkan table mapping hardening | — | internal hardening; no user-visible change |
| 20 | `1e06786` | test: SPIR-V ISA adapters vs real tools | — | tests only |
| 21 | `63c576b` | vendor-neutral graphics debugger provider EP | `CHANGELOG.md:8` (partial) | **gap**: the EP + bundled RenderDoc provider are advertised in `plugin.xml:28` and `README.md:51-52` but the changelog does not name them |
| 22 | `2b9faf9` | conditional bps, variables, memory, exceptions | `CHANGELOG.md:6` (partial) | **partial**: conditional/hit-count/log-points, expandable variables, `readMemory`, `disassemble` and exception filters are not named |
| 23 | `5a9659b` | fix CI: mockk vs IDE coroutines | — | CI-only |
| 24 | `19fc9d1` | attach process picker + explicit CLion SSH refusal | `CHANGELOG.md:6` (partial) | **partial**: the process picker is not named; "CLion SSH without shared FS is refused" is a limitation that belongs in the notes (`README.md:38` states it) |
| 25 | `38997ef` | native cuda-gdb MI focus tree (`GPU CUDA Debug` tool window) | — | **gap**: new user-visible tool window, registered in `plugin.xml:189-192`; no changelog bullet, no README section |

Uncommitted work: **none** at the time of this audit (`git status --porcelain` empty). The
wave-2 files (`src/main/kotlin/com/gpudev/toolchain/debug/xdebugger/`, `docs/debug-xdebugger.md`)
that were untracked at the start of the audit are now committed as `38997ef`.

---

## 3. Minimum-platform consistency

Every source agrees on 2025.3 / Java 21 / build 253. No stale 2023.2 or 2024.x minimum
remains in the user-facing docs.

| Claim | Location | Verdict |
| --- | --- | --- |
| `pluginVersion = 2026.9.2` | `gradle.properties:2` | correct pre-release state |
| `pluginSinceBuild=253`, `platformVersion=2025.3`, `javaVersion=21` | `gradle.properties:3-6` | consistent |
| `jvmToolchain(javaVersion)` | `build.gradle.kts:12` | derives 21 from the property |
| `ide("IC","2025.3")`, `ide("CL","2025.3")` | `build.gradle.kts:97-98` | consistent |
| `java-version: "21"` | `.github/workflows/verify.yml:26` | consistent |
| "Any IntelliJ-based IDE 2025.3 or newer (build 253+) running on Java 21" | `README.md:67` | consistent |
| "IntelliJ-based IDEs 2025.3 (build 253) and later, running on Java 21" | `MARKETPLACE_LISTING.md:27` | consistent |
| "JDK 21 … targets IntelliJ Platform 2025.3" | `CONTRIBUTING.md:66-67` | consistent |
| "2025.3 or newer (build 253), running on Java 21" | `plugin.xml:62` | consistent |

Minor drift (not user-facing, do not fix in this task):

- `build.gradle.kts:120` pins `gradleVersion = "8.12"`, but the checked-in wrapper is 8.5
  (`gradle/wrapper/gradle-wrapper.properties`) and `CONTRIBUTING.md:68` says "Gradle 8.5+".
  Running `./gradlew wrapper` would silently rewrite the wrapper on release day.
- `gradle/libs.versions.toml` comment ("JUnit 5 bundled with the 2023.2 platform") is stale
  after the 2025.3 bump.
- `CONTRIBUTING.md:74` clones `https://github.com/gpudev/gpu-dev-accelerator-ultimate.git`;
  the real repository is `JirakJ/…` (upstream) with releases pushed to `lexasub/…`.

---

## 4. Compatibility / breaking-change story

`sinceBuild` moves **232 → 253**. Concretely:

- 2026.9.2 was built against `platformVersion=2023.2.5` / `sinceBuild=232` (`git show b7264dd -- gradle.properties`).
- 2026.9.3 will be installable on **2025.3+ only**; users on 2023.2 – 2025.2 stay on 2026.9.2
  and receive no further updates.
- `untilBuild` is `null` (`build.gradle.kts:91`), so there is no upper bound.
- CLion users additionally need **CLion 2025.3+** for the built-in DAP client.

State of the story in the repo:

| Required statement | Where it lives now | Verdict |
| --- | --- | --- |
| New minimum 2025.3 / Java 21 | `CHANGELOG.md:14`, `README.md:67`, `MARKETPLACE_LISTING.md:27`, `plugin.xml:62` | present |
| "Older IDEs stop receiving updates" | **nowhere** | **gap** — must be in the release notes / GitHub release body |
| CLion 2025.3+ requirement for built-in DAP | `CHANGELOG.md:14`, `README.md:70`, `plugin.xml:63` | present |
| Java 21 runtime requirement | `CHANGELOG.md:14`, `README.md:67`, `plugin.xml:62` | present |

---

## 5. `plugin.xml` description and `<change-notes>`

Description (`plugin.xml:6-75`) is consistent with `README.md` on every claim checked:

- Vulkan debugger provider: `plugin.xml:28` ↔ `README.md:51-52`.
- DAP: `plugin.xml:33-35` ↔ `README.md:36-38`, incl. the LSP4IJ/CLion split and the
  shared-FS SSH path; the CLion-without-shared-FS refusal is stated in `README.md:38` but not
  in the description.
- Requirements: `plugin.xml:60-67` ↔ `README.md:66-74`.

Gaps:

1. **`<change-notes>` has no 2026.9.3 entry.** Top entry is still `2026.9.2`
   (`plugin.xml:78`). The release commit must insert a new `<h3>2026.9.3</h3>` block above it,
   exactly as `b7264dd` did for 2026.9.2.
2. **Description omits the newest debugging surface.** `38997ef` adds the `GPU CUDA Debug`
   tool window (kernel → block → warp → lane focus tree), registered at
   `plugin.xml:189-192`, but neither the description (`plugin.xml:31-35`) nor
   `README.md` mentions it. `docs/debug-xdebugger.md` describes it instead.
3. **`docs/dap/cuda-gdb-dap.md:249-251` is now stale**: it says CUDA-specific debugger UI
   "remains a **separate native XDebugger track**" — that track has landed in `38997ef`.
4. `docs/dap/cuda-gdb-dap.md:245` still correctly notes that exception filters are not exposed
   in the IDE launch configuration.

---

## 6. Release mechanics

### 6.1 What was actually done for 2026.9.2 (evidence, not assumption)

- Release commit `b7264dd chore(release): 2026.9.2` bumped `pluginVersion`, moved `[Unreleased]`
  to a dated section, added `<change-notes>`, updated README — **in one commit**.
- Follow-up fix `8e09a99`, docs squash `39d9a2f`.
- **Annotated** tag `v2026.9.2` → `39d9a2f`, pushed to the **`lexasub`** remote only
  (`git ls-remote --tags lexasub`; `origin` tops out at `v2026.9.1`).
- GitHub Release `v2026.9.2` created on `lexasub/…` with one asset,
  `gpu-dev-accelerator-ultimate-2026.9.2.zip`, size 1522025,
  digest `sha256:47400e0dccc4728aaf454f1ddc020375f8901d0a0ea0290ea8721939c72e3753`.
- The published asset was re-downloaded during this audit: sha256 `47400e0d…` matches, it holds
  exactly three entries (`/`, `lib/`, `lib/gpu-dev-accelerator-ultimate-2026.9.2.jar`) and is
  **unsigned** — zero `META-INF/*.SF`/`*.RSA`/`*.DSA` entries. `signPlugin` was evidently not part
  of the 2026.9.2 flow (bd `9k1` records the zip + sha256 and the tag, never a signature).
- No checksum **file** asset is attached — the digest is only in the GitHub API field.
- Local `build/distributions/gpu-dev-accelerator-ultimate-2026.9.2.zip` is **not** the published
  artifact: 1640716 B / `bd0b0859…` versus the published 1522025 B / `47400e0d…`, built at 02:06
  from a later tree. Do not reuse it as the 2026.9.2 record, and rebuild the 2026.9.3 zip from the
  exact release commit.
- `origin/main` (JirakJ) is **89 commits behind** HEAD; upstream receives neither the tag nor
  the release. Decide which remote owns 2026.9.3 before writing the checklist.

### 6.2 Version and tag naming

- Version source of truth: `gradle.properties:2` (`pluginVersion`), propagated to
  `intellijPlatform.pluginConfiguration.version` (`build.gradle.kts:87`).
- Tag convention is `vX.Y.Z` (annotated), e.g. `v2026.9.2 → 39d9a2f`.

### 6.3 Signing / publish variables — **correction required before release**

`build.gradle.kts:102-107` documents the signing variables as:

```
ORG_GRADLE_PROJECT_signCertificateChain
ORG_GRADLE_PROJECT_signPrivateKey
ORG_GRADLE_PROJECT_signPassword
```

For IntelliJ Platform Gradle Plugin **2.3.0** (`gradle/libs.versions.toml`) those property names
do not exist. The documented properties are `signing.certificateChain`, `signing.privateKey`,
`signing.password`, with environment defaults `CERTIFICATE_CHAIN`, `PRIVATE_KEY`,
`PRIVATE_KEY_PASSWORD`; the `ORG_GRADLE_PROJECT_*` form only works for the real property name
(`…_certificateChain`, `…_privateKey`, `…_password`). Following the comment verbatim produces an
**unsigned** archive. This is in `build.gradle.kts` (out of scope for this task) — verify before
signing.

Publishing token is explicitly read from `PLUGIN_TOKEN` (`build.gradle.kts:110`), overriding the
plugin's default `PUBLISH_TOKEN`. Set `PLUGIN_TOKEN`.

There is **no** publish workflow in `.github/workflows/` (only `verify.yml`), so publish is a
local, credentialed Gradle run.

### 6.4 Marketplace moderation

Nothing in the repository or in `bd` records a Marketplace upload or moderation state for
2026.9.2 (`bd search moderation` → nothing; `bd show 9k1` records only the local zip + GitHub
Release). The premise in `1mn` ("after 2026.9.2 clears moderation") therefore cannot be
confirmed from the repo. Check the Marketplace console before assuming 2026.9.3 is the next
upload; versions are immutable once approved, so a re-upload of 2026.9.2 is not an option.

---

## 7. Release-day checklist — **DO NOT RUN YET**

Run these only after `1mn` is unblocked, the gaps in §8 are closed, and CI is green on the exact
commit that becomes the tag.

```bash
# ── 0. Preconditions ───────────────────────────────────────────────────────────
git status --porcelain                      # must be empty
gh run list -R lexasub/gpu-dev-accelerator-ultimate --limit 3
#   → a SUCCESS run on the release commit is mandatory; see §9 risk 1
bd show 1mn                                 # must not be BLOCKED

# ── 1. Remove build artifacts that would be packaged ───────────────────────────
rm -rf src/main/resources/dap/__pycache__   # see §8 G1 — never ship .pyc
rm -rf build/resources/main/dap/__pycache__

# ── 2. Version + notes (release commit) ────────────────────────────────────────
#  gradle.properties:2                      pluginVersion = 2026.9.3
#  CHANGELOG.md:3-15                        [Unreleased] → [2026.9.3] - 2026-12-DD
#  src/main/resources/META-INF/plugin.xml   new <h3>2026.9.3</h3> above line 78
#  README.md:3                              version badge → 2026.9.3
#  plugin.xml:6-75 + README                 add the GPU CUDA Debug focus tree (§5 item 2)
git add -A && git commit -m "chore(release): 2026.9.3"

# ── 3. Gates (network required for verifyPlugin: it downloads IC+CL 2025.3) ────
./gradlew test --offline                    # must stay green (737 tests at 2026.9.2)
./gradlew detekt --offline                  # must be 0 findings
./gradlew verifyPlugin                      # IC 2025.3 + CL 2025.3, see §7.1
./gradlew buildPlugin --offline
unzip -l build/distributions/gpu-dev-accelerator-ultimate-2026.9.3.zip \
  | grep -qE '__pycache__|\.pyc' && { echo "FAIL: bytecode packaged"; exit 1; }; true

# ── 4. Sign (expected; see §6.3 for the correct variable names) ────────────────
export CERTIFICATE_CHAIN="$(cat chain.pem)"
export PRIVATE_KEY="$(cat private.pem)"
export PRIVATE_KEY_PASSWORD='…'
./gradlew signPlugin
#   → build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip
#   Upload the SIGNED zip and checksum *that* file, not the unsigned one.

# ── 5. Checksums of the exact artifact you will upload ────────────────────────
sha256sum build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip \
  | sed 's| .*/| |' \
  > build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip.sha256
cat build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip.sha256

# ── 6. Tag + push (lexasub owns the release line; origin is 89 commits behind) ─
git tag -a v2026.9.3 -m "2026.9.3 — cuda-gdb DAP, native MI focus tree, Vulkan debugger EP, 2025.3 minimum"
git push lexasub main
git push lexasub v2026.9.3

# ── 7. GitHub Release ──────────────────────────────────────────────────────────
gh release create v2026.9.3 \
  build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip \
  build/distributions/gpu-dev-accelerator-ultimate-2026.9.3-signed.zip.sha256 \
  -R lexasub/gpu-dev-accelerator-ultimate \
  --title "2026.9.3 — cuda-gdb debugging and the 2025.3 minimum" \
  --notes-file docs/release-notes-2026.9.3.md
#   release notes must state: new minimum 2025.3 (build 253) / Java 21,
#   and that 2023.2–2025.2 users stay on 2026.9.2 and get no further updates.

# ── 8. Marketplace ─────────────────────────────────────────────────────────────
export PLUGIN_TOKEN='…'
./gradlew publishPlugin
#   then verify the version appears in the Marketplace console and note it is
#   pending moderation; do not re-upload the same version.
```

### 7.1 `verifyPlugin` expectations for IC/CL 2025.3

- Configured IDEs: `build.gradle.kts:97-98` → `IC 2025.3`, `CL 2025.3`.
- Run must produce `build/reports/pluginVerifier/IC-2025.3/` and `…/CL-2025.3/` with no
  `Compatibility problems` entries; CLion verification additionally exercises the optional
  `com.intellij.clion` dependency (`plugin.xml:105`) and LSP4IJ is optional (`plugin.xml:104`),
  so a missing CLion symbol must surface as a real problem, not a silent skip.
- CI equivalent: `.github/workflows/verify.yml:20` pins the reusable verifier workflow to
  `a886c626…` (master 2026-11-11), `java-version: "21"`, `detekt: true`,
  `timeout-minutes: 90` (two full IDE downloads).
- A verifier failure on `No such class` for LSP4IJ/CLion classes is **not** expected: LSP4IJ
  `0.30.3` is a compile-time plugin dependency (`build.gradle.kts:53`) and the DAP wiring is
  loaded only through the optional config file `lsp4ij-dap.xml`.

---

## 8. Gap list (must be closed before release)

| # | Gap | Location | Owner action |
| --- | --- | --- | --- |
| G1 | `src/main/resources/dap/__pycache__/cuda_gdb_dap_adapter.cpython-314.pyc` is gitignored but **copied by `processResources`** — `build/resources/main/dap/__pycache__/…pyc` exists, so `buildPlugin` will ship stale Python 3.14 bytecode | `build/resources/main/dap/__pycache__/` | delete before `buildPlugin`; consider excluding `**/__pycache__/**` in `build.gradle.kts` |
| G2 | No changelog bullet for the native MI focus tree (`GPU CUDA Debug`) | `CHANGELOG.md:5-11` | one §Added bullet |
| G3 | No changelog bullet naming the Vulkan debugger-provider EP + RenderDoc provider | `CHANGELOG.md:8` | extend the existing bullet |
| G4 | DAP bullet does not mention conditional/hit-count/log-points, expandable variables, `readMemory`, `disassemble`, exception filters, the attach process picker, or the CLion-without-shared-FS refusal | `CHANGELOG.md:6` | extend the bullet |
| G5 | CUDA GDB run configuration not mentioned | `CHANGELOG.md:6` | one clause |
| G6 | `<change-notes>` still tops out at 2026.9.2 | `plugin.xml:78` | release commit |
| G7 | Description/README omit the new focus tree | `plugin.xml:31-35`, `README.md:35-38` | add to both (they must stay in sync) |
| G8 | `docs/dap/cuda-gdb-dap.md:249-251` says CUDA focus UI "remains a separate track" | same | rewrite as landed, pointing at `docs/debug-xdebugger.md` |
| G9 | Release notes must state the 2023.2–2025.2 cut-off | GitHub release body (does not exist yet) | write it |
| G10 | Signing env-var names in the build script comment are wrong for IPGP 2.3.0 | `build.gradle.kts:102-107` | fix outside this task; do not sign until corrected |
| G11 | `MARKETPLACE_LISTING.md:28` claims CI verification on IC/CL 2025.3, but no CI run has ever executed on a 2025.3 build (last successful `main` run: 2026-11-12, before the bump) | `MARKETPLACE_LISTING.md:28` | true again once the 12:03Z run (or its successor) is green |
| G12 | `CONTRIBUTING.md:74` clone URL points at `gpudev/…`, not the real repo | `CONTRIBUTING.md:74` | docs owner |
| G13 | Marketplace/moderation state of 2026.9.2 unverified; no upload evidence in repo or bd | `bd 9k1` | check console |

Corrections applied in this audit: **none** — every inconsistency found is either a missing
statement (§8 G2–G9) or lives in a file this task may not touch (`build.gradle.kts`,
`CONTRIBUTING.md`, `docs/dap/`). No claim in `CHANGELOG.md`, `README.md` or
`MARKETPLACE_LISTING.md` was found to be factually false.

---

## 9. Risks

1. **CI is red and the tip is unverified.** `lexasub` runs: `49102931697` failure (11:17Z),
   `49104586165` failure (11:35Z), `49107191291` in progress (12:03Z). The failure log shows
   `java.lang.NoSuchMethodError: kotlinx.coroutines.debug.internal.DebugProbesImpl.getEnableCreationStackTraces()`
   killing the test JVM — the exact problem `5a9659b` (12:01Z) claims to fix. The in-progress run
   starts after `5a9659b` but **before** `19fc9d1` (12:21Z) and `38997ef` (12:23Z), so neither tip
   commit has ever been built. The last green `main` run predates the entire 2025.3 wave.
   The same log also shows `error: unexpected argument '-8' found` inside the pinned reusable
   verifier workflow's retry wrapper (not this repository's YAML).
2. **Release mechanics are not reproducible from the repo.** The signing variable names in
   `build.gradle.kts:102-107` are wrong for IPGP 2.3.0 (§6.3); the 2026.9.2 artifact was
   published unsigned with no checksum asset; the release line lives on `lexasub` while
   `origin/main` is 89 commits behind and `plugin.xml`/README point users at `JirakJ/…`;
   and Marketplace upload/moderation is undocumented. Any of these can turn release day into
   a scavenger hunt.
3. **User-facing behaviour is unproven on the new minimum.** DAP has no manual QA record
   (`azx` open; `docs/qa/` holds only Vulkan E2E), the native MI focus tree was committed
   minutes before this audit and has never run against a real `cuda-gdb`, and `sinceBuild`
   jumps 232→253, which silently strands every 2023.2–2025.2 user unless the release notes say so.

Secondary: the verifier needs to download two full 2025.3 IDEs (~90 min budget), a network
outage fails the run; and Gradle cannot run in this audit sandbox at all
(`Could not receive a message from the daemon` with both the 8.5 wrapper and `--no-daemon`), so
`test`/`detekt`/`verifyPlugin` were **not** executed here and no build result is claimed.

---

## 10. Blocking status

`bd dep tree 1mn` → **BLOCKED** by `axb` (DAP conditional/hit-count/log-points, P2, open).
The implementation is present in `2b9faf9` and `axb` carries a completion note, but the issue is
still open, so bd keeps the release blocked. `azx` (manual QA of DAP in OpenIDE 2026.3 + LSP4IJ
and CLion 2025.3/2026.1) is **not** recorded as a dependency of `1mn`, yet it is a real release
gate: without it the DAP headline feature ships untested on the target IDE.

---

## 11. Post-audit update (2026-12-13, after wave 3)

This section supersedes the stale status statements above; the audit snapshot itself is left intact.

**Verified CI.** Run `49133455344` on `eedea6e` is green: `buildPlugin`, `detekt` (0 findings), the
full JVM test suite and `verifyPlugin` against IC 2025.3 + CL 2025.3 all passed, and the separate
`DAP adapter (Python)` job passed `py_compile`, `--self-test` (33/33) and a real gdb
`initialize/launch/disconnect` smoke test (`rc=0`, no `BrokenPipeError`). This makes G11 true.

**Gap status after wave 3:**

| Gap | Status | Evidence |
| --- | --- | --- |
| G1 `__pycache__` in resources | **closed** | `processResources` excludes `dap/__pycache__/**` and `**/*.pyc`; CI sets `PYTHONPYCACHEPREFIX` |
| G2 focus-tree changelog bullet | **closed** | `CHANGELOG.md` Added |
| G3 Vulkan provider bullet | **closed** | `CHANGELOG.md` Added |
| G4 DAP feature detail | **closed** | `CHANGELOG.md` Added names breakpoints, variables, memory, disassembly, exceptions, picker, CLion refusal |
| G5 CUDA GDB run configuration | **closed** | `CHANGELOG.md` Added |
| G6 `<change-notes>` still 2026.9.2 | **open** | release commit only |
| G7 README/description omit focus tree | **closed** | `README.md:42`, `plugin.xml:36` |
| G8 DAP doc calls focus UI future work | **closed** | `docs/dap/cuda-gdb-dap.md` points at the landed tool window (`cd5c575`) |
| G9 2023.2–2025.2 cut-off in release body | **open** | no GitHub release body yet |
| G10 signing env names | **closed** | comment now matches `CERTIFICATE_CHAIN`/`PRIVATE_KEY`/`PRIVATE_KEY_PASSWORD`; archive stays unsigned until they are set |
| G11 verifier claim | **closed** | green run `49133455344` |
| G12 CONTRIBUTING clone URL | **closed** | `CONTRIBUTING.md:74` already points at `JirakJ/…` |
| G13 Marketplace moderation | **open** | not verifiable from the repo |

**New user-visible work since the audit:** native MI stack frames and expandable variables with
CUDA warp/lane fallback (`63a4c33`), local profiler streaming with Stop/cancel and a help-gated
attach mode (`eedea6e`), and the DAP Python CI gate (`4b569e0`, `13841bc`).

**Remaining release gates:** `azx` (manual IDE + real cuda-gdb/GPU + SSH matrix) is still the
acceptance gate for the DAP/focus features; `j5c` and `mwb` need AMD/Intel hardware; `0du` tracks
unverified remote streaming/attach. `1mn` was not released: the version stays `2026.9.2` until the
moderation state of that upload is known. Nothing in this update authorises a tag or upload.

**Later run (same day).** `49141599325` on `3abe1e6` is also green with the expanded suite:
**1028 tests**, 0 failures/errors/skips, detekt 0, `verifyPlugin` IC+CL 2025.3, DAP Python job
**44/44** self-checks plus the gdb disconnect smoke, and the new `Clean Up Profiling Runs…` action
resolving from `plugin.xml`. Real hardware QA now covers `cuda-gdb` 12.9 on an RTX 3060 (MI
transcript and 36/36 DAP checks, `docs/qa/cuda-gdb-real-2026-12-13.md`); the GUI matrix remains
`azx`, so `1mn` stays blocked.
