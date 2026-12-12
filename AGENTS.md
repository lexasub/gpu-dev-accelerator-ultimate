# Agent Instructions

This project uses **bd** (beads) for issue tracking. Run `bd prime` for full workflow context.

> **Architecture in one line:** Issues live in a local Dolt database
> (`.beads/dolt/`); cross-machine sync uses `bd dolt push/pull` (a
> git-compatible protocol), stored under `refs/dolt/data` on your git
> remote — separate from `refs/heads/*` where your code lives.
> `.beads/issues.jsonl` is a passive export, not the wire protocol.
>
> See [sync-concepts](https://github.com/gastownhall/beads/blob/main/docs/core-concepts/sync-concepts.md)
> for the one-screen overview and anti-patterns (don't treat JSONL as the
> source of truth; don't `bd import` during normal operation; don't
> reach for third-party Dolt hosting before trying the default).

## Quick Reference

```bash
bd ready                # Find available work
bd show <id>            # View issue details
bd update <id> --claim  # Claim work
bd close <id>           # Complete work
bd prime                # Refresh Beads context
```

## Build & Test

```bash
./gradlew compileKotlin --offline                     # fast compile check
./gradlew test --offline                              # full unit suite
./gradlew detekt --offline                            # must stay at 0 findings
./gradlew buildPlugin --offline                       # zip in build/distributions/
./gradlew verifyPlugin --offline                      # optional plugin verification
```

Add `--offline` when the dependency cache is warm; CI must not depend on network access in tests.
Tests are pure JVM: parsers, command builders, state machines and settings migration are covered
without an IDE fixture.

## Architecture Overview

IntelliJ-platform plugin: Kotlin, JDK 17, Gradle 8.5, `platformType=IC`, `sinceBuild=232`. Code lives
under `src/main/kotlin/com/gpudev/`:

- `gpu/` — editor support, inspections, occupancy analysis, GPU topology, GPU information;
- `languages/` — CUDA (PTX/SASS) plus Metal/OpenCL highlighting, and `languages/spirv` for
  shader compile/disassemble;
- `profiler/` — NCU/NSYS import, event model, timeline UI, annotations, A/B comparison;
- `toolchain/` — profiles and settings, tool resolvers, execution adapters (local, CLion SSH,
  plugin SSH for shared filesystems), diagnostics, cuda-gdb sessions;
- `ui/` — the GPU Dev console and the toolchain status bar.

Everything is registered in `src/main/resources/META-INF/plugin.xml`; a unit test resolves every
`com.gpudev.*` FQN from it, so a package move that forgets the registration fails the suite.

## Conventions & Patterns

- Kotlin, 4-space indentation; `detekt` must stay at zero findings (no new baseline entries or
  suppressions without a class-level justification).
- Prefer pure, Swing-free logic for parsers, command builders and state machines; pass clocks and
  environment in explicitly so they are unit-testable.
- Keep tests deterministic and fast; no network, no real remote host, no sleeps.
- Commits are path-limited and history stays linear (rebase/cherry-pick, no merge commits).
- Never create git worktrees (see below).
- Do not rename `@State` storage names or the `com.jakubjirak.gpudev.ultimate.*` settings files —
  that would drop users' saved profiles.
- Track work in `bd`, not markdown TODOs; close a task with the commit sha that finished it.

## Source File Headers

New Kotlin files start with this header:

```kotlin
/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
```

Do **not** copy the copyright line from an existing file: legacy files carry `Jakub Jirák`, and that
attribution stays untouched. Never add a header to an existing headerless file, and never rewrite
the header of a file you did not create. When you create a file, use the `Alex (github.com/lexasub)`
line above.

## Non-Interactive Shell Commands

**ALWAYS use non-interactive flags** with file operations to avoid hanging on confirmation prompts.

Shell commands like `cp`, `mv`, and `rm` may be aliased to include `-i` (interactive) mode on some systems, causing the agent to hang indefinitely waiting for y/n input.

**Use these forms instead:**
```bash
# Force overwrite without prompting
cp -f source dest           # NOT: cp source dest
mv -f source dest           # NOT: mv source dest
rm -f file                  # NOT: rm file

# For recursive operations
rm -rf directory            # NOT: rm -r directory
cp -rf source dest          # NOT: cp -r source dest
```

**Other commands that may prompt:**
- `scp` - use `-o BatchMode=yes` for non-interactive
- `ssh` - use `-o BatchMode=yes` to fail instead of prompting
- `apt-get` - use `-y` flag
- `brew` - use `HOMEBREW_NO_AUTO_UPDATE=1` env var

## Git Worktrees (do not create them)

**Work in the current working tree. Do NOT create git worktrees** — neither via
`git worktree add` nor via any agent/worktree helper tool — unless the user
explicitly asks for one in this session.

Why: parallel worktrees get forgotten. Work lands in a branch nobody merges, and
the worktree directory lingers on disk forever. Cleanup then costs more than the
parallelism was worth.

Instead:

- **Parallel subagents write to the same tree.** Assign each agent a disjoint set
  of files/modules so edits do not collide, and say so explicitly in the prompt.
- **Sequence overlapping work.** If two tasks must touch the same files
  (e.g. `GpuDevSettings.kt`), run them one after another, not in parallel.
- **Never let an agent create a worktree.** If an agent proposes one, decline and
  give it a file-scoped slice of the current tree instead.

If the user explicitly authorizes a worktree, then it is the owner's job to finish
it in the same session: commit, merge/cherry-pick into the main branch, remove the
worktree (`git worktree remove`), and delete the branch. No orphan worktrees.

## Beads Issue Tracker

This project uses **bd (beads)** for issue tracking. Use the `beads` skill at
`.agents/skills/beads/SKILL.md` (project install) or `~/.agents/skills/beads/SKILL.md`
(global install) for workflow guidance, then use the `bd` CLI for issue operations.

### Rules

- Use `bd` for ALL task tracking — do NOT create markdown TODO lists.
- Run `bd prime` when context is missing or stale; Codex 0.129.0+ can load it through native hooks.
- Keep persistent project memory in Beads via `bd remember`; do not create ad-hoc memory files.

**Architecture in one line:** issues live in a local Dolt DB; sync uses `refs/dolt/data` on your
git remote; `.beads/issues.jsonl` is a passive export. See
https://github.com/gastownhall/beads/blob/main/docs/core-concepts/sync-concepts.md for details and
anti-patterns.

## Agent Context Profiles

The managed Beads block is task-tracking guidance, not permission to override repository, user, or orchestrator instructions.

- **Conservative (default)**: Use `bd` for task tracking. Do not run git commits, git pushes, or Dolt remote sync unless explicitly asked. At handoff, report changed files, validation, and suggested next commands.
- **Minimal**: Keep tool instruction files as pointers to `bd prime`; use the same conservative git policy unless active instructions say otherwise.
- **Team-maintainer**: Only when the repository explicitly opts in, agents may close beads, run quality gates, commit, and push as part of session close. A current "do not commit" or "do not push" instruction still wins.

## Session Completion

This protocol applies when ending a Beads implementation workflow. It is subordinate to explicit user, repository, and orchestrator instructions.

1. **File issues for remaining work** - Create beads for anything that needs follow-up
2. **Run quality gates** (if code changed) - Tests, linters, builds
3. **Update issue status** - Close finished work, update in-progress items
4. **Handle git/sync by active profile**:
   ```bash
   # Conservative/minimal/default: report status and proposed commands; wait for approval.
   git status

   # Team-maintainer opt-in only, unless current instructions forbid it:
   git pull --rebase
   bd dolt push
   git push
   git status
   ```
5. **Hand off** - Summarize changes, validation, issue status, and any blocked sync/commit/push step

**Critical rules:**
- Explicit user or orchestrator instructions override this Beads block.
- Do not commit or push without clear authority from the active profile or the current user request.
- If a required sync or push is blocked, stop and report the exact command and error.
