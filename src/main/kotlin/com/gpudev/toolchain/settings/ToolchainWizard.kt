/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import com.gpudev.toolchain.diag.ProbeBudget
import com.gpudev.toolchain.diag.ProbeCommandPreview
import com.gpudev.toolchain.diag.WizardProbeOutcome
import com.gpudev.toolchain.nvcc.CudaToolkitPaths
import com.gpudev.toolchain.vulkan.VulkanToolkitPaths
import com.gpudev.toolchain.diag.ToolchainWizardProbe
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.TitledSeparator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.ActionEvent
import javax.swing.Action
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JRadioButton
import javax.swing.JSpinner
import javax.swing.ListCellRenderer
import javax.swing.SpinnerNumberModel
import javax.swing.Timer
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Guided "add toolchain" wizard started from the Add button in Settings.
 *
 * Step 1 picks the synchronization model, step 2 fills (and tests) the connection, step 3 configures
 * the shared-filesystem mapping, step 4 summarizes what the probe found and lets every detected
 * value be edited, and step 5 names the profile and optionally selects it for a project.
 *
 * The wizard mutates only its own draft [ToolchainProfile]. Nothing is returned until Finish, so
 * Cancel at any step is a no-op. Probes run on a pooled thread with a bounded timeout and touch the
 * UI only through `invokeLater`, so the dialog stays responsive while a host is probed.
 */
@Suppress("TooManyFunctions", "LongMethod", "LargeClass")
internal class ToolchainWizard(
    private val existingNames: Collection<String>,
    private val openProjects: List<Project>,
    private val projectBasePath: String?
) : DialogWrapper(true) {

    private val profile = ToolchainProfile(id = ToolchainProfile.newId())

    private val cards = JPanel(CardLayout())
    private val stepLabel = JBLabel()

    private val kindButtons = linkedMapOf<ToolchainKind, JRadioButton>()
    private val flavorCombo = ComboBox(ToolchainFlavor.values())
    private val flavorHint = JBLabel()

    private val hostField = JBTextField()
    private val portSpinner = JSpinner(SpinnerNumberModel(22, 1, 65535, 1))
    private val userField = JBTextField()
    private val identityField = fileField("SSH identity file")
    private val extraOptionsField = JBTextField()
    private val connectTimeoutSpinner = JSpinner(SpinnerNumberModel(10, 1, 600, 1))
    private val targetField = JBTextField()
    private val connectionNote = JBLabel()

    private val identityRadio = JRadioButton(PathMappingMode.IDENTITY.label)
    private val prefixRadio = JRadioButton(PathMappingMode.PREFIX_PAIR.label)
    private val localRootField = folderField("Local project root")
    private val remoteRootField = folderField("Remote project root")
    private val caseSensitiveBox = JBCheckBox("Local paths are case-sensitive")
    private val mappingNote = JBLabel()
    private val mappingPrefillNote = JBLabel()

    private val probeButton = JButton("Test connection")
    private val probeStatus = JBLabel()
    private val progress = JProgressBar()

    private val detectionArea = JBTextArea()
    private val detectButton = JButton("Detect now")
    private val chooseArchButton = JButton("Choose…")
    private val archField = JBTextField()
    private val archHintLabel = JBLabel()
    private val nvccField = JBTextField()
    private val ncuField = JBTextField()
    private val nsysField = JBTextField()
    private val sanitizerField = JBTextField()
    private val cudaGdbField = JBTextField()
    private val nvidiaSmiField = JBTextField()
    private val cudaRootField = folderField("CUDA toolkit root")
    private val vulkanSdkField = folderField("Vulkan SDK root")
    private val glslcField = JBTextField()
    private val glslangField = JBTextField()
    private val spirvDisField = JBTextField()
    private val spirvValField = JBTextField()
    private val vulkanInfoField = JBTextField()
    private val renderdocField = JBTextField()
    private val validationLayerPathField = folderField("Vulkan validation layer manifest directory")
    private val validationReportFlagsField = JBTextField()
    private val validationMessageIdFilterField = JBTextField()
    private var cudaSection: JComponent? = null
    private var vulkanSection: JComponent? = null
    private val warningLabel = JBLabel()

    private val nameField = JBTextField()
    private val presetCombo = ComboBox(NvccBuildPreset.values())
    private val presetHint = JBLabel()
    private var cudaPresetSection: JComponent? = null
    private val useProjectCheck = JBCheckBox()
    private val projectCombo = ComboBox<ProjectChoice>()
    private val projectNote = JBLabel()
    private val finishSummary = JBLabel()

    private var steps: List<WizardStep> = ToolchainWizardLogic.stepsFor(ToolchainKind.LOCAL)
    private var index = 0
    /** UI state of the in-flight or last probe; see [ProbeUiState]. */
    private var probe = ProbeUiState()
    private var probeTimer: Timer? = null
    private var detection: WizardProbeOutcome? = null
    private var probedKey: String? = null
    private var archPrompted = false
    private var applyingUi = false
    private var nameTouched = false
    private var lastSuggestion: String? = null

    private val backAction = object : DialogWrapperAction("Back") {
        override fun doAction(e: ActionEvent) {
            if (index > 0) {
                syncCurrentStep()
                index--
                showStep()
            }
        }
    }

    init {
        title = "Add GPU Toolchain"
        labelHelpers()
        init()
        loadAllFields()
        showStep()
    }

    /** The finished draft; call only after [showAndGet] returned `true`. */
    fun createdProfile(): ToolchainProfile = profile

    /**
     * Project that should switch to the new profile, or `null` when the user did not ask for it.
     * The caller applies this on Settings OK/Apply, never before.
     */
    fun projectForOverride(): Project? {
        if (openProjects.isEmpty()) return null
        if (openProjects.size == 1) return openProjects.single().takeIf { useProjectCheck.isSelected }
        return (projectCombo.selectedItem as? ProjectChoice)?.project
    }

    override fun createCenterPanel(): JComponent {
        stepLabel.font = JBUI.Fonts.label()
        WizardStep.values().forEach { cards.add(cardFor(it), it.name) }
        return JPanel(BorderLayout(0, 8)).apply {
            add(stepLabel, BorderLayout.NORTH)
            add(cards, BorderLayout.CENTER)
            preferredSize = Dimension(700, 560)
        }
    }

    override fun createLeftSideActions(): Array<Action> = arrayOf(backAction)

    override fun doOKAction() {
        val step = steps[index]
        val problem = validate(step)
        if (problem != null) {
            setErrorText(problem)
            return
        }
        if (step != steps.last()) {
            index++
            showStep()
            return
        }
        profile.transferRemoteFiles = false
        val warning = detection?.let(ToolchainWizardLogic::probeWarning)
        if (warning != null && !confirmMissingTools(warning)) return
        super.doOKAction()
    }

    override fun dispose() {
        stopProbeTimer()
        probe = probe.cancel()
        super.dispose()
    }

    // ---------------------------------------------------------------- cards

    private fun cardFor(step: WizardStep): JComponent = scroll(
        when (step) {
            WizardStep.LOCATION -> locationCard()
            WizardStep.CONNECTION -> connectionCard()
            WizardStep.MAPPING -> mappingCard()
            WizardStep.DETECTION -> detectionCard()
            WizardStep.FINISH -> finishCard()
        }
    )

    private fun locationCard(): JComponent {
        val builder = FormBuilder.createFormBuilder()
        val group = ButtonGroup()
        ToolchainWizardLogic.LOCATIONS.forEach { location ->
            val radio = JRadioButton(location.title)
            radio.toolTipText = location.description
            kindButtons[location.kind] = radio
            group.add(radio)
            radio.addActionListener { if (!applyingUi) onKindChanged(location.kind) }
            builder.addComponent(radio)
            builder.addComponent(indented(htmlLabel(location.description, WIDTH), INDENT))
        }
        builder.addComponent(TitledSeparator("Toolchain flavor"))
        flavorCombo.renderer = enumRenderer { it.label }
        flavorCombo.addActionListener { if (!applyingUi) onFlavorChanged() }
        flavorHint.font = JBUI.Fonts.smallFont()
        builder.addComponent(flavorCombo)
        builder.addComponent(flavorHint)
        builder.addComponent(TitledSeparator())
        builder.addComponent(htmlLabel(ToolchainWizardLogic.TRANSFER_NOTE, WIDTH))
        builder.addComponentFillVertically(JPanel(), 0)
        return builder.panel
    }

    private fun connectionCard(): JComponent {
        probeButton.addActionListener { onProbeButton() }
        probeStatus.font = JBUI.Fonts.smallFont()
        progress.isIndeterminate = true
        progress.isVisible = false
        targetField.toolTipText =
            "Remote working root for the plugin-owned SSH backend. Commands without their own " +
                "directory run here; empty means the ssh login directory."
        return FormBuilder.createFormBuilder()
            .addComponent(connectionNote)
            .addComponent(TitledSeparator("SSH"))
            .addLabeledComponent("Host:", hostField)
            .addLabeledComponent("Port:", portSpinner)
            .addLabeledComponent("User:", userField)
            .addLabeledComponent("Identity file:", identityField)
            .addLabeledComponent("Extra ssh options:", extraOptionsField)
            .addLabeledComponent("Connect timeout (seconds):", connectTimeoutSpinner)
            .addLabeledComponent("Remote working root:", targetField)
            .addComponent(TitledSeparator("Probe"))
            .addComponent(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { add(probeButton) })
            .addComponent(progress)
            .addComponent(probeStatus)
            .addComponent(htmlLabel(
                "The probe uses the draft profile only; nothing is saved. Authentication must be " +
                    "non-interactive (ssh agent or key).",
                WIDTH
            ))
            .addComponentFillVertically(JPanel(), 0)
            .panel
    }

    private fun mappingCard(): JComponent {
        val group = ButtonGroup()
        group.add(identityRadio)
        group.add(prefixRadio)
        identityRadio.addActionListener { if (!applyingUi) onMappingModeChanged() }
        prefixRadio.addActionListener { if (!applyingUi) onMappingModeChanged() }
        mappingNote.text = html(ToolchainWizardLogic.mappingNote(profile.kind).orEmpty())
        mappingPrefillNote.text = html(
            projectBasePath?.let {
                "Roots are prefilled with the project base path ($it); edit the remote root to " +
                    "match the mount on the host."
            } ?: "No project base path is available; type both roots.",
            WIDTH
        )
        mappingPrefillNote.font = JBUI.Fonts.smallFont()
        return FormBuilder.createFormBuilder()
            .addComponent(mappingNote)
            .addComponent(identityRadio)
            .addComponent(indented(htmlLabel(
                "Both machines see the project at the same absolute path. No translation happens.",
                WIDTH
            ), INDENT))
            .addComponent(prefixRadio)
            .addComponent(indented(htmlLabel(
                "The local project root is mounted at a different remote root.",
                WIDTH
            ), INDENT))
            .addComponent(TitledSeparator("Roots"))
            .addLabeledComponent("Local root:", localRootField)
            .addLabeledComponent("Remote root:", remoteRootField)
            .addComponent(caseSensitiveBox)
            .addComponent(mappingPrefillNote)
            .addComponentFillVertically(JPanel(), 0)
            .panel
    }

    private fun detectionCard(): JComponent {
        detectButton.addActionListener { onProbeButton() }
        chooseArchButton.addActionListener { chooseArch() }
        detectionArea.isEditable = false
        detectionArea.lineWrap = true
        detectionArea.wrapStyleWord = true
        detectionArea.font = JBUI.Fonts.create(Font.MONOSPACED, JBUI.scaleFontSize(12f).toInt())
        detectionArea.rows = 8
        detectionArea.text = NO_PROBE
        archHintLabel.font = JBUI.Fonts.smallFont()
        warningLabel.font = JBUI.Fonts.smallFont()
        val archRow = JBUI.Panels.simplePanel(8, 0)
            .addToCenter(archField)
            .addToRight(chooseArchButton)
        cudaSection = FormBuilder.createFormBuilder()
            .addComponent(TitledSeparator("CUDA"))
            .addLabeledComponent("GPU architecture (-arch):", archRow)
            .addComponentToRightColumn(archHintLabel)
            .addLabeledComponent("nvcc path:", nvccField)
            .addLabeledComponent("Nsight Compute (ncu) path:", ncuField)
            .addLabeledComponent("Nsight Systems (nsys) path:", nsysField)
            .addLabeledComponent("compute-sanitizer path:", sanitizerField)
            .addLabeledComponent("cuda-gdb path:", cudaGdbField)
            .addLabeledComponent("nvidia-smi path:", nvidiaSmiField)
            .addLabeledComponent("CUDA toolkit root:", cudaRootField)
            .panel
        vulkanSection = FormBuilder.createFormBuilder()
            .addComponent(TitledSeparator("Vulkan / SPIR-V"))
            .addLabeledComponent("glslc path:", glslcField)
            .addLabeledComponent("glslangValidator path:", glslangField)
            .addLabeledComponent("spirv-dis path:", spirvDisField)
            .addLabeledComponent("spirv-val path:", spirvValField)
            .addLabeledComponent("vulkaninfo path:", vulkanInfoField)
            .addLabeledComponent("renderdoccmd path:", renderdocField)
            .addLabeledComponent("Vulkan SDK root:", vulkanSdkField)
            .addLabeledComponent("Validation layer manifest dir / VK_LAYER_PATH override:", validationLayerPathField)
            .addLabeledComponent("Validation report flags (error,warn,perf,...):", validationReportFlagsField)
            .addLabeledComponent("Validation message ID filter (VUIDs):", validationMessageIdFilterField)
            .panel
        return FormBuilder.createFormBuilder()
            .addComponent(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { add(detectButton) })
            .addComponent(JBScrollPane(detectionArea).apply { preferredSize = Dimension(WIDTH, 170) })
            .addComponent(TitledSeparator("Detected values (all editable)"))
            .addComponent(cudaSection!!)
            .addComponent(vulkanSection!!)
            .addComponent(warningLabel)
            .addComponent(htmlLabel(
                "Empty tool paths resolve from PATH on the target. A toolkit or SDK root fills them " +
                    "as <root>/bin/<tool> when they are blank; explicit paths always win. Detected " +
                    "values are only prefilled into empty fields and never override what you typed.",
                WIDTH
            ))
            .addComponentFillVertically(JPanel(), 0)
            .panel
    }

    private fun finishCard(): JComponent {
        presetCombo.renderer = enumRenderer { it.label }
        presetCombo.addActionListener { updatePresetHint() }
        nameField.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = touchName()
            override fun removeUpdate(e: DocumentEvent) = touchName()
            override fun changedUpdate(e: DocumentEvent) = touchName()
        })
        buildProjectControls()
        cudaPresetSection = FormBuilder.createFormBuilder()
            .addLabeledComponent("Build preset (CUDA):", presetCombo)
            .addComponentToRightColumn(presetHint)
            .panel
        return FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", nameField)
            .addComponent(cudaPresetSection!!)
            .addComponent(TitledSeparator("Project"))
            .addComponent(useProjectCheck)
            .addComponent(projectCombo)
            .addComponent(projectNote)
            .addComponent(TitledSeparator("Summary"))
            .addComponent(finishSummary)
            .addComponent(htmlLabel(
                "Finish adds this profile to the toolchain list. The IDE settings are written when " +
                    "you confirm Settings with OK or Apply; Cancel there still changes nothing.",
                WIDTH
            ))
            .addComponentFillVertically(JPanel(), 0)
            .panel
    }

    // ---------------------------------------------------------------- step flow

    private fun showStep() {
        val step = steps[index]
        stepLabel.text = "<html><b>Step ${index + 1} of ${steps.size}: ${step.title}</b></html>"
        (cards.layout as CardLayout).show(cards, step.name)
        okAction.putValue(Action.NAME, if (step == steps.last()) "Finish" else "Next")
        backAction.isEnabled = index > 0
        setErrorText(null)
        when (step) {
            WizardStep.LOCATION -> {
                updateKindSelection()
                updateFlavorVisibility()
            }
            WizardStep.CONNECTION -> {
                loadConnectionFields()
                updateEnablement()
            }
            WizardStep.MAPPING -> {
                mappingNote.text = html(ToolchainWizardLogic.mappingNote(profile.kind).orEmpty())
                loadMappingFields()
                updateEnablement()
            }
            WizardStep.DETECTION -> {
                val key = connectionKey(profile)
                if (detection == null || (probedKey != null && probedKey != key)) {
                    detection = null
                    startProbe()
                } else {
                    renderDetection()
                    maybePromptArch()
                }
            }
            WizardStep.FINISH -> {
                updateFlavorVisibility()
                suggestName()
            }
        }
    }

    private fun validate(step: WizardStep): String? = when (step) {
        WizardStep.LOCATION -> null
        WizardStep.CONNECTION -> {
            syncConnection()
            ToolchainWizardLogic.connectionProblem(profile)
        }
        WizardStep.MAPPING -> {
            syncMapping()
            ToolchainWizardLogic.mappingProblem(profile)
        }
        WizardStep.DETECTION -> {
            syncDetection()
            null
        }
        WizardStep.FINISH -> {
            syncAll()
            ToolchainWizardLogic.finishProblem(profile)
        }
    }

    private fun onKindChanged(kind: ToolchainKind) {
        if (applyingUi || profile.kind == kind) return
        ToolchainWizardLogic.applyKind(profile, kind)
        resetDetection()
        steps = ToolchainWizardLogic.stepsFor(kind)
        index = 0
        showStep()
        updateEnablement()
    }

    /** Changing the flavor changes the probe set, so a previous probe result cannot be reused. */
    private fun onFlavorChanged() {
        val flavor = flavorCombo.selectedItem as? ToolchainFlavor ?: ToolchainFlavor.CUDA
        if (applyingUi || profile.flavor == flavor) return
        ToolchainWizardLogic.applyFlavor(profile, flavor)
        resetDetection()
        updateFlavorVisibility()
        updateFinishSummary()
    }

    private fun resetDetection() {
        detection = null
        probedKey = null
        archPrompted = false
        // A different target invalidates an in-flight probe: its late result is dropped.
        if (probe.isRunning) {
            LOG.info(
                "Probe superseded: generation=${probe.generation}, target='${probe.target}', " +
                    "reason=flavor or location changed"
            )
        }
        probe = ProbeUiState()
        stopProbeTimer()
        probeButton.text = PROBE_LABEL
        detectButton.text = DETECT_LABEL
        probeButton.isEnabled = true
        detectButton.isEnabled = true
        progress.isVisible = false
        probeStatus.text = ""
        detectionArea.text = NO_PROBE
        warningLabel.text = ""
        archHintLabel.text = ""
    }

    private fun onMappingModeChanged() {
        val mode = if (prefixRadio.isSelected) PathMappingMode.PREFIX_PAIR else PathMappingMode.IDENTITY
        ToolchainWizardLogic.applyMappingMode(profile, mode, projectBasePath)
        loadMappingFields()
        updateEnablement()
    }

    // ---------------------------------------------------------------- probing

    /** One button toggles between starting a probe and abandoning a running one. */
    private fun onProbeButton() {
        if (probe.isRunning) cancelProbe() else startProbe()
    }

    private fun startProbe() {
        if (probe.isRunning) return
        syncAll()
        val problem = ToolchainWizardLogic.connectionProblem(profile)
        if (problem != null) {
            setErrorText(problem)
            probeStatus.text = html(problem)
            return
        }
        val snapshot = profile.deepCopy()
        val key = connectionKey(snapshot)
        val project = projectForOverride() ?: openProjects.firstOrNull()
        val command = ProbeCommandPreview.wizard(snapshot)?.display
        val budget = ProbeBudget.budgetMs(snapshot)
        probe = probe.start(
            ToolchainWizardProbe.targetLabel(snapshot),
            command,
            System.currentTimeMillis(),
            budget
        )
        val generation = probe.generation
        val startedAt = probe.startedAtMillis
        LOG.info(
            "Probe start: target='${probe.target}', generation=$generation, budgetMs=$budget, " +
                "command=${commandSummary(command)}"
        )
        try {
            setErrorText(null)
            renderProbe()
            ApplicationManager.getApplication().executeOnPooledThread {
                val outcome = runCatching { ToolchainWizardProbe.run(snapshot, project) }
                    .getOrElse {
                        LOG.warn("Probe worker failed: generation=$generation", it)
                        WizardProbeOutcome.failed(it.message ?: it.javaClass.simpleName)
                    }
                try {
                    // The wizard is a modal dialog: WITHOUT ModalityState.any() the default
                    // NON_MODAL state would defer this runnable until the dialog closes, leaving
                    // the UI in "Probing…" with a live worker that already finished.
                    ApplicationManager.getApplication().invokeLater({
                        if (isDisposed) return@invokeLater
                        // The controls are restored on every path; only the result is generation-gated.
                        val completion = probe.complete(generation)
                        if (!completion.applyResult) {
                            LOG.info(
                                "Probe result ignored: generation=$generation, " +
                                    "current=${probe.generation}, phase=${probe.phase}"
                            )
                            return@invokeLater
                        }
                        probe = completion.state
                        renderProbe()
                        LOG.info(
                            "Probe complete: generation=$generation, " +
                                "elapsedMs=${System.currentTimeMillis() - startedAt}, " +
                                "connected=${outcome.connected}, tools=${outcome.probes.size}, " +
                                "missingRequired=${outcome.missingRequired.size}"
                        )
                        applyProbe(outcome, key)
                    }, ModalityState.any())
                } catch (e: Exception) {
                    LOG.warn("Probe completion could not be scheduled: generation=$generation", e)
                }
            }
        } catch (e: Exception) {
            // A failure between start() and the pooled submission must not strand RUNNING.
            LOG.warn("Probe could not start: generation=$generation, target='${probe.target}'", e)
            probe = probe.cancel("Probe could not start — ${e.message ?: e.javaClass.simpleName}")
            renderProbe()
        }
    }

    /** Restores the UI immediately; the pooled thread finishes harmlessly and is ignored. */
    private fun cancelProbe() {
        if (!probe.isRunning) return
        LOG.info(
            "Probe cancel: generation=${probe.generation}, target='${probe.target}', " +
                "elapsedMs=${System.currentTimeMillis() - probe.startedAtMillis}"
        )
        probe = probe.cancel()
        renderProbe()
    }

    private fun applyProbe(outcome: WizardProbeOutcome, key: String) {
        if (key != connectionKey(profile)) {
            LOG.info(
                "Probe superseded: generation=${probe.generation}, target='${probe.target}', " +
                    "reason=connection settings changed"
            )
            detection = null
            probedKey = null
            probe = probe.withNotice(ProbeUiState.SUPERSEDED_NOTICE)
            renderProbe()
            return
        }
        detection = outcome
        probedKey = key
        archPrompted = false
        if (outcome.connected) {
            ToolchainWizardLogic.applyDetection(profile, outcome)
            fillDetectionFields()
        }
        probeStatus.text = html(
            if (outcome.connected) outcome.detail else "Connection failed — ${outcome.detail}"
        )
        probeStatus.toolTipText = outcome.detail
        renderDetection()
        maybePromptArch()
    }

    /** Renders progress, labels and enablement from [probe] alone; safe to call any time. */
    private fun renderProbe(nowMillis: Long = System.currentTimeMillis()) {
        if (probe.deadlineExceeded(nowMillis)) {
            val expired = probe
            probe = probe.watchdog(nowMillis)
            LOG.info(
                "Probe deadline: generation=${expired.generation}, target='${expired.target}', " +
                    "budgetMs=${expired.budgetMillis}"
            )
        }
        val running = probe.isRunning
        probeButton.text = if (running) CANCEL_LABEL else PROBE_LABEL
        detectButton.text = if (running) CANCEL_LABEL else DETECT_LABEL
        probeButton.isEnabled = true
        detectButton.isEnabled = true
        progress.isVisible = running
        probeStatus.text = probe.statusText(nowMillis).takeIf(String::isNotBlank)?.let(::html).orEmpty()
        renderDetection(nowMillis)
        if (running) ensureProbeTimer() else stopProbeTimer()
    }

    private fun renderDetection(nowMillis: Long = System.currentTimeMillis()) {
        val outcome = detection
        setDetectionText(
            when {
                probe.isRunning -> probingText(nowMillis)
                outcome != null -> ToolchainWizardProbe.summarize(outcome)
                probe.notice != null -> noticeText(probe.notice.orEmpty())
                else -> NO_PROBE
            }
        )
        warningLabel.text = outcome
            ?.let(ToolchainWizardLogic::probeWarning)
            ?.let { html(it) }
            .orEmpty()
        archHintLabel.text = html(
            outcome
                ?.takeIf { it.connected }
                ?.let { ToolchainWizardLogic.archHint(profile, it.devices) }
                .orEmpty()
        )
        chooseArchButton.isEnabled = !probe.isRunning && (outcome?.archChoices?.size ?: 0) > 1
    }

    /** Progress text for the detection area: target, elapsed seconds, and the exact command. */
    private fun probingText(nowMillis: Long): String = buildString {
        append("Probing ").append(probe.target).append('…')
        if (probe.showsElapsed(nowMillis)) {
            append(' ').append(probe.elapsedSeconds(nowMillis)).append(" s")
        }
        probe.command?.let {
            appendLine()
            appendLine()
            append(it)
        }
        appendLine()
        appendLine()
        append("Cancel stops waiting here; the command may still finish on the target.")
    }

    /** Superseded/cancelled explanation that keeps the last probed command diagnosable. */
    private fun noticeText(notice: String): String = buildString {
        append(notice)
        probe.command?.let {
            appendLine()
            appendLine()
            appendLine("Command (last probe):")
            append(it)
        }
    }

    /** Re-renders at most once per second while probing so the elapsed time stays live. */
    private fun ensureProbeTimer() {
        if (probeTimer != null) return
        probeTimer = Timer(WATCHDOG_TICK_MILLIS) {
            if (!isDisposed) renderProbe()
        }.apply { start() }
    }

    private fun stopProbeTimer() {
        probeTimer?.stop()
        probeTimer = null
    }

    /** Writes the detection area only when the text really changed, preserving the caret. */
    private fun setDetectionText(text: String) {
        if (detectionArea.text == text) return
        val caret = detectionArea.caretPosition.coerceAtMost(text.length)
        detectionArea.text = text
        detectionArea.caretPosition = caret
    }

    private fun maybePromptArch() {
        val outcome = detection ?: return
        if (archPrompted || !outcome.connected || outcome.archChoices.size <= 1) return
        if (profile.gpuArch.isNotBlank()) return
        archPrompted = true
        chooseArch()
    }

    @Suppress("DEPRECATION")
    private fun chooseArch() {
        val choices = detection?.archChoices.orEmpty()
        when {
            choices.isEmpty() -> return
            choices.size == 1 -> setArch(choices.single().arch)
            else -> {
                val labels = choices.map {
                    "${it.label} — CC ${it.computeCapability} (${it.arch})"
                }.toTypedArray()
                val chosen = Messages.showChooseDialog(
                    "This machine reports ${choices.size} distinct GPU compute capabilities. " +
                        "Choose the one nvcc should target:",
                    "Detect GPU Architecture",
                    labels,
                    labels.first(),
                    Messages.getQuestionIcon()
                )
                choices.getOrNull(chosen)?.let { setArch(it.arch) }
            }
        }
    }

    private fun setArch(arch: String) {
        profile.gpuArch = arch
        archField.text = arch
        renderDetection()
    }

    private fun confirmMissingTools(warning: String): Boolean = Messages.showYesNoDialog(
        warning,
        "Create toolchain anyway?",
        "Create Anyway",
        "Back",
        Messages.getWarningIcon()
    ) == Messages.YES

    // ---------------------------------------------------------------- field sync

    private fun loadAllFields() {
        loadConnectionFields()
        loadMappingFields()
        loadDetectionFields()
        applyingUi = true
        flavorCombo.selectedItem = profile.flavor
        applyingUi = false
        presetCombo.selectedItem = profile.buildPreset
        presetCombo.renderer = enumRenderer { it.label }
        updatePresetHint()
        updateKindSelection()
        updateFlavorVisibility()
        updateEnablement()
    }

    private fun loadConnectionFields() {
        hostField.text = profile.remote.host
        portSpinner.value = profile.remote.port
        userField.text = profile.remote.user
        identityField.text = profile.remote.identityFile
        extraOptionsField.text = profile.remote.extraSshOptions
        connectTimeoutSpinner.value = profile.remote.connectTimeoutSeconds
        targetField.text = profile.remote.target
    }

    private fun loadMappingFields() {
        applyingUi = true
        identityRadio.isSelected = profile.mapping.mode == PathMappingMode.IDENTITY
        prefixRadio.isSelected = profile.mapping.mode == PathMappingMode.PREFIX_PAIR
        applyingUi = false
        localRootField.text = profile.mapping.localRoot
        remoteRootField.text = profile.mapping.remoteRoot
        caseSensitiveBox.isSelected = profile.mapping.caseSensitive
    }

    private fun loadDetectionFields() {
        archField.text = profile.gpuArch
        nvccField.text = profile.nvccPath
        ncuField.text = profile.ncuPath
        nsysField.text = profile.nsysPath
        sanitizerField.text = profile.sanitizerPath
        cudaGdbField.text = profile.cudaGdbPath
        nvidiaSmiField.text = profile.nvidiaSmiPath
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
    }

    private fun fillDetectionFields() {
        fillIfBlank(archField, profile.gpuArch)
        fillIfBlank(nvccField, profile.nvccPath)
        fillIfBlank(ncuField, profile.ncuPath)
        fillIfBlank(nsysField, profile.nsysPath)
        fillIfBlank(sanitizerField, profile.sanitizerPath)
        fillIfBlank(cudaGdbField, profile.cudaGdbPath)
        fillIfBlank(nvidiaSmiField, profile.nvidiaSmiPath)
        fillIfBlank(glslcField, profile.glslcPath)
        fillIfBlank(glslangField, profile.glslangValidatorPath)
        fillIfBlank(spirvDisField, profile.spirvDisPath)
        fillIfBlank(spirvValField, profile.spirvValPath)
        fillIfBlank(vulkanInfoField, profile.vulkanInfoPath)
        fillIfBlank(renderdocField, profile.renderdocPath)
        if (validationLayerPathField.text.isBlank() && profile.vulkanValidationLayerPath.isNotBlank()) {
            validationLayerPathField.text = profile.vulkanValidationLayerPath
        }
        fillIfBlank(validationReportFlagsField, profile.vulkanValidationReportFlags)
        fillIfBlank(validationMessageIdFilterField, profile.vulkanValidationMessageIdFilter)
    }

    private fun fillIfBlank(field: JBTextField, value: String) {
        if (field.text.isBlank() && value.isNotBlank()) field.text = value
    }

    private fun syncAll() {
        syncLocation()
        syncConnection()
        syncMapping()
        syncDetection()
        syncFinish()
    }

    /** Flushes the visible step before navigating away, so Back never discards typed values. */
    private fun syncCurrentStep() {
        when (steps[index]) {
            WizardStep.LOCATION -> syncLocation()
            WizardStep.CONNECTION -> syncConnection()
            WizardStep.MAPPING -> syncMapping()
            WizardStep.DETECTION -> syncDetection()
            WizardStep.FINISH -> syncFinish()
        }
    }

    private fun syncLocation() {
        val kind = selectedKind()
        if (profile.kind != kind) ToolchainWizardLogic.applyKind(profile, kind)
        val flavor = flavorCombo.selectedItem as? ToolchainFlavor ?: profile.flavor
        if (profile.flavor != flavor) ToolchainWizardLogic.applyFlavor(profile, flavor)
        profile.transferRemoteFiles = false
    }

    private fun syncConnection() {
        profile.remote.host = hostField.text.trim()
        profile.remote.port = portSpinner.value as Int
        profile.remote.user = userField.text.trim()
        profile.remote.identityFile = identityField.text.trim()
        profile.remote.extraSshOptions = extraOptionsField.text.trim()
        profile.remote.connectTimeoutSeconds = connectTimeoutSpinner.value as Int
        profile.remote.target = targetField.text.trim()
    }

    private fun syncMapping() {
        profile.mapping.mode =
            if (prefixRadio.isSelected) PathMappingMode.PREFIX_PAIR else PathMappingMode.IDENTITY
        profile.mapping.localRoot = localRootField.text.trim()
        profile.mapping.remoteRoot = remoteRootField.text.trim()
        profile.mapping.caseSensitive = caseSensitiveBox.isSelected
    }

    private fun syncDetection() {
        profile.gpuArch = archField.text.trim()
        profile.nvccPath = nvccField.text.trim()
        profile.ncuPath = ncuField.text.trim()
        profile.nsysPath = nsysField.text.trim()
        profile.sanitizerPath = sanitizerField.text.trim()
        profile.cudaGdbPath = cudaGdbField.text.trim()
        profile.nvidiaSmiPath = nvidiaSmiField.text.trim()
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
    }

    private fun syncFinish() {
        profile.name = nameField.text.trim()
        profile.buildPreset =
            presetCombo.selectedItem as? NvccBuildPreset ?: NvccBuildPreset.DEFAULT
    }

    // ---------------------------------------------------------------- enablement / naming

    private fun updateEnablement() {
        val kind = profile.kind
        val remote = kind != ToolchainKind.LOCAL
        listOf(
            hostField, portSpinner, userField, identityField, extraOptionsField,
            connectTimeoutSpinner
        ).forEach { it.isEnabled = remote }
        targetField.isEnabled = kind == ToolchainKind.PLUGIN_SSH_SHARED_FS
        connectionNote.isVisible = remote
        connectionNote.text = html(connectionNoteText(kind))
        val prefix = kind == ToolchainKind.PLUGIN_SSH_SHARED_FS &&
            profile.mapping.mode == PathMappingMode.PREFIX_PAIR
        localRootField.isEnabled = prefix
        remoteRootField.isEnabled = prefix
        caseSensitiveBox.isEnabled = prefix
        chooseArchButton.isEnabled = !probe.isRunning && (detection?.archChoices?.size ?: 0) > 1
    }

    private fun connectionNoteText(kind: ToolchainKind): String = when (kind) {
        ToolchainKind.LOCAL -> ""
        ToolchainKind.PLUGIN_SSH_SHARED_FS ->
            "The plugin opens this SSH connection itself. The project must already be visible on " +
                "the host at the mapped path; the plugin never copies files."
        ToolchainKind.CLION_SSH_DEFAULT ->
            "CLion owns this connection. The fields below are informational; Test connection uses " +
                "CLion's default SSH toolchain (an open project is required). CLion also owns path " +
                "mapping and deployment, so no mapping step is shown."
    }

    private fun updateKindSelection() {
        applyingUi = true
        kindButtons[profile.kind]?.isSelected = true
        applyingUi = false
    }

    /** Hides the tool fields that do not apply to the chosen flavor; N/A tools never block Finish. */
    private fun updateFlavorVisibility() {
        cudaSection?.isVisible = profile.flavor.usesCuda
        vulkanSection?.isVisible = profile.flavor.usesVulkan
        cudaPresetSection?.isVisible = profile.flavor.usesCuda
        flavorHint.text = html(profile.flavor.description)
        applyingUi = true
        flavorCombo.selectedItem = profile.flavor
        applyingUi = false
    }

    private fun updatePresetHint() {
        val preset = presetCombo.selectedItem as? NvccBuildPreset ?: NvccBuildPreset.DEFAULT
        presetHint.text = html(preset.description)
        presetHint.font = JBUI.Fonts.smallFont()
    }

    private fun suggestName() {
        updateFinishSummary()
        syncFinish()
        val outcome = detection
        val suggestion = ToolchainWizardLogic.suggestedName(
            outcome?.archChoices.orEmpty(),
            profile.kind,
            profile.remote.host.takeIf { profile.kind != ToolchainKind.LOCAL }.orEmpty(),
            fallback = "New toolchain"
        )
        val unique = uniqueProfileName(existingNames, suggestion)
        if (!nameTouched || nameField.text.isBlank() || nameField.text == lastSuggestion) {
            applyingUi = true
            nameField.text = unique
            applyingUi = false
            nameTouched = false
            lastSuggestion = unique
        }
    }

    private fun touchName() {
        if (!applyingUi) nameTouched = true
    }

    private fun updateFinishSummary() {
        syncAll()
        val kind = profile.kind.label
        val host = profile.remote.host.takeIf { profile.kind != ToolchainKind.LOCAL && it.isNotBlank() }
        val mapping = when {
            !ToolchainWizardLogic.requiresMapping(profile.kind) -> "not used"
            profile.mapping.mode == PathMappingMode.IDENTITY -> "identity (same paths)"
            else -> "${profile.mapping.localRoot} → ${profile.mapping.remoteRoot}"
        }
        val arch = if (profile.flavor.usesCuda) profile.gpuArch.ifBlank { "nvcc default" } else "not used"
        val toolkit = if (profile.flavor.usesCuda) CudaToolkitPaths.toolkitSummary(profile) else null
        val vulkan = if (profile.flavor.usesVulkan) VulkanToolkitPaths.sdkSummary(profile) else null
        finishSummary.text = html(
            "Where: $kind${host?.let { " · $it" }.orEmpty()}\n" +
                "Flavor: ${profile.flavor.label}\n" +
                "Mapping: $mapping\n" +
                "Architecture: $arch · Preset: ${profile.buildPreset.label}" +
                (toolkit?.let { "\nToolkit: $it" } ?: "") +
                (vulkan?.let { "\nVulkan SDK: $it" } ?: "")
        )
    }

    private fun buildProjectControls() {
        useProjectCheck.isVisible = openProjects.size <= 1
        useProjectCheck.text = when {
            openProjects.isEmpty() -> "Use for this project (no project is open)"
            else -> "Use for this project: ${openProjects.single().name}"
        }
        useProjectCheck.isEnabled = openProjects.size == 1
        projectCombo.isVisible = openProjects.size > 1
        val choices = listOf(ProjectChoice(null, "Application default only")) +
            openProjects.map { ProjectChoice(it, it.name) }
        choices.forEach { projectCombo.addItem(it) }
        projectCombo.selectedIndex = 0
        projectCombo.renderer = object : SimpleListCellRenderer<ProjectChoice>() {
            override fun customize(
                list: JList<out ProjectChoice>,
                value: ProjectChoice?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean
            ) {
                text = value?.label.orEmpty()
            }
        }
        projectNote.text = html(
            when {
                openProjects.isEmpty() ->
                    "No project is open. The profile becomes the application default; a project " +
                        "can select it later."
                openProjects.size == 1 ->
                    "Checked means this project switches to the new profile. The change is saved " +
                        "together with the settings."
                else ->
                    "Pick one open project to switch to the new profile, or keep the application " +
                        "default only."
            }
        )
        projectNote.font = JBUI.Fonts.smallFont()
    }

    private fun selectedKind(): ToolchainKind =
        kindButtons.entries.firstOrNull { it.value.isSelected }?.key ?: profile.kind

    private fun connectionKey(profile: ToolchainProfile): String =
        "${profile.flavor}|${profile.kind}|${profile.remote.host}|${profile.remote.port}|" +
            "${profile.remote.user}|${profile.remote.identityFile}|${profile.remote.extraSshOptions}|" +
            "${profile.remote.connectTimeoutSeconds}|${profile.remote.target}"

    // ---------------------------------------------------------------- helpers

    private fun labelHelpers() {
        probeStatus.toolTipText = "Result of the last probe; the full ssh error is shown here."
        nameField.toolTipText = "Display name shown in the toolchain list"
        archField.toolTipText = "e.g. sm_120 — passed as -arch=<value>; empty = nvcc default"
        validationLayerPathField.toolTipText =
            "Optional directory containing VkLayer_khronos_validation.json. Passed as VK_LAYER_PATH for validation runs."
        validationReportFlagsField.toolTipText =
            "VK_KHRONOS_VALIDATION_REPORT_FLAGS: comma/space separated error,warn,perf,info,debug. Empty = layer default."
        validationMessageIdFilterField.toolTipText =
            "VK_KHRONOS_VALIDATION_MESSAGE_ID_FILTER: comma/space separated VUID/message IDs to suppress."
        warningLabel.isVisible = true
    }

    private fun scroll(component: JComponent): JComponent = JBScrollPane(component).apply {
        border = JBUI.Borders.empty()
        verticalScrollBar.unitIncrement = 16
    }

    private fun html(text: String, width: Int = WIDTH): String =
        "<html><body style='width: ${width}px'>" +
            text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\n", "<br>") +
            "</body></html>"

    private fun htmlLabel(text: String, width: Int = WIDTH): JBLabel = JBLabel(html(text, width))

    private fun indented(component: JComponent, left: Int): JComponent =
        component.apply { border = JBUI.Borders.emptyLeft(left) }

    private fun fileField(title: String): TextFieldWithBrowseButton =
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

    private data class ProjectChoice(val project: Project?, val label: String)

    private companion object {
        private val LOG = Logger.getInstance(ToolchainWizard::class.java)

        /** One log-safe line: the first non-blank line of an already-redacted renderer. */
        fun commandSummary(command: String?): String =
            command?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(300) ?: "(none)"

        const val WIDTH = 600
        const val INDENT = 26
        const val PROBE_LABEL = "Test connection"
        const val DETECT_LABEL = "Detect now"
        const val CANCEL_LABEL = "Cancel"
        const val WATCHDOG_TICK_MILLIS = 1_000
        const val NO_PROBE =
            "No probe yet. Test the connection or press Detect now to read tool versions, " +
                "the GPU name and its compute capability."
    }
}
