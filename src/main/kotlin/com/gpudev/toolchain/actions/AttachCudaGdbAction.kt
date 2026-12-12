/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.actions

import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ResolvedToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.debug.CudaGdbAttachCommand
import com.gpudev.toolchain.debug.CudaGdbAttachPreflight
import com.gpudev.toolchain.debug.CudaGdbLaunchRequest
import com.gpudev.toolchain.debug.CudaGdbSession
import com.gpudev.toolchain.debug.CudaGdbStartupPresets
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.settings.GpuDevSettings
import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainPresentation
import com.gpudev.toolchain.ssh.CudaGdbRemoteCommand
import java.io.File
import javax.swing.JCheckBox
import javax.swing.JComponent

/**
 * Attaches an interactive cuda-gdb session to a running process, selected by PID.
 *
 * The session reuses [CudaGdbSession], so attach and launch share the Run tab, the stop button and
 * the `GpuSourceLineFilter`. Local profiles run `cuda-gdb -p <pid>` directly. The plugin SSH
 * backend runs the same command over `ssh -tt` after a best-effort `ps` check on the host. CLion's
 * default SSH toolchain is refused for the same reason as in "Debug with cuda-gdb": its API only
 * runs captured commands and cannot host an interactive debugger.
 */
class AttachCudaGdbAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        val flavorReason = project?.let {
            GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(it).flavor)
        }
        e.presentation.isEnabled = project != null && flavorReason == null
        e.presentation.description = flavorReason
            ?: "Attach an interactive cuda-gdb session to a running process by PID"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val flavorReason = GpuActionPresentation.cudaToolUnavailableReason(GpuToolchain.activeProfile(project).flavor)
        if (flavorReason != null) {
            notify(project, "cuda-gdb unavailable", flavorReason, NotificationType.WARNING)
            return
        }
        GpuToolchain.recordProfileUsage(project, ACTION_ID)
        GpuToolchain.inBackground(project, "Checking cuda-gdb availability", { _ -> probe(project) }, { probe ->
            when {
                probe.clionRemote -> notify(project, CudaGdbMessages.clionRemoteRefusal(), NotificationType.WARNING)
                probe.missingHost -> notify(project, CudaGdbMessages.missingHost(probe.resolved), NotificationType.WARNING)
                probe.gdb == null -> notify(project, CudaGdbMessages.missingCudaGdb(probe.resolved), NotificationType.WARNING)
                else -> openDialog(project, probe)
            }
        })
    }

    /** Resolves the backend and cuda-gdb without touching the remote host for impossible cases. */
    private fun probe(project: Project): Probe {
        val resolved = ToolchainResolver.resolve(project)
        val remote = resolved.profile.kind == ToolchainKind.PLUGIN_SSH_SHARED_FS
        val missingHost = remote && resolved.profile.remote.host.isBlank()
        val clionRemote = resolved.profile.kind == ToolchainKind.CLION_SSH_DEFAULT && GpuToolchain.isRemote(project)
        val gdb = if (missingHost || clionRemote) null else GpuToolchain.cudaGdb(project)
        return Probe(resolved, clionRemote, missingHost, gdb)
    }

    private fun openDialog(project: Project, probe: Probe) {
        val remote = probe.resolved.profile.kind == ToolchainKind.PLUGIN_SSH_SHARED_FS
        val dialog = AttachDialog(project, probe.resolved, probe.gdb.orEmpty(), remote)
        if (!dialog.showAndGet()) return
        val request = dialog.request ?: return
        savePresets(probe.resolved.profile.id, request.presets)
        if (remote) {
            launchRemote(project, probe.resolved, probe.gdb, request)
        } else {
            launchLocal(project, probe.resolved, probe.gdb, request)
        }
    }

    /**
     * The preset checkboxes belong to the active toolchain profile. Attach edits only the three
     * setup flags; `run on start` stays a launch-only preference and is carried through unchanged.
     */
    private fun savePresets(profileId: String, presets: CudaGdbStartupPresets) {
        val profile = GpuDevSettings.getInstance().state.profiles.firstOrNull { it.id == profileId } ?: return
        profile.gdbBreakOnLaunch = presets.breakOnLaunch
        profile.gdbBreakOnError = presets.breakOnError
        profile.gdbNoPagination = presets.noPagination
        profile.gdbRunOnStart = presets.runOnStart
    }

    private fun launchLocal(
        project: Project,
        resolved: ResolvedToolchain,
        resolvedGdb: String?,
        request: AttachRequest
    ) {
        val gdb = request.gdbPath.ifBlank { resolvedGdb ?: return }
        val command = CudaGdbAttachCommand.build(
            gdb,
            request.extraArguments,
            request.pid,
            request.quiet,
            request.presets
        )
        // No executable exists to derive a directory from; the project root is the least surprising
        // base for relative source paths and for cuda-gdb's own file commands.
        val workDirectory = project.basePath?.let(::File)?.takeIf { it.isDirectory }
        val title = "cuda-gdb: attach PID ${request.pid}"
        val header = "Attach to PID ${request.pid} on ${ToolchainPresentation.displayName(resolved.profile)} " +
            "(${ToolchainPresentation.kindShort(resolved.profile.kind)})"
        CudaGdbSession.launch(
            project,
            CudaGdbLaunchRequest(command, workDirectory, title, header = header)
        )?.let { error ->
            notify(project, "cuda-gdb could not attach", error, NotificationType.ERROR)
        }
    }

    private fun launchRemote(
        project: Project,
        resolved: ResolvedToolchain,
        resolvedGdb: String?,
        request: AttachRequest
    ) {
        val gdb = request.gdbPath.ifBlank { resolvedGdb ?: return }
        val host = resolved.profile.remote.host.trim()
        GpuToolchain.inBackground(
            project,
            "Checking PID ${request.pid} on $host",
            { _ -> preflight(project, request.pid) },
            { status -> planAndLaunchRemote(project, resolved, gdb, request, status) }
        )
    }

    /** Runs `ps -p <pid> -o comm=` through the active transport (never on the local machine). */
    private fun preflight(project: Project, pid: Long): CudaGdbAttachPreflight.Status {
        val result = GpuToolchain.execute(
            project,
            ToolInvocation(CudaGdbAttachPreflight.command(pid)),
            timeoutMsOverride = PREFLIGHT_TIMEOUT_MS
        )
        return CudaGdbAttachPreflight.parse(
            exitCode = result.exitCode,
            stdout = result.stdout,
            timedOut = result.timedOut,
            stderr = result.stderr
        )
    }

    private fun planAndLaunchRemote(
        project: Project,
        resolved: ResolvedToolchain,
        gdb: String,
        request: AttachRequest,
        status: CudaGdbAttachPreflight.Status
    ) {
        if (status is CudaGdbAttachPreflight.Status.Missing) {
            notifyMissingProcess(project, resolved, request.pid)
            return
        }
        // Unknown pre-flight outcomes (no ps, timeout, transport hiccup) never block: cuda-gdb itself
        // reports whether the PID exists and whether it may be attached to.
        val plan = CudaGdbRemoteCommand.planAttach(
            remote = resolved.profile.remote,
            mapper = resolved.mapper,
            gdb = gdb,
            extraArguments = request.extraArguments,
            pid = request.pid,
            quiet = request.quiet,
            presets = request.presets
        )
        when (plan) {
            is CudaGdbRemoteCommand.Plan.Failure ->
                notify(project, "cuda-gdb could not attach", plan.message, NotificationType.ERROR)

            is CudaGdbRemoteCommand.Plan.Ready -> {
                val host = resolved.profile.remote.host.trim()
                val title = "cuda-gdb: attach PID ${request.pid} @ $host"
                val header = "Plugin SSH backend (${ToolchainPresentation.displayName(resolved.profile)}) · " +
                    "host $host · working directory ${plan.remoteDirectory ?: "ssh login directory"} · " +
                    "no file transfer · attach to PID ${request.pid}"
                CudaGdbSession.launch(
                    project,
                    CudaGdbLaunchRequest(
                        command = plan.commandLine,
                        workDirectory = null,
                        title = title,
                        mapper = resolved.mapper,
                        header = header
                    )
                )?.let { error ->
                    notify(
                        project,
                        "cuda-gdb could not attach",
                        "$error\n\nRemote command: ${plan.remoteCommand}",
                        NotificationType.ERROR
                    )
                }
            }
        }
    }

    private fun notifyMissingProcess(project: Project, resolved: ResolvedToolchain, pid: Long) {
        val host = resolved.profile.remote.host.trim()
        notify(
            project,
            "PID $pid was not found on $host",
            "No process with PID $pid is visible on '$host' (checked with ps -p PID -o comm=). Start the " +
                "process on that host first; a process inside another container or PID namespace is not " +
                "visible here. cuda-gdb itself reports ptrace and permission restrictions when attaching.",
            NotificationType.ERROR
        )
    }

    private fun notify(project: Project, text: CudaGdbMessages.Text, type: NotificationType) {
        notify(project, text.title, text.message, type)
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }

    private data class Probe(
        val resolved: ResolvedToolchain,
        val clionRemote: Boolean,
        val missingHost: Boolean,
        val gdb: String?
    )

    private data class AttachRequest(
        val pid: Long,
        val gdbPath: String,
        val extraArguments: String,
        val quiet: Boolean,
        val presets: CudaGdbStartupPresets
    )

    private class AttachDialog(
        project: Project,
        resolved: ResolvedToolchain,
        gdb: String,
        private val remote: Boolean
    ) : DialogWrapper(project) {

        private val initialPresets = CudaGdbStartupPresets.of(resolved.profile)
        /** Hidden launch preference: attach must not clear it, and it is never rendered here. */
        private val runOnStart = initialPresets.runOnStart
        private val pidField = JBTextField()
        private val gdbField = TextFieldWithBrowseButton()
        private val extraArgumentsField = JBTextField()
        private val quietBox = JCheckBox("Quiet startup (-q)")
        private val breakOnLaunchBox = JCheckBox("Break at kernel launch", initialPresets.breakOnLaunch)
        private val breakOnErrorBox = JCheckBox("Stop on CUDA API errors", initialPresets.breakOnError)
        private val noPaginationBox = JCheckBox("Disable pagination", initialPresets.noPagination)
        private val presetPreview = JBLabel()
        private val backendLabel = JBLabel(backendText(resolved))
        private val permissionNote: JBLabel

        init {
            title = "Attach cuda-gdb to PID"
            pidField.emptyText.text = "e.g. 12345"
            gdbField.text = gdb
            gdbField.addBrowseFolderListener(
                "Select cuda-gdb Executable", null, project,
                FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor()
                    .withTitle("Select cuda-gdb Executable")
            )
            gdbField.toolTipText = "Empty = resolve cuda-gdb on the toolchain host"
            extraArgumentsField.emptyText.text = "Optional flags, e.g. -nx"
            quietBox.toolTipText = "Suppress cuda-gdb's startup banner"
            breakOnLaunchBox.toolTipText = CudaGdbStartupPresets.BREAK_ON_LAUNCH
            breakOnErrorBox.toolTipText = CudaGdbStartupPresets.BREAK_ON_ERROR
            noPaginationBox.toolTipText = CudaGdbStartupPresets.PAGINATION_OFF
            listOf(breakOnLaunchBox, breakOnErrorBox, noPaginationBox)
                .forEach { it.addItemListener { refreshPreview() } }
            refreshPreview()
            permissionNote = JBLabel(permissionText())
            init()
        }

        private fun presets(): CudaGdbStartupPresets = CudaGdbStartupPresets(
            breakOnLaunch = breakOnLaunchBox.isSelected,
            breakOnError = breakOnErrorBox.isSelected,
            noPagination = noPaginationBox.isSelected,
            runOnStart = runOnStart
        )

        private fun refreshPreview() {
            val rendered = presets().display(includeRun = false)
            presetPreview.text = if (rendered.isEmpty()) {
                "No startup presets for this attach session"
            } else {
                "Adds before -p: $rendered (run is launch-only)"
            }
        }

        val request: AttachRequest?
            get() {
                val pid = CudaGdbAttachCommand.parsePid(pidField.text) ?: return null
                return AttachRequest(
                    pid = pid,
                    gdbPath = gdbField.text.trim(),
                    extraArguments = extraArgumentsField.text.trim(),
                    quiet = quietBox.isSelected,
                    presets = presets()
                )
            }

        override fun doValidate(): ValidationInfo? {
            CudaGdbAttachCommand.validationError(pidField.text)?.let { return ValidationInfo(it, pidField) }
            return null
        }

        private fun permissionText(): String {
            val scope = if (remote) {
                "The PID is checked on the toolchain host first; a process in another container or " +
                    "PID namespace is not visible there."
            } else {
                "The process runs on this machine (see kernel.yama.ptrace_scope on Linux)."
            }
            return "<html>cuda-gdb attaches to the running process, so it needs ptrace permission for it.<br>" +
                "$scope<br>cuda-gdb reports permission errors itself.</html>"
        }

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("PID:", pidField)
            .addLabeledComponent("Attach to:", backendLabel)
            .addLabeledComponent("cuda-gdb (empty = PATH):", gdbField)
            .addLabeledComponent("Extra cuda-gdb arguments:", extraArgumentsField)
            .addComponent(quietBox)
            .addComponent(JBLabel("cuda-gdb startup presets (stored in this toolchain profile):"))
            .addComponent(breakOnLaunchBox)
            .addComponent(breakOnErrorBox)
            .addComponent(noPaginationBox)
            .addComponent(presetPreview)
            .addComponent(permissionNote)
            .panel

        private companion object {
            fun backendText(resolved: ResolvedToolchain): String {
                val profile = resolved.profile
                val host = profile.remote.host.trim()
                val hostSuffix = if (profile.kind != ToolchainKind.LOCAL && host.isNotEmpty()) " · $host" else ""
                return "${ToolchainPresentation.displayName(profile)} · " +
                    "${ToolchainPresentation.kindShort(profile.kind)}$hostSuffix"
            }
        }
    }

    private companion object {
        const val ACTION_ID = "attach-cuda-gdb"
        const val PREFLIGHT_TIMEOUT_MS = 15_000
    }
}
