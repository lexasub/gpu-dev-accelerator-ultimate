/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import com.gpudev.toolchain.diag.ArchDetectionOutcome
import com.gpudev.toolchain.nvcc.CudaTool
import com.gpudev.toolchain.nvcc.CudaToolkitPaths
import com.gpudev.toolchain.diag.DetectedGpu
import com.gpudev.toolchain.diag.ProbeBudget
import com.gpudev.toolchain.diag.ProbeCommand
import com.gpudev.toolchain.diag.ProbeCommandPreview
import com.gpudev.toolchain.exec.EnvironmentVariables
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.diag.ToolchainArchDetection
import com.gpudev.toolchain.diag.ToolchainArchDetector
import com.gpudev.toolchain.diag.ToolchainWizardProbe
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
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
import java.awt.Font
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.ListCellRenderer
import javax.swing.SpinnerNumberModel
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/** Detail editor for one [ToolchainProfile]; [load] and [save] always operate on deep copies. */
@Suppress("TooManyFunctions")
internal class ToolchainProfileEditor {

    private val idLabel = JBLabel()
    private val nameField = JBTextField()
    private val kindCombo = ComboBox(ToolchainKind.values())
    private val flavorCombo = ComboBox(ToolchainFlavor.values())

    private val nvccField = executableField("nvcc")
    private val sanitizerField = executableField("compute-sanitizer")
    private val ncuField = executableField("Nsight Compute (ncu)")
    private val nsysField = executableField("Nsight Systems (nsys)")
    private val nvdisasmField = executableField("nvdisasm")
    private val nvidiaSmiField = executableField("nvidia-smi")
    private val cudaGdbField = executableField("cuda-gdb")
    private val cudaRootField = folderField("CUDA toolkit root")
    private val cudaDerivationLabel = JBLabel()
    private val vulkanSdkField = folderField("Vulkan SDK root")
    private val glslcField = executableField("glslc")
    private val glslangField = executableField("glslangValidator")
    private val spirvDisField = executableField("spirv-dis")
    private val spirvValField = executableField("spirv-val")
    private val vulkanInfoField = executableField("vulkaninfo")
    private val renderdocField = executableField("renderdoccmd")
    private val validationLayerPathField = folderField("Vulkan validation layer manifest directory")
    private val validationReportFlagsField = JBTextField()
    private val validationMessageIdFilterField = JBTextField()
    private var cudaSection: JComponent? = null
    private var vulkanSection: JComponent? = null
    private val archField = JBTextField()
    private val detectArchButton = JButton("Detect…")
    private val cancelArchButton = JButton("Cancel")
    private val archStatusLabel = JBLabel()
    private val archCommandArea = JBTextArea()
    private var archProbe = ProbeUiState()
    private var archTimer: Timer? = null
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
        flavorCombo.renderer = enumRenderer { it.label }
        mappingModeCombo.renderer = enumRenderer { it.label }
        presetCombo.renderer = enumRenderer { it.label }
        kindCombo.addActionListener { updateEnablement() }
        flavorCombo.addActionListener { updateEnablement() }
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
        detectArchButton.addActionListener { onDetectArchButton() }
        cancelArchButton.toolTipText =
            "Stop waiting for detection; the command may still finish on the target"
        cancelArchButton.isVisible = false
        cancelArchButton.addActionListener { cancelArchDetection() }
        archStatusLabel.font = JBUI.Fonts.smallFont()
        archCommandArea.apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            rows = 2
            isOpaque = false
            isVisible = false
            font = JBUI.Fonts.create(Font.MONOSPACED, JBUI.scaleFontSize(12f).toInt())
            toolTipText =
                "The exact command Detect now runs; select and copy it to reproduce a slow probe"
        }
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
        validationLayerPathField.toolTipText =
            "Optional directory containing VkLayer_khronos_validation.json. When set, it is searched " +
                "and passed as VK_LAYER_PATH for 'Run with Vulkan Validation'. Empty = auto-detect " +
                "from the Vulkan SDK / system loader paths."
        validationReportFlagsField.toolTipText =
            "Khronos validation layer report_flags (VK_KHRONOS_VALIDATION_REPORT_FLAGS). " +
                "Comma/space separated: error, warn, perf, info, debug. Empty = layer default (error,warn)."
        validationMessageIdFilterField.toolTipText =
            "Khronos validation layer message_id_filter (VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER). " +
                "Comma/space separated VUID or message IDs to suppress. Empty = no filter."
    }

    fun load(profile: ToolchainProfile) {
        loadedProfileId = profile.id
        archStatusLabel.text = ""
        archStatusLabel.toolTipText = null
        // Loading another row orphans an in-flight detection: its result must not land in this row.
        archProbe = if (archProbe.isRunning) {
            archProbe.supersede("Detection superseded — detect again.")
        } else {
            ProbeUiState()
        }
        stopArchTimer()
        idLabel.text = profile.id
        nameField.text = profile.name
        kindCombo.selectedItem = profile.kind
        flavorCombo.selectedItem = profile.flavor
        nvccField.text = profile.nvccPath
        sanitizerField.text = profile.sanitizerPath
        ncuField.text = profile.ncuPath
        nsysField.text = profile.nsysPath
        nvdisasmField.text = profile.nvdisasmPath
        nvidiaSmiField.text = profile.nvidiaSmiPath
        cudaGdbField.text = profile.cudaGdbPath
        cudaRootField.text = profile.cudaRoot
        vulkanSdkField.text = profile.vulkanSdk
        glslcField.text = profile.glslcPath
        glslangField.text = profile.glslangValidatorPath
        spirvDisField.text = profile.spirvDisPath
        spirvValField.text = profile.spirvValPath
        vulkanInfoField.text = profile.vulkanInfoPath
        renderdocField.text = profile.renderdocPath
        validationLayerPathField.text = profile.vulkanValidationLayerPath
        validationReportFlagsField.text = profile.vulkanValidationReportFlags
        validationMessageIdFilterField.text = profile.vulkanValidationMessageIdFilter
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
        renderArchProbe()
        setArchCommand(ProbeCommandPreview.archDetection(previewProfile()))
    }

    fun save(profile: ToolchainProfile) {
        profile.name = nameField.text.trim()
        profile.kind = selectedKind()
        profile.flavor = selectedFlavor()
        profile.nvccPath = nvccField.text.trim()
        profile.sanitizerPath = sanitizerField.text.trim()
        profile.ncuPath = ncuField.text.trim()
        profile.nsysPath = nsysField.text.trim()
        profile.nvdisasmPath = nvdisasmField.text.trim()
        profile.nvidiaSmiPath = nvidiaSmiField.text.trim()
        profile.cudaGdbPath = cudaGdbField.text.trim()
        profile.cudaRoot = cudaRootField.text.trim()
        profile.vulkanSdk = vulkanSdkField.text.trim()
        profile.glslcPath = glslcField.text.trim()
        profile.glslangValidatorPath = glslangField.text.trim()
        profile.spirvDisPath = spirvDisField.text.trim()
        profile.spirvValPath = spirvValField.text.trim()
        profile.vulkanInfoPath = vulkanInfoField.text.trim()
        profile.renderdocPath = renderdocField.text.trim()
        profile.vulkanValidationLayerPath = validationLayerPathField.text.trim()
        profile.vulkanValidationReportFlags = validationReportFlagsField.text.trim()
        profile.vulkanValidationMessageIdFilter = validationMessageIdFilterField.text.trim()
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
        cudaSection?.isVisible = selectedFlavor().usesCuda
        vulkanSection?.isVisible = selectedFlavor().usesVulkan
        listOf(
            hostField, portSpinner, userField, targetField, identityFileField,
            extraSshOptionsField, connectTimeoutSpinner, transferFilesCheckBox
        ).forEach { it.isEnabled = remote }
        mappingModeCombo.isEnabled = remote
        listOf(localRootField, remoteRootField, caseSensitiveCheckBox).forEach { it.isEnabled = prefix }
    }

    private fun selectedKind(): ToolchainKind =
        kindCombo.selectedItem as? ToolchainKind ?: ToolchainKind.LOCAL

    private fun selectedFlavor(): ToolchainFlavor =
        flavorCombo.selectedItem as? ToolchainFlavor ?: ToolchainFlavor.CUDA

    /**
     * Asks the edited profile's machine (not the active one) for its compute capability.
     *
     * The probe runs on a pooled thread and comes back to the EDT, so an unreachable host never
     * freezes Settings. The "Detecting…" state is owned by [ProbeUiState]: completion, cancel and a
     * profile switch all restore the button and status, regardless of the generation.
     */
    private fun onDetectArchButton() {
        if (archProbe.isRunning) cancelArchDetection() else startArchDetection()
    }

    private fun startArchDetection() {
        val profile = detectionProfile()
        val preview = ProbeCommandPreview.archDetection(profile)
        val project = activeProjectFor(profile.id)
        val reason = ToolchainArchDetection.availabilityReason(profile, clionProfileActive = project != null)
        if (reason != null) {
            showStatus("Detection unavailable")
            notify("GPU architecture detection unavailable", reason, NotificationType.WARNING)
            return
        }
        val profileId = profile.id
        val budget = ProbeBudget.budgetMs(profile)
        archProbe = archProbe.start(
            ToolchainWizardProbe.targetLabel(profile),
            preview?.display,
            System.currentTimeMillis(),
            budget
        )
        val generation = archProbe.generation
        val startedAt = archProbe.startedAtMillis
        LOG.info(
            "Detection start: target='${archProbe.target}', generation=$generation, budgetMs=$budget, " +
                "command=${commandSummary(preview?.display)}"
        )
        try {
            setArchCommand(preview)
            renderArchProbe()
            runArchDetection(profile, project, profileId, generation, startedAt)
        } catch (e: Exception) {
            LOG.warn("Detection could not start: generation=$generation, target='${archProbe.target}'", e)
            archProbe = archProbe.cancel("Detection could not start — ${e.message ?: e.javaClass.simpleName}")
            renderArchProbe()
        }
    }

    private fun runArchDetection(
        profile: ToolchainProfile,
        project: Project?,
        profileId: String,
        generation: Long,
        startedAt: Long
    ) {
        ApplicationManager.getApplication().executeOnPooledThread {
            val outcome = runCatching { ToolchainArchDetector.detect(profile, project) }
                .getOrElse {
                    LOG.warn("Detection worker failed: generation=$generation", it)
                    ArchDetectionOutcome.Failed(it.message ?: it.javaClass.simpleName)
                }
            try {
                // Same modal-dialog rule as the wizard: the editor dialog stays open while the
                // detection runs, so the completion must be dispatched with ModalityState.any().
                ApplicationManager.getApplication().invokeLater({
                    // Controls are restored on every path; only the outcome is generation-gated.
                    val completion = archProbe.complete(generation)
                    if (!completion.applyResult) {
                        LOG.info(
                            "Detection result ignored: generation=$generation, " +
                                "current=${archProbe.generation}, phase=${archProbe.phase}"
                        )
                        return@invokeLater
                    }
                    archProbe = completion.state
                    renderArchProbe()
                    LOG.info(
                        "Detection complete: generation=$generation, " +
                            "elapsedMs=${System.currentTimeMillis() - startedAt}, " +
                            "outcome=${outcome::class.simpleName}"
                    )
                    applyDetection(profileId, outcome)
                }, ModalityState.any())
            } catch (e: Exception) {
                LOG.warn("Detection completion could not be scheduled: generation=$generation", e)
            }
        }
    }

    /** Restores the button and status immediately; the pooled thread is ignored when it finishes. */
    private fun cancelArchDetection() {
        if (!archProbe.isRunning) return
        LOG.info(
            "Detection cancel: generation=${archProbe.generation}, target='${archProbe.target}', " +
                "elapsedMs=${System.currentTimeMillis() - archProbe.startedAtMillis}"
        )
        archProbe = archProbe.cancel()
        renderArchProbe()
    }

    /** Stops the elapsed-time ticker and drops any in-flight detection; called when Settings closes. */
    fun dispose() {
        stopArchTimer()
        archProbe = archProbe.cancel()
    }

    private fun renderArchProbe(nowMillis: Long = System.currentTimeMillis()) {
        if (archProbe.deadlineExceeded(nowMillis)) {
            val expired = archProbe
            archProbe = archProbe.watchdog(nowMillis)
            LOG.info(
                "Detection deadline: generation=${expired.generation}, target='${expired.target}', " +
                    "budgetMs=${expired.budgetMillis}"
            )
        }
        val running = archProbe.isRunning
        detectArchButton.isEnabled = !running
        cancelArchButton.isVisible = running
        archStatusLabel.text = archProbe.statusText(nowMillis).ifBlank { archProbe.notice.orEmpty() }
        if (running) ensureArchTimer() else stopArchTimer()
    }

    private fun setArchCommand(preview: ProbeCommand?) {
        archCommandArea.text = preview?.display.orEmpty()
        archCommandArea.isVisible = preview != null
    }

    /** Re-renders once per second while detecting so elapsed seconds stay live. */
    private fun ensureArchTimer() {
        if (archTimer != null) return
        archTimer = Timer(WATCHDOG_TICK_MILLIS) { renderArchProbe() }.apply { start() }
    }

    private fun stopArchTimer() {
        archTimer?.stop()
        archTimer = null
    }

    private fun applyDetection(profileId: String, outcome: ArchDetectionOutcome) {
        // The user switched profiles while the probe was in flight: never write into another row.
        if (loadedProfileId != profileId) {
            showStatus(ProbeUiState.SUPERSEDED_NOTICE)
            return
        }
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
        JBUI.Panels.simplePanel(8, 0)
            .addToCenter(archField)
            .addToRight(detectArchButton)
            .addToRight(cancelArchButton)

    private fun build(): JComponent {
        cudaSection = cudaSectionPanel()
        vulkanSection = vulkanSectionPanel()
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("Profile id:", idLabel)
            .addLabeledComponent("Name:", nameField)
            .addLabeledComponent("Kind:", kindCombo)
            .addLabeledComponent("Flavor:", flavorCombo)
            .addComponent(cudaSection!!)
            .addComponent(vulkanSection!!)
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
    }

    private fun cudaSectionPanel(): JComponent = FormBuilder.createFormBuilder()
        .addComponent(TitledSeparator("CUDA toolkit"))
        .addLabeledComponent("Toolkit root (empty = per-tool paths):", cudaRootField)
        .addComponentToRightColumn(cudaDerivationLabel)
        .addComponent(TitledSeparator("CUDA tool executables"))
        .addLabeledComponent("nvcc path (empty = PATH):", nvccField)
        .addLabeledComponent("compute-sanitizer path:", sanitizerField)
        .addLabeledComponent("Nsight Compute (ncu) path:", ncuField)
        .addLabeledComponent("Nsight Systems (nsys) path:", nsysField)
        .addLabeledComponent("nvdisasm path:", nvdisasmField)
        .addLabeledComponent("nvidia-smi path:", nvidiaSmiField)
        .addLabeledComponent("cuda-gdb path:", cudaGdbField)
        .addLabeledComponent("GPU architecture (-arch):", archRow())
        .addComponentToRightColumn(archStatusLabel)
        .addComponentToRightColumn(archCommandArea)
        .addLabeledComponent("Build preset:", presetCombo)
        .addLabeledComponent("Extra nvcc flags:", flagsField)
        .panel

    private fun vulkanSectionPanel(): JComponent = FormBuilder.createFormBuilder()
        .addComponent(TitledSeparator("Vulkan / SPIR-V"))
        .addLabeledComponent("SDK root (empty = per-tool paths):", vulkanSdkField)
        .addLabeledComponent("glslc path (empty = PATH):", glslcField)
        .addLabeledComponent("glslangValidator path:", glslangField)
        .addLabeledComponent("spirv-dis path:", spirvDisField)
        .addLabeledComponent("spirv-val path:", spirvValField)
        .addLabeledComponent("vulkaninfo path:", vulkanInfoField)
        .addLabeledComponent("renderdoccmd path:", renderdocField)
        .addComponent(TitledSeparator("Vulkan validation layer"))
        .addLabeledComponent("Layer manifest dir / VK_LAYER_PATH override:", validationLayerPathField)
        .addLabeledComponent("Report flags / severity (e.g. error,warn,perf):", validationReportFlagsField)
        .addLabeledComponent("Message ID filter (VUIDs, comma-separated):", validationMessageIdFilterField)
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

    private companion object {
        private val LOG = Logger.getInstance(ToolchainProfileEditor::class.java)

        /** One log-safe line: the first non-blank line of an already-redacted renderer. */
        fun commandSummary(command: String?): String =
            command?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(300) ?: "(none)"

        const val WATCHDOG_TICK_MILLIS = 1_000
    }
}
