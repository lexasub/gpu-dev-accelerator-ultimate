package com.gpudev.profiler.ui

import com.gpudev.languages.cuda.ptx.AssemblyComparisonRequest
import com.gpudev.languages.cuda.ptx.PtxFileType
import com.gpudev.languages.cuda.sass.SassFileType
import com.gpudev.profiler.core.MappedProfilerMetric
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorFactoryEvent
import com.intellij.openapi.editor.event.EditorFactoryListener
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.MarkupModel
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.ui.JBColor
import java.awt.Color
import java.awt.Font
import java.nio.file.Path
import javax.swing.Icon
import com.gpudev.profiler.nav.MappedAssemblyAction

/**
 * Central lifecycle owner for profiler source annotations.
 * Rebuilds/clears gutter markers when mapped NCU metrics change, editors open, or project closes.
 */
@Service(Service.Level.PROJECT)
class ProfilerSourceAnnotationService(private val project: Project) : Disposable {
    private val highlighters = mutableMapOf<Editor, MutableList<RangeHighlighter>>()
    private val listener: () -> Unit = { rebuildAllOpenEditors() }

    init {
        val ui = ProfilerUiService.getInstance(project)
        ui.addListener(listener)
        EditorFactory.getInstance().addEditorFactoryListener(object : EditorFactoryListener {
            override fun editorCreated(event: EditorFactoryEvent) {
                val editor = event.editor
                if (editor.project != project) return
                ApplicationManager.getApplication().invokeLater {
                    if (!project.isDisposed) rebuildEditor(editor)
                }
            }

            override fun editorReleased(event: EditorFactoryEvent) {
                clearEditor(event.editor)
            }
        }, this)
        Disposer.register(project, this)
    }

    fun clear() {
        ProfilerUiService.getInstance(project).clearNcu()
    }

    fun rebuildAllOpenEditors() {
        if (project.isDisposed) return
        val run = Runnable {
            if (project.isDisposed) return@Runnable
            EditorFactory.getInstance().allEditors.forEach { editor ->
                if (editor.project == project) rebuildEditor(editor)
            }
        }
        val app = ApplicationManager.getApplication()
        if (app.isDispatchThread) run.run() else app.invokeLater(run)
    }

    private fun rebuildEditor(editor: Editor) {
        clearEditor(editor)
        val ui = ProfilerUiService.getInstance(project)
        val metrics = ui.currentMappedNcuMetrics()
        if (metrics.isEmpty()) return
        val mappedSourcePath = ui.currentMappedNcuSourcePath()
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return
        val editorPath = file.path
        val created = mutableListOf<RangeHighlighter>()
        val markup = editor.markupModel

        when (file.fileType) {
            is PtxFileType -> {
                val byLine = metrics.flatMap { m -> m.ptxOutputLines.map { it to m } }
                    .groupBy({ it.first }, { it.second })
                    .toSortedMap()
                byLine.forEach { (lineNumber, lineMetrics) ->
                    addOutputLineMarker(editor, markup, created, lineNumber, lineMetrics.distinct(), "PTX", mappedSourcePath)
                }
            }
            is SassFileType -> {
                val byLine = metrics.flatMap { m -> m.sassOutputLines.map { it to m } }
                    .groupBy({ it.first }, { it.second })
                    .toSortedMap()
                byLine.forEach { (lineNumber, lineMetrics) ->
                    addOutputLineMarker(editor, markup, created, lineNumber, lineMetrics.distinct(), "SASS", mappedSourcePath)
                }
            }
            else -> {
                val sourcePath = mappedSourcePath ?: return
                if (!samePath(editorPath, sourcePath)) return
                val byLine = metrics.filter { it.sourceLine != null && it.sourceLine > 0 }
                    .groupBy { it.sourceLine!! }
                    .toSortedMap()
                byLine.forEach { (lineNumber, lineMetrics) ->
                    val line = lineNumber - 1
                    if (line !in 0 until editor.document.lineCount) return@forEach
                    val start = editor.document.getLineStartOffset(line)
                    val end = editor.document.getLineEndOffset(line)
                    val highlighter = markup.addRangeHighlighter(
                        start,
                        end,
                        HighlighterLayer.WARNING - 1,
                        lineAttributes(),
                        HighlighterTargetArea.LINES_IN_RANGE
                    )
                    highlighter.gutterIconRenderer = MetricGutterIconRenderer(lineNumber, lineMetrics, null, editorPath)
                    highlighter.errorStripeTooltip = tooltipText(lineMetrics)
                    created.add(highlighter)
                }
            }
        }
        if (created.isNotEmpty()) highlighters[editor] = created
    }

    private fun addOutputLineMarker(
        editor: Editor,
        markup: MarkupModel,
        created: MutableList<RangeHighlighter>,
        lineNumber: Int,
        lineMetrics: List<MappedProfilerMetric>,
        kind: String,
        sourcePath: String?
    ) {
        val line = lineNumber - 1
        if (line !in 0 until editor.document.lineCount) return
        val start = editor.document.getLineStartOffset(line)
        val end = editor.document.getLineEndOffset(line)
        val highlighter = markup.addRangeHighlighter(
            start,
            end,
            HighlighterLayer.WARNING - 1,
            lineAttributes(),
            HighlighterTargetArea.LINES_IN_RANGE
        )
        highlighter.gutterIconRenderer = MetricGutterIconRenderer(lineNumber, lineMetrics, kind, sourcePath)
        highlighter.errorStripeTooltip = tooltipText(lineMetrics)
        created.add(highlighter)
    }

    private fun lineAttributes() = TextAttributes(
        null,
        JBColor(Color(0xFFF8E1), Color(0x3A3522)),
        null,
        null,
        Font.PLAIN
    )

    private fun tooltipText(metrics: List<MappedProfilerMetric>): String = buildString {
        append("<html><b>Profiler metrics (${metrics.size})</b><br/>")
        metrics.forEach { mapped ->
            append(escape(mapped.metric.kernelName ?: "Kernel"))
            append(" · ")
            append(escape(mapped.metric.metricName))
            append(": ")
            append(escape(mapped.metric.value.toString()))
            append(' ')
            append(escape(mapped.metric.unit))
            if (mapped.sassOutputLines.isNotEmpty()) {
                append("<br/>&nbsp;&nbsp;SASS lines: ")
                append(escape(mapped.sassOutputLines.joinToString(", ")))
            }
            if (mapped.ptxOutputLines.isNotEmpty()) {
                append("<br/>&nbsp;&nbsp;PTX lines: ")
                append(escape(mapped.ptxOutputLines.joinToString(", ")))
            }
            append("<br/>")
        }
        append("</html>")
    }

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    private fun editorPath(editor: Editor): String? {
        val file = FileDocumentManager.getInstance().getFile(editor.document) ?: return null
        return file.path
    }

    private fun samePath(editorPath: String, sourcePath: String): Boolean {
        val a = normalizePath(editorPath)
        val b = normalizePath(sourcePath)
        return a == b || a.endsWith(b) || b.endsWith(a)
    }

    private fun normalizePath(path: String): String = runCatching {
        Path.of(path).normalize().toString().replace('\\', '/')
    }.getOrDefault(path.replace('\\', '/'))

    private fun clearEditor(editor: Editor) {
        highlighters.remove(editor)?.forEach { highlighter ->
            if (highlighter.isValid) editor.markupModel.removeHighlighter(highlighter)
        }
    }

    private fun clearAll() {
        highlighters.keys.toList().forEach(::clearEditor)
    }

    override fun dispose() {
        ProfilerUiService.getInstance(project).removeListener(listener)
        clearAll()
    }

    companion object {
        fun getInstance(project: Project): ProfilerSourceAnnotationService =
            project.getService(ProfilerSourceAnnotationService::class.java)
    }

    private inner class MetricGutterIconRenderer(
        private val line: Int,
        private val metrics: List<MappedProfilerMetric>,
        private val outputKind: String? = null,
        private val sourcePath: String? = null
    ) : GutterIconRenderer() {
        override fun getIcon(): Icon = AllIcons.Actions.Profile
        override fun getTooltipText(): String = tooltipText(metrics)
        override fun isNavigateAction(): Boolean = true

        override fun getPopupMenuActions(): ActionGroup {
            val group = DefaultActionGroup()
            val sourceLine = if (outputKind == null) line else metrics.firstNotNullOfOrNull { it.sourceLine }
            if (metrics.any { it.sassOutputLines.isNotEmpty() }) {
                group.add(
                    MappedAssemblyAction(
                        "Show Mapped SASS for This Line",
                        sourcePath,
                        sourceLine,
                        metrics,
                        com.gpudev.languages.cuda.ptx.AssemblyOutputKind.SASS
                    )
                )
            }
            if (metrics.any { it.ptxOutputLines.isNotEmpty() }) {
                group.add(
                    MappedAssemblyAction(
                        "Show Mapped PTX for This Line",
                        sourcePath,
                        sourceLine,
                        metrics,
                        com.gpudev.languages.cuda.ptx.AssemblyOutputKind.PTX
                    )
                )
            }
            if (sourceLine != null) {
                group.add(MappedAssemblyAction("Show Assembly Comparison for This Line", sourcePath, sourceLine, metrics))
            }
            return group
        }

        override fun getClickAction(): AnAction =
            object : AnAction("Show Profiler Metrics") {
                override fun actionPerformed(e: AnActionEvent) {
                    val details = buildString {
                        append(if (outputKind == null) "Source line $line: " else "$outputKind line $line: ")
                        append(summary(metrics))
                        append("\n")
                        metrics.forEach { mapped ->
                            append(" - ")
                            append(mapped.metric.kernelName ?: "Kernel")
                            append(" · ")
                            append(mapped.metric.metricName)
                            append(": ")
                            append(mapped.metric.value)
                            append(' ')
                            append(mapped.metric.unit)
                            if (mapped.sourceLine != null) append(" [source ${mapped.sourceLine}]")
                            if (mapped.sassOutputLines.isNotEmpty()) append(" [SASS ${mapped.sassOutputLines.joinToString(",")}]")
                            if (mapped.ptxOutputLines.isNotEmpty()) append(" [PTX ${mapped.ptxOutputLines.joinToString(",")}]")
                            append('\n')
                        }
                    }
                    val ui = ProfilerUiService.getInstance(project)
                    ui.showMessage(details.trim())
                    metrics.firstOrNull()?.let { ui.showMappedMetric(it) }
                    navigateFromMetric(metrics.firstOrNull())
                }
            }

        private fun navigateFromMetric(metric: MappedProfilerMetric?) {
            metric ?: return
            when (outputKind) {
                "SASS" -> AssemblyComparisonRequest.navigateToMetric(project, metric.sourceLine, line, null)
                "PTX" -> AssemblyComparisonRequest.navigateToMetric(project, metric.sourceLine, null, line)
                else -> AssemblyComparisonRequest.navigateToMetric(
                    project,
                    metric.sourceLine,
                    metric.sassOutputLines.firstOrNull(),
                    metric.ptxOutputLines.firstOrNull()
                )
            }
        }

        override fun equals(other: Any?): Boolean =
            other is MetricGutterIconRenderer && other.line == line && other.metrics == metrics &&
                other.outputKind == outputKind && other.sourcePath == sourcePath

        override fun hashCode(): Int =
            31 * (31 * (31 * line + metrics.hashCode()) + (outputKind?.hashCode() ?: 0)) + (sourcePath?.hashCode() ?: 0)
    }

    private fun summary(metrics: List<MappedProfilerMetric>): String {
        val head = metrics.take(2).joinToString("; ") {
            "${compactName(it.metric.metricName)}=${compactValue(it.metric.value, it.metric.unit)}"
        }
        val more = (metrics.size - 2).coerceAtLeast(0)
        return if (more > 0) "$head (+$more more)" else head
    }

    private fun compactName(name: String): String = name.substringAfterLast('.', name).take(28)

    private fun compactValue(value: Double, unit: String): String {
        val number = if (value % 1.0 == 0.0) value.toLong().toString() else String.format("%.2f", value)
        return if (unit.isBlank()) number else "$number$unit"
    }
}
