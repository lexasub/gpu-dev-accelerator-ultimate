/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.actions

import com.gpudev.accelerator.settings.GPUDevSettingsConfigurable
import com.gpudev.accelerator.settings.GpuDevSettings
import com.gpudev.accelerator.settings.ProjectGpuDevSettings
import com.gpudev.accelerator.settings.ToolchainPresentation
import com.gpudev.accelerator.tools.ToolchainResolver
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project

/**
 * "GPU Toolchain" menu: radio-style selection of the project toolchain profile.
 *
 * Selecting a profile here is the per-run override — pick a host, then run Memory Check, Profile
 * Executable, Build CUDA Debug Executable, or cuda-gdb, and that action uses the chosen profile
 * without changing the application-wide default. "Settings…" opens the profile editor.
 */
class GpuToolchainActionGroup : ActionGroup("GPU Toolchain", "Choose the toolchain profile for this project", null) {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabledAndVisible = e.project != null &&
            GpuDevSettings.getInstance().state.profiles.isNotEmpty()
    }

    override fun getChildren(e: AnActionEvent?): Array<AnAction> {
        val project = e?.project ?: return emptyArray()
        return buildActions(project)
    }

    private fun buildActions(project: Project): Array<AnAction> {
        val state = GpuDevSettings.getInstance().state
        val projectSettings = ProjectGpuDevSettings.getInstance(project)
        val activeId = runCatching { ToolchainResolver.resolve(project).profile.id }.getOrNull()
        val actions = state.profiles.map { profile ->
            object : ToggleAction(
                ToolchainPresentation.displayName(profile),
                ToolchainPresentation.tooltip(profile),
                null
            ) {
                override fun isSelected(e: AnActionEvent): Boolean = profile.id == activeId

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    if (state) projectSettings.selectProfile(profile.id)
                }
            }
        }
        val settingsAction = object : AnAction("Toolchain Settings…") {
            override fun actionPerformed(e: AnActionEvent) {
                ShowSettingsUtil.getInstance()
                    .showSettingsDialog(project, GPUDevSettingsConfigurable::class.java)
            }
        }
        return (actions + listOf<AnAction>(Separator.getInstance(), settingsAction)).toTypedArray()
    }
}
