package com.gpudev.languages.cuda.ptx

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

data class PtxGenerationResult(
    val command: List<String>,
    val result: ToolResult,
    val ptxText: String?
)

/** Generates PTX through the configured local or CLion toolchain and owns the temporary artifact. */
object PtxGenerationService {

    private val LOG = Logger.getInstance(PtxGenerationService::class.java)

    @JvmStatic
    fun generate(project: Project, sourcePath: String): PtxGenerationResult? {
        val profile = GpuToolchain.activeProfile(project)
        val nvcc = GpuToolchain.nvcc(project)
        if (nvcc == null) {
            LOG.warn(
                "nvcc not found for PTX generation " +
                    "(configured='${profile.nvccPath}', arch='${profile.gpuArch}')"
            )
            return null
        }

        val includeRoot = project.basePath ?: File(sourcePath).parentFile.path
        val ptxFile = TemporaryArtifacts.forProject(project, ".ptx")
        val command = NvccCommandBuilder.ptx(
            nvcc,
            sourcePath,
            ptxFile.absolutePath,
            NvccCommandOptions.fromProfile(profile).copy(includeDirectories = listOf(includeRoot))
        )
        val invocation = ToolInvocation(
            command,
            File(sourcePath).parentFile,
            listOf(
                ToolArtifact(File(sourcePath), ToolArtifactKind.INPUT),
                ToolArtifact(ptxFile, ToolArtifactKind.TEMPORARY_OUTPUT),
                ToolArtifact(File(includeRoot), ToolArtifactKind.PATH_REFERENCE)
            )
        )
        return try {
            val result = GpuToolchain.execute(project, invocation)
            // `-ptx` never runs ptxas, so this normally finds nothing; it keeps the capture in
            // one place should the profile's extra flags ever request a report.
            PtxasUsageCapture.record(project, sourcePath, profile.gpuArch, result)
            val ptx = runCatching {
                ptxFile.takeIf { result.success && it.exists() }?.readText()?.takeIf { it.isNotBlank() }
            }.onFailure { error ->
                LOG.warn("Could not read generated PTX artifact at ${ptxFile.path}", error)
            }.getOrNull()
            val reportedResult = if (result.success && ptx == null) {
                val note = "nvcc succeeded but the PTX artifact was missing or unreadable"
                result.copy(
                    exitCode = -1,
                    stderr = if (result.stderr.isBlank()) note else result.stderr.trimEnd() + "\n" + note
                )
            } else {
                result
            }
            if (!reportedResult.success) {
                LOG.warn(
                    "nvcc -ptx failed for $sourcePath: exit=${reportedResult.exitCode}, " +
                        "timedOut=${reportedResult.timedOut}: ${reportedResult.combined.take(500)}"
                )
            }
            PtxGenerationResult(command, reportedResult, ptx)
        } finally {
            runCatching { Files.deleteIfExists(ptxFile.toPath()) }
        }
    }

    @JvmStatic
    fun sourceMappings(project: Project, sourcePath: String, ptxText: String): List<PtxLineReference> =
        PtxSourceMap.parse(ptxText).forSourceFile(sourcePath) { remotePath ->
            GpuToolchain.localPath(project, remotePath)
        }
}
