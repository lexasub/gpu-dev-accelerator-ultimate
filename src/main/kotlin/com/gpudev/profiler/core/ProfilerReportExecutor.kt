package com.gpudev.profiler.core

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.TemporaryArtifacts
import com.gpudev.hostkit.remote.ToolArtifact
import com.gpudev.hostkit.remote.ToolArtifactKind
import com.gpudev.hostkit.remote.ToolInvocation
import com.gpudev.hostkit.remote.ToolResult
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.Locale

/** NCU report pages supported by the profiler report importer. */
enum class NcuReportPage(val page: String, val sourceView: String? = null) {
    RAW("raw"),
    SASS_SOURCE("source", "sass"),
    PTX_SOURCE("source", "ptx")
}

class TemporaryProfilerReportFile(val file: File) : Closeable {
    override fun close() {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }
}

sealed interface NsysReportExport {
    data class Success(val output: TemporaryProfilerReportFile) : NsysReportExport
    data class Failure(val result: ToolResult) : NsysReportExport
}

/** Runs import/export commands for reports stored under the project's mapped root. */
object ProfilerReportExecutor {

    @JvmStatic
    fun importNcuPage(
        project: Project,
        report: VirtualFile,
        page: NcuReportPage,
        sourcePath: String? = null
    ): ToolResult {
        val reportFile = mappedReport(project, report)
            ?: return failure("NCU reports must be inside the project mapped to the active toolchain")
        val ncu = GpuToolchain.ncuForReports(project)
            ?: return failure("Nsight Compute (ncu) was not found for the active toolchain")
        if (executableName(ncu) != "ncu") {
            return failure("NCU report import requires Nsight Compute; the configured profiler is not ncu")
        }

        val projectRoot = project.basePath?.let(::File) ?: reportFile.parentFile
        val sourceFile = sourcePath?.let(::File)
        val command = buildList {
            add(ncu)
            add("--import")
            add(reportFile.absolutePath)
            add("--page")
            add(page.page)
            add("--csv")
            page.sourceView?.let { view ->
                add("--import-source")
                add("on")
                add("--print-source")
                add(view)
                add("--source-folders")
                add(projectRoot.absolutePath)
                sourcePath?.let {
                    add("--resolve-source-file")
                    add(it)
                }
            }
        }
        return GpuToolchain.execute(
            project,
            ToolInvocation(
                command,
                reportFile.parentFile,
                buildList {
                    add(ToolArtifact(reportFile, ToolArtifactKind.INPUT))
                    add(ToolArtifact(projectRoot, ToolArtifactKind.PATH_REFERENCE))
                    sourceFile?.let { add(ToolArtifact(it, ToolArtifactKind.PATH_REFERENCE)) }
                }
            )
        )
    }

    @JvmStatic
    fun exportNsysJsonLines(project: Project, report: VirtualFile): NsysReportExport {
        val reportFile = mappedReport(project, report)
            ?: return NsysReportExport.Failure(
                failure("NSYS reports must be inside the project mapped to the active toolchain")
            )
        val nsys = GpuToolchain.nsys(project)
            ?: return NsysReportExport.Failure(failure("Nsight Systems (nsys) was not found for the active toolchain"))
        val projectRoot = project.basePath?.let(::File) ?: reportFile.parentFile
        val output = TemporaryArtifacts.forProject(project, ".jsonl")
        Files.deleteIfExists(output.toPath())
        val command = listOf(
            nsys, "export", "--type", "jsonlines", "--output", output.absolutePath, reportFile.absolutePath
        )
        val result = GpuToolchain.execute(
            project,
            ToolInvocation(
                command,
                reportFile.parentFile,
                listOf(
                    ToolArtifact(reportFile, ToolArtifactKind.INPUT),
                    ToolArtifact(output, ToolArtifactKind.TEMPORARY_OUTPUT),
                    ToolArtifact(projectRoot, ToolArtifactKind.PATH_REFERENCE)
                )
            )
        )
        if (result.success) {
            // Remote export may complete before an NFS client sees the new file/size.
            // Refresh directory listing to nudge NFS attribute caches on shared mounts.
            run {
                repeat(50) {
                    if (output.exists() && output.length() > 0) return@run
                    runCatching { output.parentFile?.listFiles() }
                    runCatching { java.nio.file.Files.list(output.parentFile.toPath()).use { it.count() } }
                    runCatching { Thread.sleep(100) }
                }
            }
        }
        if (result.success && output.exists() && output.length() > 0) {
            return NsysReportExport.Success(TemporaryProfilerReportFile(output))
        }
        runCatching { Files.deleteIfExists(output.toPath()) }
        val message = result.combined.ifBlank { "nsys export did not create a JSON Lines report" }
        return NsysReportExport.Failure(
            result.copy(exitCode = if (result.success) -1 else result.exitCode, stderr = message)
        )
    }

    private fun mappedReport(project: Project, report: VirtualFile): File? {
        val root = project.basePath?.let(::File)?.canonicalFile?.toPath() ?: return null
        val reportPath = runCatching { File(report.path).canonicalFile.toPath() }.getOrNull() ?: return null
        return reportPath.takeIf { it.startsWith(root) }?.toFile()
    }

    private fun executableName(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\').removeSuffix(".exe").lowercase(Locale.ROOT)

    private fun failure(message: String): ToolResult = ToolResult(-1, "", message, false)
}
