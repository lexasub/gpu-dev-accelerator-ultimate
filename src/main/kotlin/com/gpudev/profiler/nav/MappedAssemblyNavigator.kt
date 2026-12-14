package com.gpudev.profiler.nav

import com.gpudev.languages.cuda.CudaFileType
import com.gpudev.languages.cuda.ptx.AssemblyComparisonRequest
import com.gpudev.languages.cuda.ptx.AssemblyNavigation
import com.gpudev.languages.cuda.ptx.AssemblyOutputKind
import com.gpudev.languages.cuda.ptx.AssemblyShowFlow
import com.gpudev.profiler.core.MappedProfilerMetric
import com.gpudev.projectplugin.kernels.KernelCatalog
import com.gpudev.projectplugin.kernels.KernelCatalogResult
import com.gpudev.projectplugin.kernels.KernelSourceResolver
import com.gpudev.projectplugin.kernels.KernelSourceResult
import com.gpudev.projectplugin.load.PluginDirectory
import com.gpudev.projectplugin.load.PluginStatus
import com.gpudev.projectplugin.load.ProjectPluginService
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.profiler.ui.ProfilerUiService
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.ScrollType
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import java.nio.file.Path

/**
 * Navigates from a mapped profiler metric to the assembly comparison panel.
 *
 * If a comparison panel is already open for the project the navigation happens
 * inside it. Otherwise the same generation flow as Show Assembly is run (via
 * [AssemblyShowFlow]) with the requested line preselected, so the action never
 * silently does nothing.
 */
internal object MappedAssemblyNavigator {
    fun show(
        project: Project,
        sourcePath: String?,
        sourceLine: Int?,
        metrics: List<MappedProfilerMetric>,
        preferred: AssemblyOutputKind? = null
    ): Boolean {
        if (metrics.isEmpty()) {
            notifyNothingToShow(project)
            return false
        }
        val line = sourceLine ?: metrics.firstNotNullOfOrNull { it.sourceLine }
        val sassLine = metrics.flatMap { it.sassOutputLines }.distinct().minOrNull()
        val ptxLine = metrics.flatMap { it.ptxOutputLines }.distinct().minOrNull()
        val target = preferredTarget(preferred, sassLine, ptxLine)
        if (line == null && target == null) {
            notifyNothingToShow(project)
            return false
        }
        if (AssemblyComparisonRequest.navigateToMetric(project, line, sassLine, ptxLine)) return true
        return openComparison(project, sourcePath, line, target)
    }

    /**
     * Runs the Show Assembly flow for [sourcePath] with the requested line preselected. Every
     * failure path notifies the user and returns `false`, so the action never silently does nothing.
     */
    private fun openComparison(
        project: Project,
        sourcePath: String?,
        line: Int?,
        target: Pair<AssemblyOutputKind, Int>?
    ): Boolean {
        val sourceFile = resolveSourceFile(project, sourcePath)
        if (sourceFile == null) {
            notify(
                project,
                "Assembly comparison is not open",
                "Open the CUDA source file, then run Show Assembly (CUDA) once and retry from the gutter.",
                NotificationType.WARNING
            )
            return false
        }
        if (sourceFile.fileType != CudaFileType.INSTANCE) {
            notify(
                project,
                "Assembly comparison is not open",
                "${sourceFile.name} is not a CUDA source; run Show Assembly (CUDA) for the mapped source file first.",
                NotificationType.WARNING
            )
            return false
        }
        val sourceText = sourceText(sourceFile)
        if (sourceText == null) {
            notify(project, "Assembly comparison is not open", "Could not read ${sourceFile.name}.", NotificationType.WARNING)
            return false
        }
        AssemblyShowFlow.open(
            project,
            sourceFile.path,
            sourceFile.name,
            sourceText,
            AssemblyNavigation(line, target?.first, target?.second)
        )
        return true
    }

    /**
     * Opens the mapped source file at [sourceLine] (1-based), focusing the caret and centring the
     * editor. Used by the hot-lines table; unlike [show] this never needs an assembly comparison.
     *
     * Returns false only when the line is absent or the source file cannot be resolved; the
     * notification then explains what to do instead of failing silently.
     */
    fun openSourceAtLine(project: Project, sourcePath: String?, sourceLine: Int?): Boolean {
        val line = sourceLine?.takeIf { it > 0 } ?: return false
        val file = resolveSourceFile(project, sourcePath) ?: run {
            notify(
                project,
                "Source file not found",
                "Could not resolve the mapped NCU source file; re-import the report with a reachable source path.",
                NotificationType.WARNING
            )
            return false
        }
        val open = Runnable {
            val document = FileDocumentManager.getInstance().getDocument(file)
            if (document == null) {
                FileEditorManager.getInstance(project).openFile(file, true)
            } else {
                val caretLine = (line - 1).coerceIn(0, (document.lineCount - 1).coerceAtLeast(0))
                val offset = document.getLineStartOffset(caretLine)
                val editor = FileEditorManager.getInstance(project)
                    .openTextEditor(OpenFileDescriptor(project, file, offset), true)
                if (editor == null) {
                    OpenFileDescriptor(project, file, offset).navigate(true)
                } else {
                    editor.caretModel.moveToOffset(offset)
                    editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
                }
            }
        }
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) open.run() else app.invokeLater(open)
        return true
    }

    /**
     * Navigates from a selected kernel name to its declared source via the attached project
     * plugin's kernels payload, only when the mapped profiler source path is absent. Falls back to
     * [openSourceAtLine] with the existing mapping when no plugin applies or resolution fails.
     */
    fun openKernelSource(
        project: Project,
        kernelName: String?,
        sourcePath: String? = null,
        sourceLine: Int? = null
    ): Boolean {
        if (sourcePath != null) return openSourceAtLine(project, sourcePath, sourceLine)
        val resolved = resolvePluginKernelSource(project, kernelName)
        if (resolved != null) return openSourceAtLine(project, resolved, sourceLine ?: 1)
        return openSourceAtLine(project, null, sourceLine)
    }

    private fun resolvePluginKernelSource(project: Project, kernelName: String?): String? {
        val name = kernelName?.takeIf { it.isNotBlank() } ?: return null
        val root = project.basePath?.let { runCatching { Path.of(it) }.getOrNull() }
            ?.toAbsolutePath()?.normalize() ?: return null
        val status = runCatching { ProjectPluginService.getInstance(project).status() }.getOrNull()
            ?.takeIf { it.loaded } ?: return null
        val kernels = status.manifest?.kernels?.takeIf { it.isNotBlank() } ?: return null
        return resolvePluginCatalogSource(status, kernels, name, root)
    }

    private fun resolvePluginCatalogSource(
        status: PluginStatus,
        kernels: String,
        name: String,
        root: Path
    ): String? = runCatching {
        val payload = PluginDirectory(status.dir).readText(kernels) ?: return@runCatching null
        val catalog = (KernelCatalog.parse(payload) as? KernelCatalogResult.Ok)?.catalog
            ?: return@runCatching null
        val ok = KernelSourceResolver.resolve(catalog, name, root) as? KernelSourceResult.Ok
            ?: return@runCatching null
        ok.absoluteSource?.takeIf { ok.exists }?.toString()
    }.getOrNull()

    private fun preferredTarget(
        preferred: AssemblyOutputKind?,
        sassLine: Int?,
        ptxLine: Int?
    ): Pair<AssemblyOutputKind, Int>? = when (preferred) {
        AssemblyOutputKind.SASS -> sassLine?.let { AssemblyOutputKind.SASS to it }
        AssemblyOutputKind.PTX -> ptxLine?.let { AssemblyOutputKind.PTX to it }
        null -> sassLine?.let { AssemblyOutputKind.SASS to it } ?: ptxLine?.let { AssemblyOutputKind.PTX to it }
    }

    private fun resolveSourceFile(project: Project, sourcePath: String?): VirtualFile? {
        val rawPath = sourcePath ?: ProfilerUiService.getInstance(project).currentMappedNcuSourcePath() ?: return null
        val localPath = runCatching { GpuToolchain.localPath(project, rawPath) }.getOrNull() ?: rawPath
        val normalized = localPath.replace('\\', '/')
        val fs = LocalFileSystem.getInstance()
        return fs.findFileByPath(normalized) ?: runCatching { fs.refreshAndFindFileByPath(normalized) }.getOrNull()
    }

    private fun sourceText(file: VirtualFile): String? =
        FileDocumentManager.getInstance().getDocument(file)?.text
            ?: runCatching { VfsUtilCore.loadText(file) }.getOrNull()

    private fun notifyNothingToShow(project: Project) {
        notify(
            project,
            "No profiler metrics for this line",
            "Import an NCU report and attach it to the assembly comparison so metrics are mapped to source lines.",
            NotificationType.INFORMATION
        )
    }

    private fun notify(project: Project, title: String, content: String, type: NotificationType) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup("GPU Dev Accelerator")
            .createNotification(title, content, type)
            .notify(project)
    }

    /** Path equality tolerant of Windows separators and relative prefixes. */
    fun samePath(first: String, second: String): Boolean {
        val a = normalize(first)
        val b = normalize(second)
        return a == b || a.endsWith(b) || b.endsWith(a)
    }

    private fun normalize(path: String): String = runCatching {
        Path.of(path).normalize().toString().replace('\\', '/')
    }.getOrDefault(path.replace('\\', '/'))
}

/** Popup/editor action that navigates to mapped assembly for one source line. */
internal class MappedAssemblyAction(
    title: String,
    private val sourcePath: String?,
    private val sourceLine: Int?,
    private val metrics: List<MappedProfilerMetric>,
    private val preferred: AssemblyOutputKind? = null
) : AnAction(title) {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        MappedAssemblyNavigator.show(project, sourcePath, sourceLine, metrics, preferred)
    }
}
