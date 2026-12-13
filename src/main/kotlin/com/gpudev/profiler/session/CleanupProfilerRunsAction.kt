/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.ui.console.GpuConsoleService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path

/**
 * Explicit cleanup for `Profile from the IDE` output below `<project>/.gpudev/profiler/`.
 *
 * Scanning, deletion and size accounting live in [ProfilerRunCleanup]; this action only scans and
 * deletes on a background task and reopens the UI on the EDT. Cleanup is never automatic: old
 * runs stay on disk until this action is invoked and confirmed.
 */
class CleanupProfilerRunsAction : AnAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun update(e: AnActionEvent) {
        val project = e.project
        e.presentation.isEnabled = project?.basePath != null
        e.presentation.description = project?.basePath
            ?.let { "Review and delete profiling runs below ${ProfilerRunCleanup.profilerRoot(Path.of(it))}" }
            ?: "Review and delete old profiling runs"
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val basePath = project.basePath ?: return
        val root = ProfilerRunCleanup.profilerRoot(Path.of(basePath))
        GpuToolchain.inBackground(
            project,
            "Scanning profiling runs",
            { ProfilerRunCleanup.scan(root) },
            { scan -> chooseRuns(project, scan) }
        )
    }

    /** Runs on the EDT once the background scan finished. */
    private fun chooseRuns(project: Project, scan: ProfilerRunScan) {
        if (scan.runs.isEmpty()) {
            notify(
                project,
                "No profiling runs to clean up",
                scan.message ?: "No <timestamp>-<ncu|nsys> directories were found in ${scan.root}.",
                NotificationType.INFORMATION
            )
            return
        }
        val dialog = ProfilerCleanupDialog(project, scan)
        if (!dialog.showAndGet()) return
        val selected = dialog.selectedRuns
        if (selected.isEmpty()) return
        val bytes = selected.sumOf { it.sizeBytes }
        val confirmed = Messages.showYesNoDialog(
            project,
            "Delete ${selected.size} profiling run(s) from ${scan.root}?\n\n" +
                "${ProfilerRunCleanup.humanReadableSize(bytes)} will be reclaimed. " +
                "The selected directories and their reports are removed permanently.",
            "Delete Profiling Runs",
            "Delete",
            "Cancel",
            Messages.getWarningIcon()
        )
        if (confirmed != Messages.YES) return
        delete(project, scan.root, selected)
    }

    /**
     * Deletion stays on a background task because removing a run tree is filesystem work; the
     * imported-report state is not exposed by the profiler service today, so no directory is
     * pinned, but [ProfilerRunCleanup.delete] keeps the protected-directory guard for callers
     * that have that state.
     */
    private fun delete(project: Project, root: Path, selected: List<ProfilerRunDirectory>) {
        GpuToolchain.inBackground(
            project,
            "Deleting profiling runs",
            { ProfilerRunCleanup.delete(root, selected) },
            { outcome -> report(project, root, selected.size, outcome) }
        )
    }

    /** Runs on the EDT: refresh the VFS, write the console summary and notify the user. */
    private fun report(project: Project, root: Path, requested: Int, outcome: ProfilerCleanupOutcome) {
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(root.toFile())
        val failure = outcome.failure
        if (failure == null) {
            val bytes = ProfilerRunCleanup.humanReadableSize(outcome.reclaimedBytes)
            GpuConsoleService.getInstance(project).print(
                "Profile from the IDE · cleanup",
                "Deleted ${outcome.deleted.size} run(s) from ${root}.\nReclaimed: $bytes."
            )
            notify(
                project,
                "Deleted ${outcome.deleted.size} profiling run(s)",
                "Reclaimed $bytes from ${root}.",
                NotificationType.INFORMATION
            )
            return
        }
        val progress = if (outcome.deleted.isEmpty()) {
            "No run directory was deleted."
        } else {
            "Deleted ${outcome.deleted.size} of $requested run(s) and reclaimed " +
                "${ProfilerRunCleanup.humanReadableSize(outcome.reclaimedBytes)}."
        }
        val body = "$progress\n${failure.path}\n${failure.reason}"
        GpuConsoleService.getInstance(project).print("Profile from the IDE · cleanup failed", body, error = true)
        notify(project, "Profiling cleanup was incomplete", body, NotificationType.ERROR)
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance().getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }
}
