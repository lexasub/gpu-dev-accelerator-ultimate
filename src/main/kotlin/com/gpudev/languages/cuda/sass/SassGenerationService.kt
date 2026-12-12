package com.gpudev.languages.cuda.sass

import com.gpudev.gpu.analysis.PtxasResourceUsage
import com.gpudev.languages.cuda.ptx.SourceLineReference
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.TemporaryArtifacts
import com.gpudev.toolchain.nvcc.NvccCommandBuilder
import com.gpudev.toolchain.nvcc.NvccCommandOptions
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.PtxasUsageCapture
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import java.io.File
import java.nio.file.Files

data class SassGenerationResult(
    val compileCommand: List<String>,
    val disassembleCommand: List<String>,
    val result: ToolResult,
    val sassText: String?,
    val references: List<SourceLineReference>,
    val architecture: String,
    /**
     * `ptxas` facts the cubin compile reported (`-Xptxas=-v`). They are already stored in the
     * project cache; they are repeated here so the caller can echo them on the EDT.
     */
    val ptxasUsages: List<PtxasResourceUsage.KernelUsage> = emptyList()
) {
    val success: Boolean get() = result.success && sassText != null
}

/** Compiles one cubin and disassembles it through the same local or remote toolchain. */
object SassGenerationService {
    private val LOG = Logger.getInstance(SassGenerationService::class.java)

    fun generate(project: Project, sourcePath: String): SassGenerationResult {
        val profile = GpuToolchain.activeProfile(project)
        val nvcc = GpuToolchain.nvcc(project) ?: return failure("nvcc", profile.gpuArch)
        val nvdisasm = GpuToolchain.nvdisasm(project) ?: return failure("nvdisasm", profile.gpuArch)
        val tools = SassTools(
            nvcc,
            nvdisasm,
            NvccCommandOptions.fromProfile(profile),
            profile.gpuArch.ifBlank { "toolchain default" },
            profile.gpuArch
        )
        val cubinFile = TemporaryArtifacts.forProject(project, ".cubin")
        return try {
            generateWithTools(project, sourcePath, cubinFile, tools)
        } finally {
            runCatching { Files.deleteIfExists(cubinFile.toPath()) }
        }
    }

    private fun generateWithTools(
        project: Project,
        sourcePath: String,
        cubinFile: File,
        tools: SassTools
    ): SassGenerationResult {
        val includeRoot = project.basePath ?: File(sourcePath).parentFile.path
        val options = tools.options.copy(includeDirectories = listOf(includeRoot))
        val compileCommand = NvccCommandBuilder.cubin(tools.nvcc, sourcePath, cubinFile.absolutePath, options)
        val disassembleCommand = listOf(tools.nvdisasm, "--print-line-info", cubinFile.absolutePath)
        val invocation = ToolInvocation(
            command = compileCommand,
            workDir = File(sourcePath).parentFile,
            artifacts = listOf(
                ToolArtifact(File(sourcePath), ToolArtifactKind.INPUT),
                ToolArtifact(cubinFile, ToolArtifactKind.INTERMEDIATE_OUTPUT),
                ToolArtifact(File(includeRoot), ToolArtifactKind.PATH_REFERENCE)
            ),
            followUpCommands = listOf(disassembleCommand)
        )
        val result = GpuToolchain.execute(project, invocation)
        // The cubin compile printed the ptxas report; nvdisasm overwrote the last-step output,
        // so the facts have to come from the per-step list. They are stored even when the
        // disassembly step failed: the compiler's numbers are still real measurements.
        val ptxasUsages = PtxasUsageCapture.record(project, sourcePath, tools.arch, result)
        val sass = result.stdout.takeIf { result.success && it.isNotBlank() }
        val reportedResult = reportEmptyOutput(result, sass)
        logFailure(sourcePath, reportedResult)
        val references = sass?.let { disassembly ->
            SassSourceMap.forSourceFile(
                SassSourceMap.parse(disassembly),
                sourcePath
            ) { remotePath -> GpuToolchain.localPath(project, remotePath) }
        }.orEmpty()
        return SassGenerationResult(
            compileCommand,
            disassembleCommand,
            reportedResult,
            sass,
            references,
            tools.architecture,
            ptxasUsages
        )
    }

    private fun reportEmptyOutput(result: ToolResult, sass: String?): ToolResult =
        if (result.success && sass == null) {
            val note = "nvdisasm succeeded but returned no SASS output"
            result.copy(
                exitCode = -1,
                stderr = if (result.stderr.isBlank()) note else result.stderr.trimEnd() + "\n" + note
            )
        } else {
            result
        }

    private fun logFailure(sourcePath: String, result: ToolResult) {
        if (!result.success) {
            LOG.warn(
                "SASS generation failed for $sourcePath: exit=${result.exitCode}, " +
                    "timedOut=${result.timedOut}: ${result.combined.take(500)}"
            )
        }
    }

    private fun failure(tool: String, architecture: String) = SassGenerationResult(
        emptyList(),
        emptyList(),
        ToolResult(-1, "", "$tool was not found for the active toolchain", false),
        null,
        emptyList(),
        architecture.ifBlank { "toolchain default" }
    )

    private data class SassTools(
        val nvcc: String,
        val nvdisasm: String,
        val options: NvccCommandOptions,
        /** Display label: the profile arch, or "toolchain default" when none is configured. */
        val architecture: String,
        /** Raw profile arch, used as the cache key so `sm_86` and `compute_86a` agree. */
        val arch: String
    )
}
