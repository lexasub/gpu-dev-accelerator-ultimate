package com.gpudev.languages.cuda.ptx

import com.gpudev.gpu.analysis.PtxasResourceUsage
import com.gpudev.languages.cuda.sass.SassFileType
import com.gpudev.languages.cuda.sass.SassGenerationResult
import com.gpudev.languages.cuda.sass.SassGenerationService
import com.gpudev.ui.console.GpuConsoleService
import com.gpudev.toolchain.GpuToolchain
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project

/**
 * Shared "generate assembly and open the comparison" flow.
 *
 * Used by the Show Assembly action and by profiler gutter navigation when no
 * comparison window is open yet. Kept in one place so both entry points produce
 * identical SASS/PTX fallback behaviour instead of duplicating the generation
 * wiring.
 */
internal object AssemblyShowFlow {
    fun open(
        project: Project,
        sourcePath: String,
        sourceName: String,
        sourceText: String,
        navigation: AssemblyNavigation? = null
    ) {
        FileDocumentManager.getInstance().saveAllDocuments()
        GpuConsoleService.getInstance(project)
            .print("Generating SASS for $sourceName", "Starting nvcc -cubin and nvdisasm… (see Progress for status)")

        GpuToolchain.inBackground(project, "Generating SASS for $sourceName", { _ ->
            SassGenerationService.generate(project, sourcePath)
        }, { sass ->
            reportPtxas(project, sass)
            if (sass.success && sass.sassText != null) {
                showComparison(
                    project,
                    sourcePath,
                    AssemblyComparisonData(
                        sourcePath,
                        sourceName,
                        sourceText,
                        AssemblyPaneData(
                            AssemblyOutputKind.SASS,
                            sass.sassText,
                            SassFileType.INSTANCE,
                            sass.references,
                            "SASS · ${sass.architecture}"
                        ),
                        navigation = navigation
                    )
                )
            } else {
                val message = sass.result.combined.ifBlank { "Could not produce SASS with the active toolkit" }
                GpuConsoleService.getInstance(project).print("SASS unavailable", message, error = true)
                showPtxFallback(
                    project,
                    SourceDocument(sourcePath, sourceName, sourceText),
                    message,
                    navigation
                )
            }
        })
    }

    /** The CUDA source a comparison is generated from: path, display name and already-read text. */
    private data class SourceDocument(val path: String, val name: String, val text: String)

    /**
     * Echoes the `ptxas` resource report of the cubin compile, exactly like the compile action:
     * same header, same one-line-per-kernel formatting. Runs on the EDT (the generation itself
     * already stored the facts in [com.gpudev.gpu.analysis.PtxasUsageCache]).
     */
    private fun reportPtxas(project: Project, sass: SassGenerationResult) {
        if (sass.ptxasUsages.isEmpty()) return
        GpuConsoleService.getInstance(project)
            .print("ptxas resource usage", PtxasResourceUsage.summary(sass.ptxasUsages))
    }

    private fun showPtxFallback(
        project: Project,
        source: SourceDocument,
        sassFailure: String,
        navigation: AssemblyNavigation?
    ) {
        GpuToolchain.inBackground(project, "Generating PTX for ${source.name}", { _ ->
            PtxGenerationService.generate(project, source.path)
        }, { ptx ->
            if (ptx?.ptxText == null || !ptx.result.success) {
                val message = ptx?.result?.combined?.ifBlank { "nvcc -ptx failed" } ?: "nvcc was not found"
                GpuConsoleService.getInstance(project).print("PTX fallback failed", message, error = true)
                return@inBackground
            }
            val pane = AssemblyPaneData(
                AssemblyOutputKind.PTX,
                ptx.ptxText,
                PtxFileType.INSTANCE,
                PtxGenerationService.sourceMappings(project, source.path, ptx.ptxText)
            )
            showComparison(
                project,
                source.path,
                AssemblyComparisonData(
                    source.path,
                    source.name,
                    source.text,
                    pane,
                    "SASS unavailable: $sassFailure",
                    navigation
                )
            )
        })
    }

    private fun showComparison(
        project: Project,
        sourcePath: String,
        comparison: AssemblyComparisonData
    ) {
        AssemblyComparisonRequest.show(project, comparison, outputLoader(project, sourcePath))
    }

    fun outputLoader(project: Project, sourcePath: String): AssemblyOutputLoader =
        AssemblyOutputLoader { kind, onComplete ->
            when (kind) {
                AssemblyOutputKind.PTX -> GpuToolchain.inBackground(
                    project,
                    "Generating PTX for ${sourcePath.substringAfterLast('/')}",
                    { _ -> PtxGenerationService.generate(project, sourcePath) },
                    { ptx ->
                        if (ptx?.ptxText != null && ptx.result.success) {
                            onComplete(
                                AssemblyOutputLoadResult.Success(
                                    AssemblyPaneData(
                                        AssemblyOutputKind.PTX,
                                        ptx.ptxText,
                                        PtxFileType.INSTANCE,
                                        PtxGenerationService.sourceMappings(project, sourcePath, ptx.ptxText)
                                    )
                                )
                            )
                        } else {
                            onComplete(
                                AssemblyOutputLoadResult.Failure(
                                    ptx?.result?.combined?.ifBlank { "nvcc -ptx failed" } ?: "nvcc was not found"
                                )
                            )
                        }
                    }
                )
                AssemblyOutputKind.SASS -> GpuToolchain.inBackground(
                    project,
                    "Generating SASS for ${sourcePath.substringAfterLast('/')}",
                    { _ -> SassGenerationService.generate(project, sourcePath) },
                    { sass ->
                        reportPtxas(project, sass)
                        if (sass.success && sass.sassText != null) {
                            onComplete(
                                AssemblyOutputLoadResult.Success(
                                    AssemblyPaneData(
                                        AssemblyOutputKind.SASS,
                                        sass.sassText,
                                        SassFileType.INSTANCE,
                                        sass.references,
                                        "SASS · ${sass.architecture}"
                                    )
                                )
                            )
                        } else {
                            onComplete(
                                AssemblyOutputLoadResult.Failure(
                                    sass.result.combined.ifBlank { "Could not produce SASS with the active toolkit" }
                                )
                            )
                        }
                    }
                )
            }
        }
}
