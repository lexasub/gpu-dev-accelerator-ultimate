# hostkit — component library rules

`com.gpudev.hostkit` is not "the rest of the plugin". It is a small, reusable library for hosting
external tools: start a command here or over SSH, plan a launch, stream it into a console, map paths,
surface output. Another toolchain (another language, framework or remote backend) must be able to
use it **without** importing CUDA, Vulkan, the profiler or the settings model.

The dependency arrow is one-way and enforced by `src/test/kotlin/com/gpudev/quality/HostkitBoundaryTest.kt`:

```
hostkit  ──→  IntelliJ platform / JDK
   ↑
domain (gpu, languages, profiler, toolchain, vulkan, ui)  — never imported from here
```

## What may live here

Move something in only when it is genuinely backend-neutral:

- execution contracts: `ToolInvocation`, `ToolResult`, `ToolStepOutput`, artifact kinds and policies;
- transport SPI: `RemoteTransport`, `RemoteTarget`, `PluginSshSharedFsTransport`, `ClionRemoteToolchain`;
- command rendering: `ExecutedCommandLine`, `ShellCommandLine`, `SshCommandLine`, `LocalCommandLine`,
  `EnvironmentVariables`, redaction;
- path translation: `PathMapper`, identity/prefix mappers, temp-artifact paths;
- launch planning: `LaunchTarget`, `LaunchPlan` (the intended single owner of the
  `ssh -tt … '<remote command>'` shape; call sites that still build that argv by hand are debt to
  rewire onto it, not a second shape to copy);
- debug launcher specs: `NativeDebugSpec`, `NativeDebugCommandBuilder`, `NativeDebuggerResolver`,
  `SshStdioChannel` (the no-tty `ssh -T` shape for a framed stdio channel);
- sessions: `ConsoleTab`, `ConsoleSession`, `ConsoleRun`, `SessionOutputSink`;
- generic UI glue: `SourceLineFilter`, external-command form/memory, export-to-file helpers;
- generic output layout: `RunOutputLayout` (timestamp + collision suffix), not profiler directory names.

A good test is dependency, not vocabulary: the code only *types against* generic concepts
(`command`, `target`, `mapper`, `console`, `tool`). Prose may name a product to explain why a shape
exists (`Vulkan`, `cuda-gdb`), but the moment a type, import, KDoc link or default value **depends
on** `nvcc`, `ncu`, `cuda-gdb`, `glslc`, `ToolchainProfile`, `ToolchainFlavor`, `Wizard`, `NCU` or
`Vulkan`, it does not belong here.

## What must never come in

- domain types: `com.gpudev.toolchain.*`, `com.gpudev.profiler.*`, `com.gpudev.gpu.*`,
  `com.gpudev.languages.*`, `com.gpudev.vulkan.*`, `com.gpudev.ui.*` — the boundary test rejects any
  `com.gpudev.*` reference that is not `com.gpudev.hostkit.*`, including KDoc links and fully
  qualified names in code, not just imports;
- settings, profiles, flavors, persisted XML, wizard steps, per-profile defaults;
- tool-specific argv shapes or flags (`--set`, `--trace`, presets, `--process-id`, …);
- messages that name a concrete product or backend (`CLion`, a profile name); such text is passed in
  by the caller (`LaunchTarget.Unsupported(reason)`);
- `@State`, services, actions, inspections, run-configuration models, plugin.xml registrations;
- tool catalogs / known install locations / PATH probing policy — those are the caller's;
- catch-all helpers: `core`, `common`, `util`, `utils`, `misc`, `shared`, `base`, `model`.

If a component needs a domain fact, add a **narrow contract here** plus a small adapter on the domain
side (for example `toolchain/exec/RemoteTargets.kt` converts a profile into `RemoteTarget` /
`LaunchTarget`). Do not take the domain type as a shortcut.

## God-package defence

- Subpackages are named after a capability, never after their size: `remote`, `launch`, `debug`,
  `session`, `profile`, `ui`. New capabilities get new subpackages; do not widen an existing one,
  and do not add `core`/`common` intermediates to "tidy up". If command rendering or path mapping
  ever outgrows `remote`, they move to their own `command` / `path` packages instead of turning
  `remote` into a drawer.
- Budget per subpackage, checked by the boundary test:
  - at most **20 files**;
  - at most **10 public top-level declarations** (everything else stays `internal` and counts as 0).
- Prefer `internal`; widen a declaration only when a real external consumer needs it, and keep the
  public surface a contract rather than a collection of helpers. The library ships inside the plugin
  as one module today, so "another toolchain" is first of all another package in this module; do not
  make a type public just because a future extraction might want it.
- Headless by default. Only `hostkit.ui` may import `javax.swing`, `com.intellij.ui` or
  `com.intellij.openapi.ui`. `hostkit.session` is allowed the console attach API
  (`com.intellij.execution.ui`, `com.intellij.execution.process`) because that is the product:
  printing into a Run tab. Transports, path mapping and launch planning stay free of UI types, so
  they stay pure-JVM testable.
- When a new file pushes a subpackage over budget, split by capability — never raise the budget to
  make the test pass. The budget is a forcing function, not a target:
  `HostkitBoundaryTest` is the reviewer that rejects the change.

## Moving code in

- A move is a mechanical relocation: keep behavior byte-for-byte, keep existing KDoc, update imports.
  Do not "clean up" domain logic while moving it.
- Do not rename `@State` storage or the `com.jakubjirak.gpudev.ultimate.*` settings files; moving
  such code here would drop users' saved profiles.
- Moved files keep their original copyright header. New files use
  `Copyright (c) 2026 Alex (github.com/lexasub).` (see the repository `AGENTS.md`).
- If a moved file carried the legacy `Jakub Jirák` header, its new path must be added to
  `src/test/resources/legacy-copyright-files.txt` and the old path removed.

## Verification

```bash
./gradlew compileKotlin
./gradlew compileTestKotlin
./gradlew test --tests 'com.gpudev.quality.HostkitBoundaryTest'
./gradlew detekt
```

Do not weaken `HostkitBoundaryTest` (no extra allowlists, no raised budgets, no suppressions) to get a
change through. A boundary violation is the signal that a seam is missing or misplaced.
