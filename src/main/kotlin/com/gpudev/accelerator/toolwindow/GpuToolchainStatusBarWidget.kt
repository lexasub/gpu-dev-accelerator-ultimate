/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.toolwindow

import com.gpudev.accelerator.settings.GPUDevSettingsConfigurable
import com.gpudev.accelerator.settings.GpuDevSettings
import com.gpudev.accelerator.settings.GpuToolchainChangedListener
import com.gpudev.accelerator.settings.GpuToolchainTopics
import com.gpudev.accelerator.settings.ProjectGpuDevSettings
import com.gpudev.accelerator.settings.ToolchainPresentation
import com.gpudev.accelerator.settings.ToolchainProfile
import com.gpudev.accelerator.tools.ToolchainResolver
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Separator
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import java.awt.Component
import java.awt.event.MouseEvent

/**
 * Project status bar entry showing the active toolchain profile and its `-arch`.
 *
 * The text is resolved from the same [ToolchainResolver] the tool actions use, so it reflects the
 * project override and falls back like execution does. Clicking opens a radio-style profile
 * switcher plus an entry to the Settings page.
 */
class GpuToolchainStatusBarWidgetFactory : StatusBarWidgetFactory {

    override fun getId(): String = GpuToolchainStatusBarWidget.WIDGET_ID

    override fun getDisplayName(): String = "GPU Toolchain"

    override fun isAvailable(project: Project): Boolean = true

    override fun isEnabledByDefault(): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = GpuToolchainStatusBarWidget(project)
}

class GpuToolchainStatusBarWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.TextPresentation {

    private var statusBar: StatusBar? = null
    private val connection = ApplicationManager.getApplication().messageBus.connect(this)

    init {
        connection.subscribe(
            GpuToolchainTopics.PROFILE_CHANGED,
            GpuToolchainChangedListener {
                statusBar?.updateWidget(WIDGET_ID)
            }
        )
    }

    override fun ID(): String = WIDGET_ID

    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
    }

    override fun getText(): String =
        activeProfile()?.let(ToolchainPresentation::statusText) ?: "GPU: no toolchain"

    override fun getAlignment(): Float = Component.CENTER_ALIGNMENT

    override fun getTooltipText(): String? =
        activeProfile()?.let(ToolchainPresentation::tooltip)

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event ->
        showProfilePopup(event.component ?: statusBar?.component)
    }

    override fun dispose() {
        statusBar = null
    }

    private fun activeProfile(): ToolchainProfile? =
        runCatching { ToolchainResolver.resolve(project).profile }.getOrNull()

    private fun showProfilePopup(anchor: Component?) {
        if (anchor == null) return
        val state = GpuDevSettings.getInstance().state
        val projectSettings = ProjectGpuDevSettings.getInstance(project)
        val activeId = activeProfile()?.id
        val group = DefaultActionGroup()
        state.profiles.forEach { profile ->
            group.add(object : ToggleAction(
                ToolchainPresentation.displayName(profile),
                ToolchainPresentation.tooltip(profile),
                null
            ) {
                override fun isSelected(e: AnActionEvent): Boolean = profile.id == activeId

                override fun setSelected(e: AnActionEvent, state: Boolean) {
                    if (state) projectSettings.selectProfile(profile.id)
                }
            })
        }
        group.add(Separator.getInstance())
        group.add(object : AnAction("Toolchain Settings…") {
            override fun actionPerformed(e: AnActionEvent) {
                ShowSettingsUtil.getInstance()
                    .showSettingsDialog(project, GPUDevSettingsConfigurable::class.java)
            }
        })
        JBPopupFactory.getInstance()
            .createActionGroupPopup(
                "GPU Toolchain",
                group,
                DataContext.EMPTY_CONTEXT,
                JBPopupFactory.ActionSelectionAid.SPEEDSEARCH,
                true
            )
            .showUnderneathOf(anchor)
    }

    companion object {
        const val WIDGET_ID = "GpuToolchain"
    }
}
