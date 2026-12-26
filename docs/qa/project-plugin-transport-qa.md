# Project plugin + KV Transport manual QA checklist

Manual UI QA for the project-plugin lifecycle and the `GPU Profiler → KV Transport` tab.
This checklist is performed by hand in a running IDE; it is not a claim that automated UI tests
cover these flows. Unit/contract tests live in the repository, but every checkbox below needs a
human to select files, click buttons and inspect the rendered tab.

References:

- `docs/project-plugins.md` — manifest, capabilities, command runner, report schema, failure model.
- `docs/project-plugins-quickstart.md` — attach/reload/log/report flow.
- `src/main/kotlin/com/gpudev/transport/ui/TransportTab.kt` and `TransportPanel.kt` — buttons and UI text.
- `src/main/resources/project-plugin-template/` — shipped skeleton plugin.
- `dissagr` project plugin README (private checkout outside this repo, e.g.
  `/mnt/nfs/src/dissagr-gpudev-plugin`) — real plugin facts: `dissagr`, roles `prefill`/`decode` on
  `192.168.2.109` (profile `plugin-ssh`), budget patterns including `first_token`, commands
  `transport-report` and `kernel-inventory`.

Do not commit the dissagr plugin directory or any real project log into this repository; keep QA
artifacts under `/tmp`.

## Prerequisites

- A running IDE with the `gpu-dev` plugin loaded and a disposable project open.
- A copy of `src/main/resources/project-plugin-template/` (from source or unpacked from the plugin
  zip) copied OUTSIDE the repository, for example `/tmp/qa-plugin/`.
- A readable regular text file to act as a transport log, for example `/tmp/qa-transport.log`.
  With the template `example_transport.py` any readable file is accepted and produces a minimal
  schema-1 report with zero requests and a warning.
- For real report checks: the `dissagr` plugin directory and a real engine log containing stamped
  `announce:`, `credit:`, `decode: imported KV`, `retransmit:`, and `token relay` lines.
- For NSYS checks: a real `.nsys-rep` with `KERNEL`/`MEMCPY`/`GPU_WORK` events, and one with only
  API/CPU rows or zero GPU work (negative case).

## A. Happy path — template copy through transport report

### A1. Fresh copy of the template

- [ ] Copy `project-plugin-template/` to `/tmp/qa-plugin/` keeping `plugin.json`, `data/`,
      `scripts/`, `README.md`. Confirm the copy is outside the project repository.
- [ ] Edit `plugin.json`: set `id` to a valid per-project id (`[a-z0-9][a-z0-9-]{1,31}`, e.g.
      `qa-example`) and a non-blank `name`. Leave `apiVersion` at `1`.
- [ ] Confirm the template manifest still has `provides: ["kernels","presets","transport"]`,
      matching payload keys, and `commands` containing `hello` and `transport-report`
      (`transport-report` lists `{plugin}`, `{log}`, `{out}` and `timeoutMs: 5000`).
- [ ] Confirm `pointer.example` is ignored by the loader (no discovery from pointer files).

### A2. Open the tab and attach

- [ ] Open `GPU Profiler` tool window and select the `KV Transport` tab.
- [ ] With no plugin attached, the status line reads `No plugin attached` and the body shows
      `No transport report loaded. Run the plugin's transport-report command.`
- [ ] The GPU section shows the honest note
      `GPU bubble: needs NSYS report (transport data has no GPU ranges)` and no strip is drawn.
- [ ] Click `Attach plugin…` and choose `/tmp/qa-plugin/` (the folder containing `plugin.json`).
- [ ] While validation runs, status shows `Attaching plugin…` and the Attach/Reload/Detach/Run
      buttons are disabled until it finishes (no EDT freeze).

### A3. Validation status

- [ ] Status line shows `Plugin: qa-example @ qa-plugin (valid)` (no warnings).
- [ ] Hovering the status shows the absolute plugin directory in the tooltip (and the log path once
      selected).
- [ ] Reopen/switch away and back to the tab: the plugin is re-read/re-validated in the background
      and the status returns to valid. No IDE restart is required.

### A4. Select the log file

- [ ] Click `Log file…` and choose `/tmp/qa-transport.log`.
- [ ] Status reads `Loaded: log qa-transport.log`; tooltip shows its absolute path.
- [ ] Reopen the tab: status ends with `· log: qa-transport.log`, showing the selection is
      remembered per project.

### A5. Run transport-report (template)

- [ ] Click `Run transport-report`.
- [ ] Status shows `Running transport-report…`, then
      `Loaded: transport report from qa-example (0 request(s))`.
- [ ] Report panel header: `Transport · /tmp/qa-transport.log`; meta line shows
      `timestamps: none · requests: 0 · warnings: 1`; warnings line shows
      `Warnings (1): Example template report: ...`.
- [ ] Phase budget shows `no phase budget recorded` and no stacked bar.
- [ ] Per-request section shows `Report loaded, but it contains 0 requests.`
- [ ] Request table is empty (0 rows).

### A6. Report panel — requests, budget, warnings, first token (real dissagr plugin/log)

- [ ] Detach and attach the real `dissagr` plugin directory; status shows `Plugin: dissagr @ ... (valid)`.
- [ ] Select a real stamped `dissagr` engine log with `Log file…`.
- [ ] Click `Run transport-report`; status reports `Loaded: transport report from dissagr (N request(s))`.
- [ ] Header title shows `Transport · <source>` or `source not reported`; meta line reports optional
      transport kind, timestamp mode, request count, warning count and dominant phase when phases
      exist.
- [ ] **Requests:** request table columns are `Request`, `KV bytes`, `Segments`, `Retx`,
      `Transfer (ms)`, `Credits`, `Log line`; the `Credits` column is hidden when no request carries
      credits; rows match the log's announced requests; missing fields render as `—`, never as a
      fabricated `0`.
- [ ] **Budget:** phase budget stacked bar and legend show `<phase> <ms> ms (<pct>%)` for each phase;
      percentages are between 0.0 and 100.0 and sum visually.
- [ ] **Per-request bars:** `KV transfer per request` shows up to 8 rows
      (`#<request> · kv <bytes> · segments <n> · retx <n>`, `transfer <ms> ms · first token <ms> ms`);
      more than 8 requests shows `+N more request(s) listed in the table below`.
- [ ] **First token:** when the log has a usable `token relay ... idx=0` line with stamped announce,
      the bar row shows `first token <N> ms`; when absent/unstamped/duplicated/backwards, it shows
      `first token —` and a warning is shown in the header, never a guessed value.
- [ ] **Warnings:** warnings line lists each warning (or `Warnings: none`); warnings are not hidden
      and match the report JSON.
- [ ] Verify the report's `warnings` and `requests` against the JSON written by the plugin (e.g.
      run the plugin script manually to a temp file and compare counts/values).
- [ ] Report values come from the log/report; nothing is fabricated or inferred from unrelated
      network paths.

### A7. Import NSYS and bubbles/strip

- [ ] Without an NSYS report, click `Refresh NSYS bubbles`: status reads
      `No NSYS report loaded. Use Import NSYS… first.` and GPU note remains the "needs NSYS report"
      line.
- [ ] Click `Import NSYS…`, select a real `.nsys-rep` containing GPU work events
      (`KERNEL`/`MEMCPY`/`GPU_WORK`).
- [ ] When import completes, the GPU section updates (listener refresh): title
      `GPU bubbles · NSYS report`, details lines for `window: <a>–<b> ns`, `GPU busy: ... ms · GPU gap: ... ms`,
      `bubble ratio: ...%`, `ranges: <n> busy · <n> gap`.
- [ ] The horizontal bubble strip is visible: track, blue busy spans and amber gap spans; hovering
      shows tooltip `GPU bubble ratio: ...%`. Busy/gap spans are clipped to the window and do not
      overlap.
- [ ] Click `Refresh NSYS bubbles` again: status reports
      `Loaded: NSYS bubbles (busy <x> ms, idle <y> ms)` and the panel is unchanged/stable.
- [ ] The GPU section remains visible both with a loaded transport report and in the empty-report
      state (it is independent of the transport card).
- [ ] Loading a transport report never creates GPU ranges or a bubble strip on its own; transport
      data has no GPU ranges.

### A8. Detach and reload

- [ ] Click `Reload` after editing a copy of the plugin (e.g. valid change): status re-validates
      without restart; changed payload values are picked up.
- [ ] Delete or rename a payload referenced by the manifest, click `Reload`: status shows
      `... (invalid, N error(s), ...: <first error>)`, the plugin is loaded=invalid, and
      `Run transport-report` refuses with a message naming the plugin and first error.
- [ ] Restore the file and click `Reload`: valid again, no restart.
- [ ] Click `Detach`: status becomes `No plugin attached`, panel shows
      `No plugin attached. Attach a plugin to run transport-report.`, tooltip is cleared, and the
      stored plugin path is gone (reopen tab / restart IDE: no plugin attached).
- [ ] Reattach after Detach works as in A2–A3.
- [ ] Edit the plugin on disk WITHOUT clicking Reload: UI does not auto-reload (no file watcher);
      only explicit `Reload` re-reads it.

## B. Negative cases

### B1. No plugin

- [ ] With no plugin attached, click `Run transport-report`: status reads
      `No plugin attached. Use Attach plugin… first.`; no process runs, panel stays empty.
- [ ] With no plugin attached, click `Reload`: status continues to show `No plugin attached`.

### B2. Bad manifest

- [ ] Attach a directory with NO `plugin.json`: status shows invalid with the missing/unreadable
      `plugin.json` reason; commands do not run.
- [ ] Attach a copy with a JSON comment or malformed JSON in `plugin.json`: invalid; status names
      the syntax/JSON problem and file.
- [ ] Attach a copy with an unknown top-level manifest key (e.g. `"transportt"`): invalid (unknown
      manifest keys are errors), first error names `plugin.json` / the field.
- [ ] Attach a copy with `id` `"X"` or too short (must match `[a-z0-9][a-z0-9-]{1,31}`): invalid;
      error points at id.
- [ ] Attach a copy with `apiVersion: 2`: invalid; error points at unsupported API version.
- [ ] Attach a copy where a `provides` entry has no payload key or a payload key is not in
      `provides`: invalid; message says capability and payload disagree / payload missing.
- [ ] Attach a copy with an unknown top-level payload key (e.g. extra key in `data/transport.json`):
      plugin remains **valid** and status shows `(valid, 1 warning(s): ...)`; warning visible.
- [ ] Attach a copy with an invalid Java regex in a budget/kernel pattern: invalid; error names
      the payload file and field path (e.g. `data/transport.json:budget.<name>`).
- [ ] Attach a copy with unknown placeholder `{typo}` in `argv`, missing `timeoutMs`, timeout
      outside 1 s…30 min, shell-style argv tricks, or `outputs` containing `../x` / duplicates:
      invalid; error names the command/field; no process is launched.
- [ ] With any invalid plugin, `Run transport-report` is refused and reports
      `Cannot run transport-report: plugin is not valid — ...` naming the first error.
- [ ] Every invalid case is shown in the tab status/panel, not as an IDE error dialog/stack trace.

### B3. Workdir escape

- [ ] Create a copy with a command `workdir: "../"` (or an absolute path like `/tmp`):
      `Reload` → invalid; message includes
      `workdir must be a relative path inside the plugin directory` (or `workdir must be relative`
      for leading separator).
- [ ] Create a copy with a `workdir` pointing to a missing directory or to a regular file inside the
      plugin: invalid; message includes
      `workdir must resolve to an existing directory inside the plugin directory`.
- [ ] Create a copy with a symlink `wd -> /tmp` inside the plugin and `workdir: "wd"`: invalid
      (symlink escape rejected); no command runs with a cwd outside the plugin.
- [ ] A payload path escaping via `../`, an absolute path, or a symlink leaving the plugin
      directory is likewise rejected with an error naming the path/field.

### B4. Log is a directory / invalid log

- [ ] Click `Log file…` and pick a directory (e.g. the project root; the chooser filters to files,
      so test also by a persisted/controlled path if needed): it is refused with a message like
      `log file does not exist or is not a regular file: ...`; previous valid selection is not lost.
- [ ] Remove/unreadable log selected previously, then click `Run transport-report`: preflight
      refuses before launch with a `{log}`/log-file message (or the plugin's command rejects the
      log file with a clear error naming the command/exit code); no partial report is parsed.
- [ ] A plugin whose `transport-report` uses `{log}` with no log chosen: status reads
      `Cannot run transport-report: it needs a log file. Choose one with Log file… first`; nothing
      runs.
- [ ] A directory chosen as `{log}` is rejected before launching any process whenever validated via
      `Log file…`/preflight; the command does not receive a directory path.

### B5. No GPU work in NSYS

- [ ] Import an NSYS report that has only API/CPU rows or only zero-duration rows (no positive-duration
      `KERNEL`/`MEMCPY`/`GPU_WORK`): GPU note reads
      `GPU bubble: no GPU work events in NSYS report`; the strip is hidden and no ranges are shown.
- [ ] Click `Refresh NSYS bubbles` for that report: status reads
      `No NSYS GPU work events found; no bubbles to show.` and no fake bubbles/zero-length spans are
      drawn.
- [ ] Confirm `API` rows and zero/negative-duration rows are excluded from busy time and window.

### B6. No transport match / no report

- [ ] Run `transport-report` on a log that matches no transport lines (e.g. template example script
      with any readable file, or dissagr log with unrelated text): report loads with 0 requests,
      `Report loaded, but it contains 0 requests.`, warnings say no transport log lines matched (or
      the plugin's equivalent warning); no guessed requests.
- [ ] A plugin that does not declare `transport-report` (only other commands or no commands):
      `Run transport-report` refuses with
      `No 'transport-report' command declared (available: ...)` or
      `No commands declared (expected 'transport-report').`; no process launches.
- [ ] A `transport-report` command that exits non-zero, times out, writes no `{out}` file, writes
      invalid JSON, wrong `schema` (not `1`), or > 4 MiB: status/panel shows a clear
      `Cannot run transport-report: ...` error naming the command/exit code/stream summary; no
      partial report is shown; the per-run temp dir is cleaned up.
- [ ] `Load JSON…` with a non-report JSON or wrong schema shows
      `No transport report found in this file. Run the plugin's transport-report command.` plus the
      status reason; valid JSON report loads as fallback.
- [ ] `Load JSON…` on a missing/non-regular/oversized file shows a clear `Cannot read ...` message;
      no crash.

## C. Isolation and persistence checks

- [ ] Attach plugin in project A; open project B: project B shows `No plugin attached` (path is
      project-scoped, not application-wide).
- [ ] Project scoped setting persists across restart (`gpu-dev-project-plugin.xml` per project); no
      plugin data is written into the project repository by the IDE/plugin loader.
- [ ] Switch to another plugin directory with `Attach plugin…`: the previous path is replaced (at
      most one attached plugin per project).
- [ ] Plugin is not listed in IDE Plugin Manager and never requires an IDE restart to attach,
      reload, run or detach.
- [ ] No network access is needed for attach/validate/run; all command execution is local
      `ProcessBuilder` argv without a shell.

## Result record

Record date, IDE build, plugin build/commit, host OS, plugin directory (redacted if needed), log
path, NSYS report path, and for each section: PASS / FAIL with the observed status/panel text and a
screenshot path. File any failures in `bd` with the failing checkbox id.
