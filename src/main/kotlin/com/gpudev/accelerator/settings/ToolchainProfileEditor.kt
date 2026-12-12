/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.settings

import com.gpudev.accelerator.tools.ArchDetectionOutcome
import com.gpudev.accelerator.tools.CudaTool
import com.gpudev.accelerator.tools.CudaToolkitPaths
import com.gpudev.accelerator.tools.DetectedGpu
import com.gpudev.accelerator.tools.EnvironmentVariables
import com.gpudev.accelerator.tools.GpuToolchain
import com.gpudev.accelerator.tools.ToolchainArchDetection
import com.gpudev.accelerator.tools.ToolchainArchDetector
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.JBColor
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Dimension
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.ListCellRenderer
import javax.swing.SpinnerNumberModel
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** Detail editor for one [ToolchainProfile]; [load] and [save] always operate on deep copies. */
@Suppress("TooManyFunctions")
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
    private val cudaRootField = folderField("CUDA toolkit root")
    private val cudaDerivationLabel = JBLabel()
    private val archField = JBTextField()
    private val detectArchButton = JButton("Detect…")
    private val archStatusLabel = JBLabel()
    private var loadedProfileId: String? = null
    private val flagsField = JBTextField()
    private val presetCombo = ComboBox(NvccBuildPreset.values())
    private val environmentField = JBTextArea()
    private val environmentStatusLabel = JBLabel()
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
        presetCombo.renderer = enumRenderer { it.label }
        kindCombo.addActionListener { updateEnablement() }
        mappingModeCombo.addActionListener { updateEnablement() }

        idLabel.font = JBUI.Fonts.label()
        idLabel.toolTipText = "Stable identifier referenced by the selected toolchain"
        nameField.toolTipText = "Display name shown in the toolchain list"
        transferFilesCheckBox.toolTipText =
            "Off by default for shared mounts or CLion-synchronized projects. " +
                "Enable only when plugin-managed source uploads and output downloads are needed."
        archField.toolTipText = "e.g. sm_86 — passed as -arch=<value>; empty = nvcc default"
        detectArchButton.toolTipText =
            "Ask this profile's machine for its GPU compute capability (nvidia-smi) and fill -arch"
        detectArchButton.addActionListener { startArchDetection() }
        archStatusLabel.font = JBUI.Fonts.smallFont()
        flagsField.toolTipText =
            "Extra flags appended after the preset flags, e.g. -DNDEBUG --use_fast_math; later flags win"
        presetCombo.toolTipText = NvccBuildPreset.values().joinToString(" | ") {
            "${it.label}: ${it.description}"
        }
        cudaGdbField.toolTipText = "Path to cuda-gdb; empty = resolve cuda-gdb on PATH"
        cudaRootField.toolTipText =
            "CUDA Toolkit root, e.g. /usr/local/cuda-12.4 or C:\\...\\CUDA\\v12.4. When set, " +
                "blank tool paths below are derived as <root>/bin/<tool>. Explicit paths always win; " +
                "empty keeps the previous per-tool and PATH behaviour."
        cudaRootField.textField.document.addDocumentListener(textListener { updateCudaDerivationPreview() })
        cudaDerivationLabel.font = JBUI.Fonts.smallFont()
        environmentField.rows = 4
        environmentField.lineWrap = false
        environmentField.toolTipText =
            "One KEY=value per line, applied in order to local tool processes and to plugin SSH " +
                "commands. Missing '=', blank or invalid names and duplicate keys are rejected; " +
                "secret-looking values are redacted in copied commands."
        environmentField.document.addDocumentListener(textListener { updateEnvironmentStatus() })
        environmentStatusLabel.font = JBUI.Fonts.smallFont()
        targetField.toolTipText =
            "Remote working root for the Plugin SSH toolchain: commands that do not set their own " +
                "directory run here. Empty = ssh login directory. The path must exist on the host; " +
                "CLion SSH profiles ignore it because CLion owns its deployment mapping."
        extraSshOptionsField.toolTipText = "Extra options passed to ssh, e.g. -o StrictHostKeyChecking=no"
    }

    fun load(profile: ToolchainProfile) {
        loadedProfileId = profile.id
        archStatusLabel.text = ""
        archStatusLabel.toolTipText = null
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
        cudaRootField.text = profile.cudaRoot
        environmentField.text = profile.environment.joinToString("\n")
        archField.text = profile.gpuArch
        flagsField.text = profile.extraNvccFlags
        presetCombo.selectedItem = profile.buildPreset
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
        updateCudaDerivationPreview()
        updateEnvironmentStatus()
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
        profile.cudaRoot = cudaRootField.text.trim()
        profile.environment = EnvironmentVariables.normalize(environmentField.text.lineSequence().toList())
            .toMutableList()
        profile.gpuArch = archField.text.trim()
        profile.extraNvccFlags = flagsField.text.trim()
        profile.buildPreset =
            presetCombo.selectedItem as? NvccBuildPreset ?: NvccBuildPreset.DEFAULT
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

    /** Snapshot of the fields as they are now, used for non-destructive previews. */
    private fun previewProfile(): ToolchainProfile =
        ToolchainProfile(id = loadedProfileId.orEmpty()).also(::save)

    /**
     * Shows which blank tool paths the toolkit root would fill. It never writes into the explicit
     * path fields: the preview is informational, and the resolver applies the same precedence.
     */
    private fun updateCudaDerivationPreview() {
        val root = cudaRootField.text.trim()
        if (root.isEmpty()) {
            cudaDerivationLabel.text = "Empty: per-tool paths and PATH are used as before."
            cudaDerivationLabel.toolTipText = null
            cudaDerivationLabel.foreground = UIUtil.getLabelForeground()
            return
        }
        val derived = CudaToolkitPaths.derivedTools(previewProfile())
        cudaDerivationLabel.foreground = UIUtil.getLabelForeground()
        if (derived.isEmpty()) {
            cudaDerivationLabel.text = "All tool paths are set explicitly; the toolkit root is not used."
            cudaDerivationLabel.toolTipText = null
            return
        }
        cudaDerivationLabel.text = "Derived from toolkit (blank paths): " +
            derived.joinToString { it.tool.posixName } + " · explicit paths win"
        cudaDerivationLabel.toolTipText = derived.joinToString("\n") { "${it.tool.posixName} → ${it.path}" }
    }

    /**
     * Inline validation for the environment list. Invalid and duplicate entries are rejected when
     * the editor saves; the label explains what will be dropped instead of blocking the dialog.
     */
    private fun updateEnvironmentStatus() {
        val lines = environmentField.text.lines()
        val problems = EnvironmentVariables.problems(lines)
        val variables = EnvironmentVariables.parse(lines)
        if (problems.isNotEmpty()) {
            environmentStatusLabel.foreground = JBColor.RED
            environmentStatusLabel.text = problems.joinToString("; ")
            environmentStatusLabel.toolTipText = "Invalid or duplicate entries are not saved."
            return
        }
        environmentStatusLabel.foreground = UIUtil.getLabelForeground()
        environmentStatusLabel.text = when (variables.size) {
            0 -> "Empty: the process environment is unchanged."
            1 -> "1 variable; secret-looking values are redacted in copied commands."
            else -> "${variables.size} variables; secret-looking values are redacted in copied commands."
        }
        environmentStatusLabel.toolTipText =
            variables.takeIf { it.isNotEmpty() }
                ?.joinToString("\n") { "${it.name}=${it.displayedValue}" }
    }

    private fun textListener(update: () -> Unit): DocumentListener = object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = update()
        override fun removeUpdate(e: DocumentEvent) = update()
        override fun changedUpdate(e: DocumentEvent) = update()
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

    /**
     * Asks the edited profile's machine (not the active one) for its compute capability.
     *
     * The probe runs on a pooled thread and comes back to the EDT, so an unreachable host never
     * freezes Settings; failures are reported instead of silently doing nothing.
     */
    private fun startArchDetection() {
        val profile = detectionProfile()
        val project = activeProjectFor(profile.id)
        val reason = ToolchainArchDetection.availabilityReason(profile, clionProfileActive = project != null)
        if (reason != null) {
            showStatus("Detection unavailable")
            notify("GPU architecture detection unavailable", reason, NotificationType.WARNING)
            return
        }
        val profileId = profile.id
        detectArchButton.isEnabled = false
        showStatus("Detecting…")
        ApplicationManager.getApplication().executeOnPooledThread {
            val outcome = runCatching { ToolchainArchDetector.detect(profile, project) }
                .getOrElse { ArchDetectionOutcome.Failed(it.message ?: it.javaClass.simpleName) }
            ApplicationManager.getApplication().invokeLater { applyDetection(profileId, outcome) }
        }
    }

    private fun applyDetection(profileId: String, outcome: ArchDetectionOutcome) {
        detectArchButton.isEnabled = true
        // The user switched profiles while the probe was in flight: never write into another row.
        if (loadedProfileId != profileId) return
        when (outcome) {
            is ArchDetectionOutcome.Unavailable -> {
                showStatus("Detection unavailable")
                notify("GPU architecture detection unavailable", outcome.reason, NotificationType.WARNING)
            }
            is ArchDetectionOutcome.Failed -> {
                showStatus("Detection failed")
                notify("GPU architecture detection failed", outcome.reason, NotificationType.ERROR)
            }
            is ArchDetectionOutcome.Found -> {
                val arch = choiceFor(outcome.devices) ?: run {
                    showStatus("Detection cancelled")
                    return
                }
                archField.text = arch
                val device = outcome.devices.firstOrNull { it.arch == arch } ?: outcome.devices.first()
                showStatus("Detected ${device.label} · CC ${device.computeCapability}")
                if (!ToolchainArchDetection.isKnownArch(arch)) {
                    notify(
                        "Unknown compute capability detected",
                        "Detected $arch (CC ${device.computeCapability}) is not a known CUDA preset; " +
                            "the field was filled, but occupancy hints may be inaccurate.",
                        NotificationType.WARNING
                    )
                }
            }
        }
    }

    /**
     * One GPU means the answer is unambiguous; several distinct capabilities need a choice.
     * The int-returning `showChooseDialog` is the only overload present since 2023.2.
     */
    @Suppress("DEPRECATION")
    private fun choiceFor(devices: List<DetectedGpu>): String? {
        if (devices.size == 1) return devices.single().arch
        val labels = devices.map { "${it.label} — CC ${it.computeCapability} (${it.arch})" }.toTypedArray()
        val chosen = Messages.showChooseDialog(
            "This machine reports ${devices.size} distinct GPU compute capabilities. " +
                "Choose the one nvcc should target:",
            "Detect GPU Architecture",
            labels,
            labels.first(),
            Messages.getQuestionIcon()
        )
        return devices.getOrNull(chosen)?.arch
    }

    private fun detectionProfile(): ToolchainProfile {
        val profile = ToolchainProfile(id = loadedProfileId.orEmpty())
        save(profile)
        return profile
    }

    /** An open project whose active toolchain is [profileId]; CLion routing is only valid there. */
    private fun activeProjectFor(profileId: String): Project? {
        if (profileId.isBlank()) return null
        val projects = runCatching { ProjectManager.getInstance().openProjects.toList() }.getOrNull()
            ?: return null
        return projects.firstOrNull { project ->
            !project.isDisposed &&
                runCatching { GpuToolchain.activeProfile(project).id }.getOrNull() == profileId
        }
    }

    private fun showStatus(text: String) {
        archStatusLabel.text = text
        archStatusLabel.toolTipText = null
    }

    private fun notify(title: String, content: String, type: NotificationType) {
        runCatching {
            NotificationGroupManager.getInstance()
                .getNotificationGroup("GPU Dev Accelerator")
                .createNotification(title, content, type)
                .notify(null)
        }
    }

    private fun archRow(): JComponent =
        JBUI.Panels.simplePanel(8, 0).addToCenter(archField).addToRight(detectArchButton)

    private fun build(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("Profile id:", idLabel)
        .addLabeledComponent("Name:", nameField)
        .addLabeledComponent("Kind:", kindCombo)
        .addComponent(TitledSeparator("CUDA toolkit"))
        .addLabeledComponent("Toolkit root (empty = per-tool paths):", cudaRootField)
        .addComponentToRightColumn(cudaDerivationLabel)
        .addComponent(TitledSeparator("Tool executables"))
        .addLabeledComponent("nvcc path (empty = PATH):", nvccField)
        .addLabeledComponent("compute-sanitizer path:", sanitizerField)
        .addLabeledComponent("Nsight Compute (ncu) path:", ncuField)
        .addLabeledComponent("Nsight Systems (nsys) path:", nsysField)
        .addLabeledComponent("nvdisasm path:", nvdisasmField)
        .addLabeledComponent("nvidia-smi path:", nvidiaSmiField)
        .addLabeledComponent("cuda-gdb path:", cudaGdbField)
        .addLabeledComponent("GPU architecture (-arch):", archRow())
        .addComponentToRightColumn(archStatusLabel)
        .addLabeledComponent("Build preset:", presetCombo)
        .addLabeledComponent("Extra nvcc flags:", flagsField)
        .addComponent(TitledSeparator("Environment"))
        .addLabeledComponent(
            "KEY=value per line:",
            JBScrollPane(environmentField).apply { preferredSize = Dimension(320, 90) }
        )
        .addComponentToRightColumn(environmentStatusLabel)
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
