/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.ListCellRenderer
import javax.swing.SpinnerNumberModel

/** Detail editor for one [ToolchainProfile]; [load] and [save] always operate on deep copies. */
internal class ToolchainProfileEditor {

    private val idLabel = JBLabel()
    private val nameField = JBTextField()
    private val kindCombo = ComboBox(ToolchainKind.values())

    private val nvccField = executableField("nvcc")
    private val sanitizerField = executableField("compute-sanitizer")
    private val ncuField = executableField("Nsight Compute (ncu)")
    private val nsysField = executableField("Nsight Systems (nsys)")
    private val nvdisasmField = executableField("nvdisasm")
    private val nvidiaSmiField = executableField("nvidia-smi")
    private val cudaGdbField = executableField("cuda-gdb")
    private val archField = JBTextField()
    private val flagsField = JBTextField()
    private val debugHostCheckBox = JBCheckBox("Include host debug info in nvcc builds (-g)")
    private val debugDeviceCheckBox = JBCheckBox("Include device debug info in nvcc builds (-G)")
    private val toolTimeoutSpinner = JSpinner(SpinnerNumberModel(300, 10, 3600, 10))
    private val transferFilesCheckBox = JBCheckBox("Plugin-managed remote file transfers")

    private val hostField = JBTextField()
    private val portSpinner = JSpinner(SpinnerNumberModel(22, 1, 65535, 1))
    private val userField = JBTextField()
    private val targetField = JBTextField()
    private val identityFileField = executableField("SSH identity file")
    private val extraSshOptionsField = JBTextField()
    private val connectTimeoutSpinner = JSpinner(SpinnerNumberModel(10, 1, 600, 1))

    private val mappingModeCombo = ComboBox(PathMappingMode.values())
    private val localRootField = folderField("Local project root")
    private val remoteRootField = folderField("Remote project root")
    private val caseSensitiveCheckBox = JBCheckBox("Local roots are case-sensitive")

    val component: JComponent by lazy { build() }

    init {
        kindCombo.renderer = enumRenderer { it.label }
        mappingModeCombo.renderer = enumRenderer { it.label }
        kindCombo.addActionListener { updateEnablement() }
        mappingModeCombo.addActionListener { updateEnablement() }

        idLabel.font = JBUI.Fonts.label()
        idLabel.toolTipText = "Stable identifier referenced by the selected toolchain"
        nameField.toolTipText = "Display name shown in the toolchain list"
        transferFilesCheckBox.toolTipText =
            "Off by default for shared mounts or CLion-synchronized projects. " +
                "Enable only when plugin-managed source uploads and output downloads are needed."
        archField.toolTipText = "e.g. sm_86 — passed as -arch=<value>; empty = nvcc default"
        flagsField.toolTipText = "Extra flags appended to every nvcc invocation, e.g. -O3 --use_fast_math"
        debugHostCheckBox.toolTipText =
            "Pass -g: host-side debug info. Kernels stay optimized; add -lineinfo for source correlation."
        debugDeviceCheckBox.toolTipText =
            "Pass -G: device-side debug info for cuda-gdb. Disables device optimizations (forced -O0), " +
                "so use it only for debug builds."
        cudaGdbField.toolTipText = "Path to cuda-gdb; empty = resolve cuda-gdb on PATH"
        targetField.toolTipText =
            "Remote working root for the Plugin SSH toolchain: commands that do not set their own " +
                "directory run here. Empty = ssh login directory. The path must exist on the host; " +
                "CLion SSH profiles ignore it because CLion owns its deployment mapping."
        extraSshOptionsField.toolTipText = "Extra options passed to ssh, e.g. -o StrictHostKeyChecking=no"
    }

    fun load(profile: ToolchainProfile) {
        idLabel.text = profile.id
        nameField.text = profile.name
        kindCombo.selectedItem = profile.kind
        nvccField.text = profile.nvccPath
        sanitizerField.text = profile.sanitizerPath
        ncuField.text = profile.ncuPath
        nsysField.text = profile.nsysPath
        nvdisasmField.text = profile.nvdisasmPath
        nvidiaSmiField.text = profile.nvidiaSmiPath
        cudaGdbField.text = profile.cudaGdbPath
        archField.text = profile.gpuArch
        flagsField.text = profile.extraNvccFlags
        debugHostCheckBox.isSelected = profile.nvccDebugHost
        debugDeviceCheckBox.isSelected = profile.nvccDebugDevice
        toolTimeoutSpinner.value = profile.toolTimeoutSeconds
        transferFilesCheckBox.isSelected = profile.transferRemoteFiles
        hostField.text = profile.remote.host
        portSpinner.value = profile.remote.port
        userField.text = profile.remote.user
        targetField.text = profile.remote.target
        identityFileField.text = profile.remote.identityFile
        extraSshOptionsField.text = profile.remote.extraSshOptions
        connectTimeoutSpinner.value = profile.remote.connectTimeoutSeconds
        mappingModeCombo.selectedItem = profile.mapping.mode
        localRootField.text = profile.mapping.localRoot
        remoteRootField.text = profile.mapping.remoteRoot
        caseSensitiveCheckBox.isSelected = profile.mapping.caseSensitive
        updateEnablement()
    }

    fun save(profile: ToolchainProfile) {
        profile.name = nameField.text.trim()
        profile.kind = selectedKind()
        profile.nvccPath = nvccField.text.trim()
        profile.sanitizerPath = sanitizerField.text.trim()
        profile.ncuPath = ncuField.text.trim()
        profile.nsysPath = nsysField.text.trim()
        profile.nvdisasmPath = nvdisasmField.text.trim()
        profile.nvidiaSmiPath = nvidiaSmiField.text.trim()
        profile.cudaGdbPath = cudaGdbField.text.trim()
        profile.gpuArch = archField.text.trim()
        profile.extraNvccFlags = flagsField.text.trim()
        profile.nvccDebugHost = debugHostCheckBox.isSelected
        profile.nvccDebugDevice = debugDeviceCheckBox.isSelected
        profile.toolTimeoutSeconds = toolTimeoutSpinner.value as Int
        profile.transferRemoteFiles = transferFilesCheckBox.isSelected
        profile.remote.host = hostField.text.trim()
        profile.remote.port = portSpinner.value as Int
        profile.remote.user = userField.text.trim()
        profile.remote.target = targetField.text.trim()
        profile.remote.identityFile = identityFileField.text.trim()
        profile.remote.extraSshOptions = extraSshOptionsField.text.trim()
        profile.remote.connectTimeoutSeconds = connectTimeoutSpinner.value as Int
        profile.mapping.mode = mappingModeCombo.selectedItem as? PathMappingMode ?: PathMappingMode.IDENTITY
        profile.mapping.localRoot = localRootField.text.trim()
        profile.mapping.remoteRoot = remoteRootField.text.trim()
        profile.mapping.caseSensitive = caseSensitiveCheckBox.isSelected
    }

    private fun updateEnablement() {
        val remote = selectedKind() != ToolchainKind.LOCAL
        val prefix = remote && mappingModeCombo.selectedItem == PathMappingMode.PREFIX_PAIR
        listOf(
            hostField, portSpinner, userField, targetField, identityFileField,
            extraSshOptionsField, connectTimeoutSpinner, transferFilesCheckBox
        ).forEach { it.isEnabled = remote }
        mappingModeCombo.isEnabled = remote
        listOf(localRootField, remoteRootField, caseSensitiveCheckBox).forEach { it.isEnabled = prefix }
    }

    private fun selectedKind(): ToolchainKind =
        kindCombo.selectedItem as? ToolchainKind ?: ToolchainKind.LOCAL

    private fun build(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("Profile id:", idLabel)
        .addLabeledComponent("Name:", nameField)
        .addLabeledComponent("Kind:", kindCombo)
        .addComponent(TitledSeparator("Tool executables"))
        .addLabeledComponent("nvcc path (empty = PATH):", nvccField)
        .addLabeledComponent("compute-sanitizer path:", sanitizerField)
        .addLabeledComponent("Nsight Compute (ncu) path:", ncuField)
        .addLabeledComponent("Nsight Systems (nsys) path:", nsysField)
        .addLabeledComponent("nvdisasm path:", nvdisasmField)
        .addLabeledComponent("nvidia-smi path:", nvidiaSmiField)
        .addLabeledComponent("cuda-gdb path:", cudaGdbField)
        .addLabeledComponent("GPU architecture (-arch):", archField)
        .addLabeledComponent("Extra nvcc flags:", flagsField)
        .addComponent(debugHostCheckBox)
        .addComponent(debugDeviceCheckBox)
        .addLabeledComponent("Tool timeout (seconds):", toolTimeoutSpinner)
        .addComponent(transferFilesCheckBox)
        .addComponent(TitledSeparator("Remote SSH"))
        .addLabeledComponent("Host:", hostField)
        .addLabeledComponent("Port:", portSpinner)
        .addLabeledComponent("User:", userField)
        .addLabeledComponent("Remote working root (Plugin SSH):", targetField)
        .addLabeledComponent("Identity file:", identityFileField)
        .addLabeledComponent("Extra ssh options:", extraSshOptionsField)
        .addLabeledComponent("Connect timeout (seconds):", connectTimeoutSpinner)
        .addComponent(TitledSeparator("Path mapping"))
        .addLabeledComponent("Mode:", mappingModeCombo)
        .addLabeledComponent("Local root:", localRootField)
        .addLabeledComponent("Remote root:", remoteRootField)
        .addComponent(caseSensitiveCheckBox)
        .addComponentFillVertically(JPanel(), 0)
        .panel

    private fun executableField(title: String): TextFieldWithBrowseButton =
        TextFieldWithBrowseButton().also {
            it.addBrowseFolderListener(
                "Select $title",
                null,
                null,
                FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
            )
        }

    private fun folderField(title: String): TextFieldWithBrowseButton =
        TextFieldWithBrowseButton().also {
            it.addBrowseFolderListener(
                "Select $title",
                null,
                null,
                FileChooserDescriptorFactory.createSingleFolderDescriptor()
            )
        }

    private fun <T> enumRenderer(presentation: (T) -> String): ListCellRenderer<in T> =
        object : SimpleListCellRenderer<T>() {
            override fun customize(
                list: JList<out T>,
                value: T?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean
            ) {
                text = value?.let(presentation).orEmpty()
            }
        }
}
