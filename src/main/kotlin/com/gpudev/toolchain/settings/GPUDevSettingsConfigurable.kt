/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import com.intellij.openapi.options.Configurable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.Messages
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.GridLayout
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.ListSelectionModel

@Suppress("TooManyFunctions")
class GPUDevSettingsConfigurable : Configurable {

    private var panel: JComponent? = null
    private val profileListModel = DefaultListModel<ToolchainProfile>()
    private val profileList = JBList(profileListModel)
    private val editor = ToolchainProfileEditor()
    private val removeButton = JButton("Remove")

    private var workingProfiles = mutableListOf<ToolchainProfile>()
    private var workingSelectedId = ToolchainProfile.LOCAL_ID
    private var displayedId: String? = null
    private var updatingSelection = false
    /** Deferred "use for this project" from the wizard; applied only when Settings are applied. */
    private var pendingProjectSelection: Project? = null
    private var pendingProjectProfileId: String? = null

    override fun getDisplayName(): String = "GPU Dev Accelerator"

    override fun createComponent(): JComponent {
        if (panel == null) {
            panel = buildPanel()
            reset()
        }
        return panel!!
    }

    override fun isModified(): Boolean {
        saveDisplayed()
        val state = GpuDevSettings.getInstance().state
        return state.profiles != workingProfiles || state.selectedProfileId != workingSelectedId
    }

    override fun apply() {
        saveDisplayed()
        val state = GpuDevSettings.getInstance().state
        state.profiles = workingProfiles.map { it.deepCopy() }.toMutableList()
        state.selectedProfileId = workingSelectedId
        state.normalize()
        applyPendingProjectSelection()
        GpuToolchainTopics.notifyChanged()
    }

    override fun reset() {
        val state = GpuDevSettings.getInstance().state
        workingProfiles = state.profiles.map { it.deepCopy() }.toMutableList()
        if (workingProfiles.isEmpty()) workingProfiles.add(ToolchainProfile.local())
        workingSelectedId = workingProfiles.firstOrNull { it.id == state.selectedProfileId }?.id
            ?: workingProfiles.first().id
        displayedId = null
        pendingProjectSelection = null
        pendingProjectProfileId = null
        refreshList(workingSelectedId)
    }

    override fun disposeUIResources() {
        pendingProjectSelection = null
        pendingProjectProfileId = null
        editor.dispose()
        panel = null
    }

    private fun buildPanel(): JComponent {
        profileList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        profileList.cellRenderer = object : SimpleListCellRenderer<ToolchainProfile>() {
            override fun customize(
                list: JList<out ToolchainProfile>,
                value: ToolchainProfile?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean
            ) {
                text = value?.let { "${it.name}  (${it.kind.label})" }.orEmpty()
            }
        }
        profileList.addListSelectionListener { if (!it.valueIsAdjusting) onSelectionChanged() }

        val buttons = JPanel(GridLayout(0, 2, 4, 4)).apply {
            add(JButton("Add").apply {
                toolTipText = "Create a new toolchain profile"
                addActionListener { addProfile() }
            })
            add(JButton("Duplicate").apply {
                toolTipText = "Copy the selected toolchain profile"
                addActionListener { duplicateProfile() }
            })
            add(JButton("Rename…").apply {
                toolTipText = "Rename the selected toolchain profile"
                addActionListener { renameProfile() }
            })
            add(removeButton.apply {
                toolTipText = "Remove the selected toolchain profile"
                addActionListener { removeProfile() }
            })
        }

        val master = JPanel(BorderLayout(0, 4)).apply {
            add(JBScrollPane(profileList), BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
            preferredSize = Dimension(240, 400)
        }
        val details = JBScrollPane(editor.component).apply { preferredSize = Dimension(560, 440) }
        return JSplitPane(JSplitPane.HORIZONTAL_SPLIT, master, details).apply {
            resizeWeight = 0.3
            border = JBUI.Borders.empty()
        }
    }

    private fun refreshList(selectId: String) {
        updatingSelection = true
        profileListModel.clear()
        workingProfiles.forEach { profileListModel.addElement(it) }
        val index = workingProfiles.indexOfFirst { it.id == selectId }.coerceAtLeast(0)
        if (workingProfiles.isNotEmpty()) profileList.selectedIndex = index
        updatingSelection = false
        removeButton.isEnabled = workingProfiles.size > 1
        onSelectionChanged()
    }

    private fun onSelectionChanged() {
        if (updatingSelection) return
        saveDisplayed()
        val profile = workingProfiles.getOrNull(profileList.selectedIndex) ?: return
        workingSelectedId = profile.id
        displayedId = profile.id
        editor.load(profile)
    }

    private fun saveDisplayed() {
        val id = displayedId ?: return
        workingProfiles.firstOrNull { it.id == id }?.let(editor::save)
        profileList.repaint()
    }

    /**
     * Starts the guided wizard. The list is untouched while the modal wizard is open: the profile
     * exists only in the wizard's draft and is added here on Finish. Duplicate/Rename/Remove stay
     * instant as before.
     */
    private fun addProfile() {
        saveDisplayed()
        val projects = runCatching {
            ProjectManager.getInstance().openProjects.filter { !it.isDisposed }
        }.getOrDefault(emptyList())
        val wizard = ToolchainWizard(
            existingNames = workingProfiles.map { it.name },
            openProjects = projects,
            projectBasePath = projects.firstOrNull()?.basePath
        )
        if (!wizard.showAndGet()) return
        displayedId = null
        val profile = wizard.createdProfile()
        workingProfiles.add(profile)
        workingSelectedId = profile.id
        wizard.projectForOverride()?.let { project ->
            pendingProjectSelection = project
            pendingProjectProfileId = profile.id
        }
        refreshList(profile.id)
    }

    /** Applies the wizard's optional project override only after the settings themselves apply. */
    private fun applyPendingProjectSelection() {
        val project = pendingProjectSelection
        val id = pendingProjectProfileId
        pendingProjectSelection = null
        pendingProjectProfileId = null
        if (project == null || id == null || workingProfiles.none { it.id == id }) return
        runCatching { ProjectGpuDevSettings.getInstance(project).selectProfile(id) }
    }

    private fun duplicateProfile() {
        saveDisplayed()
        displayedId = null
        val source = workingProfiles.getOrNull(profileList.selectedIndex) ?: return
        val copy = source.deepCopy().apply {
            id = ToolchainProfile.newId()
            name = uniqueProfileName(workingProfiles.map { it.name }, "${source.name} copy")
        }
        workingProfiles.add(workingProfiles.indexOf(source) + 1, copy)
        workingSelectedId = copy.id
        refreshList(copy.id)
    }

    private fun removeProfile() {
        if (workingProfiles.size <= 1) return
        saveDisplayed()
        displayedId = null
        val index = profileList.selectedIndex.coerceAtLeast(0)
        val removed = workingProfiles.removeAt(index)
        if (workingSelectedId == removed.id) {
            workingSelectedId = workingProfiles[index.coerceAtMost(workingProfiles.lastIndex)].id
        }
        refreshList(workingSelectedId)
    }

    private fun renameProfile() {
        saveDisplayed()
        displayedId = null
        val profile = workingProfiles.getOrNull(profileList.selectedIndex) ?: return
        val name = Messages.showInputDialog("Toolchain name:", "Rename Toolchain", null, profile.name, null)
        if (name.isNullOrBlank()) return
        profile.name = name.trim()
        refreshList(profile.id)
    }
}

internal fun uniqueProfileName(existing: Collection<String>, base: String): String {
    if (base !in existing) return base
    var suffix = 2
    while ("$base $suffix" in existing) suffix++
    return "$base $suffix"
}
