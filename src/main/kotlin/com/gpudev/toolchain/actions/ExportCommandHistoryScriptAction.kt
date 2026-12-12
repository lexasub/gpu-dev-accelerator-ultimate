/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.gpudev.profiler.ui.ProfilerExportFiles
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.GpuCommandHistoryService
import com.gpudev.toolchain.exec.ReproducibleScript
import com.gpudev.toolchain.exec.ReproducibleScriptProfile
import com.gpudev.toolchain.settings.NvccBuildPreset
import com.gpudev.toolchain.settings.ToolchainProfile
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.project.DumbAware

/**
 * Writes the recorded GPU tool history as a runnable `bash` script for the active profile.
 *
 * The script itself is rendered by [ReproducibleScript] (pure, unit tested); this action only
 * snapshots the history and profile, asks for a file and hands the write to the profiler's shared
 * saver so the dialog, background write, VFS refresh and notification behave like every other
 * export. An empty history produces a notification, never an empty script.
 */
class ExportCommandHistoryScriptAction : AnAction(), DumbAware {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project != null
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val commands = GpuCommandHistoryService.getInstance(project).snapshot()
        if (commands.isEmpty()) {
            ProfilerExportFiles.notify(
                project,
                "No GPU tool commands to export",
                "Run a GPU tool action first; its command line is then replayable as a script.",
                NotificationType.INFORMATION
            )
            return
        }

        val profile = GpuToolchain.activeProfile(project)
        val path = ProfilerExportFiles.choose(
            project = project,
            title = "Export GPU Command Replay Script",
            description = "Write the recorded commands for profile '${profile.name}' as a bash script",
            defaultName = defaultFileName(profile)
        ) ?: return

        val script = ReproducibleScript.render(
            profile = facts(profile),
            commands = commands,
            generatedAtMs = System.currentTimeMillis()
        )
        ProfilerExportFiles.write(
            project = project,
            path = path,
            content = script,
            outcome = ProfilerExportFiles.Outcome(
                successTitle = "Exported ${commands.size} command(s) as a replay script",
                successDetail = "$path — run it with: bash ${path.fileName}",
                failureTitle = "Could not export the GPU command script"
            )
        )
    }

    /** Snapshot of the profile fields the script header and ssh reconstruction need. */
    private fun facts(profile: ToolchainProfile): ReproducibleScriptProfile = ReproducibleScriptProfile(
        name = profile.name,
        kind = profile.kind,
        host = profile.remote.host.trim(),
        user = profile.remote.user.trim(),
        port = profile.remote.port,
        environment = profile.environment.toList(),
        arch = profile.gpuArch.trim(),
        preset = presetLabel(profile.buildPreset),
        pluginVersion = pluginVersion()
    )

    private fun presetLabel(preset: NvccBuildPreset): String =
        if (preset.nvccFlags.isEmpty()) preset.label else "${preset.label} (${preset.nvccFlags.joinToString(" ")})"

    /** Plugin version for the header; blank when the descriptor is unavailable. */
    private fun pluginVersion(): String =
        runCatching { PluginManagerCore.getPlugin(PLUGIN_ID)?.version.orEmpty() }.getOrDefault("")

    private fun defaultFileName(profile: ToolchainProfile): String {
        val slug = profile.name.lowercase()
            .map { if (it.isLetterOrDigit()) it else '-' }
            .joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
        return "gpu-replay" + slug.takeIf(String::isNotEmpty)?.let { "-$it" }.orEmpty() + ".sh"
    }

    private companion object {
        val PLUGIN_ID: PluginId = PluginId.getId("com.jakubjirak.gpudev.ultimate")
    }
}
