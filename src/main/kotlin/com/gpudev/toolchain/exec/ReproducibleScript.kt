/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import com.gpudev.hostkit.remote.CommandOrigin
import com.gpudev.hostkit.remote.CommandRedaction
import com.gpudev.hostkit.remote.EnvironmentVariables
import com.gpudev.hostkit.remote.ExecutedCommand
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.hostkit.remote.SshCommandLine
import java.time.Instant

/**
 * The profile facts a replay script needs. Deliberately a flat snapshot rather than a
 * [com.gpudev.toolchain.settings.ToolchainProfile]: rendering must not depend on settings state,
 * so it can be unit tested without an IDE, and a script describes the profile as it was when the
 * export ran rather than as it may look after a later settings edit.
 */
internal data class ReproducibleScriptProfile(
    val name: String,
    val kind: ToolchainKind,
    val host: String = "",
    val user: String = "",
    val port: Int = 22,
    /** Raw `KEY=value` entries from the profile; secrets are filtered when rendering. */
    val environment: List<String> = emptyList(),
    /** `gpuArch`, e.g. `sm_86`; blank means "nvcc default". */
    val arch: String = "",
    /** Human-readable nvcc build preset, e.g. `Profile (-O3 -lineinfo)`. */
    val preset: String = "",
    val pluginVersion: String = ""
) {
    val target: String get() = if (user.isBlank()) host else "$user@$host"
    val hostPort: String get() = if (port == ReproducibleScript.DEFAULT_SSH_PORT) target else "$target:$port"
}

/**
 * Renders the recorded command history as a POSIX `bash` script that replays it.
 *
 * The command text in [com.gpudev.hostkit.remote.ExecutedCommand] is already redacted and already shell-quoted by the
 * adapter that ran it, so rendering mostly prefixes context instead of re-quoting:
 *
 * - [com.gpudev.hostkit.remote.CommandOrigin.LOCAL] lines are emitted verbatim.
 * - [com.gpudev.hostkit.remote.CommandOrigin.PLUGIN_SSH] lines are the complete local `ssh ...` invocation and are emitted
 *   verbatim as well.
 * - [com.gpudev.hostkit.remote.CommandOrigin.CLION_SSH] lines are only the remote shell command (CLion owns the connection
 *   and exposes no local ssh line), so they are wrapped as `ssh <user@host> '<remote command>'`
 *   built from the profile. Without a profile host they are emitted as a commented placeholder and
 *   the header warns that they cannot run as-is.
 *
 * Policies, chosen once and applied everywhere:
 *
 * 1. **Ordering** follows the history (oldest first), because a replay must preserve dependency
 *    order; origins are shown as section comments whenever the origin changes, not as a regrouping
 *    that would reorder commands.
 * 2. **Failures** are replayed, not skipped: a command recorded with a non-zero exit runs inside a
 *    `set +e` region and its actual status is echoed, so a replay keeps going after an expected
 *    failure. Commenting such lines out would hide the very run the script exists to reproduce.
 * 3. **Environment**: profile variables are emitted once as `export KEY='value'` at the top for
 *    readers and CI parity. The recorded command lines already carry their own inline assignments,
 *    which therefore take precedence; the renderer never appends a second prefix. Secret-looking
 *    variables are not exported at all, only mentioned by name in a comment.
 * 4. **Redaction** reuses [com.gpudev.hostkit.remote.CommandRedaction]: no secret value can enter the script through the
 *    profile, and any `***` already present in a recorded line is called out in the header so the
 *    user knows a real credential must be supplied before running.
 * 5. **One line per command**: control characters inside a recorded command (only possible with
 *    pathological file names) are flattened to spaces so the script stays line-oriented.
 */
internal object ReproducibleScript {

    const val DEFAULT_SSH_PORT = 22

    private val MASKED_ASSIGNMENT = Regex("""\b([A-Za-z_][A-Za-z0-9_]*)=\*\*\*""")
    private val MASKED_FLAG = Regex("""(?:^|\s)(-{1,2}[A-Za-z0-9][A-Za-z0-9_-]*)\s+\*\*\*(?=\s|$)""")

    /**
     * Full script for [profile] and [commands] (oldest first). Total: an empty history renders a
     * valid, header-only script; the action refuses to save one instead.
     */
    fun render(
        profile: ReproducibleScriptProfile,
        commands: List<ExecutedCommand>,
        generatedAtMs: Long
    ): String = buildString {
        append(header(profile, commands, generatedAtMs))
        appendEnvironment(profile)

        var section: CommandOrigin? = null
        commands.forEach { command ->
            if (command.origin != section) {
                section = command.origin
                appendLine()
                appendLine("# ---- ${command.origin.label} commands ----")
                if (command.origin == CommandOrigin.CLION_SSH) appendClionNote(profile)
            }
            appendLine()
            appendCommand(profile, command)
        }
    }

    private fun header(
        profile: ReproducibleScriptProfile,
        commands: List<ExecutedCommand>,
        generatedAtMs: Long
    ): String = buildString {
        val failed = commands.count { it.exitCode != 0 }
        appendLine("#!/usr/bin/env bash")
        appendLine("#")
        appendLine("# Replay of GPU tool commands recorded by GPU Dev Accelerator" +
            profile.pluginVersion.takeIf(String::isNotBlank)?.let { " $it" }.orEmpty() + ".")
        appendLine("# Profile:  ${profile.name} (${profile.kind.label})")
        appendLine("# Backend:  ${profile.kind.label}")
        appendLine("# Host:     ${profile.hostPort.takeIf { profile.kind != ToolchainKind.LOCAL } ?: "this machine"}")
        appendLine("# Arch:     ${profile.arch.ifBlank { "nvcc default" }}")
        appendLine("# Preset:   ${profile.preset.ifBlank { "nvcc default" }}")
        appendLine("# Generated: ${Instant.ofEpochMilli(generatedAtMs)}")
        appendLine("# Commands: ${commands.size} recorded" +
            " (${commands.size - failed} succeeded, $failed failed)")
        appendLine("#")
        appendLine("# Run with: bash <this-file>   (the file is not written with the executable bit)")
        appendLine("#")
        appendLine("# Environment: profile variables are exported once below; each command already")
        appendLine("#   carries its own inline assignments, and those win over the exports.")
        appendLine("# Redaction:   values recorded as *** are credentials and are intentionally lost.")
        appendLine("#   Export the real value before running, or edit the *** placeholders.")
        appendLine("# Failures:    commands recorded with a non-zero exit are re-run under `set +e`")
        appendLine("#   so the replay continues; their actual status is echoed but not enforced.")

        val masked = commands.flatMap { command ->
            MASKED_ASSIGNMENT.findAll(command.command).map { it.groupValues[1] } +
                MASKED_FLAG.findAll(command.command).map { it.groupValues[1] }
        }.distinct()
        if (masked.isNotEmpty()) {
            appendLine("#")
            appendLine("# Redacted in recorded commands: ${masked.joinToString(", ")}")
        }

        if (commands.any { it.origin == CommandOrigin.CLION_SSH } && profile.host.isBlank()) {
            appendLine("#")
            appendLine("# WARNING: some commands ran through CLion's SSH toolchain, but profile")
            appendLine("#   '${profile.name}' has no host configured. Those commands are emitted as")
            appendLine("#   commented placeholders with <host> as the destination.")
        }
        appendLine()
        appendLine("set -euo pipefail")
    }

    private fun StringBuilder.appendEnvironment(profile: ReproducibleScriptProfile) {
        val variables = EnvironmentVariables.parse(profile.environment)
        if (variables.isEmpty()) return
        appendLine()
        appendLine("# Profile environment (key values, quoted for a POSIX shell).")
        variables.forEach { variable ->
            if (CommandRedaction.isSecretName(variable.name)) {
                appendLine("# ${variable.name} is a credential; not exported. Set it in your environment.")
            } else {
                appendLine("export ${variable.name}=${SshCommandLine.quote(variable.value)}")
            }
        }
    }

    private fun StringBuilder.appendClionNote(profile: ReproducibleScriptProfile) {
        appendLine("# NOTE: these commands ran through CLion's remote toolchain, which owns the")
        appendLine("#   connection. The ssh lines below are reconstructed from the profile, not")
        appendLine("#   captured from the original run.")
        if (profile.host.isBlank()) {
            appendLine("#   No host is configured for this profile, so they are placeholders.")
        }
    }

    private fun StringBuilder.appendCommand(profile: ReproducibleScriptProfile, command: ExecutedCommand) {
        val failed = command.exitCode != 0
        val context = if (failed) " (exit ${command.exitCode}) FAILED" else " (exit 0)"
        appendLine("# [${command.toolName}] ${Instant.ofEpochMilli(command.timestampMs)}$context")

        val line = when (command.origin) {
            CommandOrigin.LOCAL, CommandOrigin.PLUGIN_SSH -> singleLine(command.command)
            CommandOrigin.CLION_SSH -> clionLine(profile, command.command)
        }
        if (line == null) {
            appendLine("# skipped: the profile has no host, so this command cannot be replayed.")
            return
        }

        if (failed) {
            appendLine("set +e")
            appendLine(line)
            appendLine("status=\$?")
            appendLine("set -e")
            appendLine("[ \"\$status\" -eq 0 ] || echo \"replay: command exited \$status;" +
                " the original run failed with exit ${command.exitCode}\" >&2")
        } else {
            appendLine(line)
        }
    }

    /** Wraps a CLion remote command in a local ssh invocation, or `null` without a host. */
    private fun clionLine(profile: ReproducibleScriptProfile, remoteCommand: String): String? {
        if (profile.host.isBlank()) return null
        val port = if (profile.port == DEFAULT_SSH_PORT) "" else "-p ${profile.port} "
        return "ssh $port${SshCommandLine.quote(profile.target)} ${SshCommandLine.quote(singleLine(remoteCommand))}"
    }

    /** Folds control characters so every command occupies exactly one line of the script. */
    private fun singleLine(command: String): String = command
        .replace("\r\n", " ")
        .replace('\n', ' ')
        .replace('\r', ' ')
        .replace('\t', ' ')
        .trim()
}
