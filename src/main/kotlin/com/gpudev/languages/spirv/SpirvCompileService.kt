/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.exec.ToolArtifact
import com.gpudev.toolchain.exec.ToolArtifactKind
import com.gpudev.toolchain.exec.ToolInvocation
import com.gpudev.toolchain.exec.ToolResult
import com.gpudev.toolchain.pipeline.DisassemblyTarget
import com.gpudev.toolchain.pipeline.GpuPipelineDispatch
import com.gpudev.toolchain.settings.NvccBuildPreset
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import java.io.File
import java.nio.file.Files

/** Everything one shader compile produced: the command, the artifact path, and validation. */
internal data class ShaderCompileResult(
    val compiler: ShaderCompiler?,
    val stage: ShaderStage?,
    val command: List<String>,
    val outputPath: String?,
    val result: ToolResult,
    val validation: ToolResult? = null
) {
    val success: Boolean get() = result.success && outputPath != null

    val diagnostics: List<SpirvDiagnostic> get() = SpirvOutputParser.parse(result.combined)

    val validationDiagnostics: List<SpirvDiagnostic>
        get() = validation?.let { SpirvOutputParser.parse(it.combined) }.orEmpty()
}

/** Output of `spirv-dis` for one `.spv` file; [result.stdout] is the disassembly. */
internal data class SpirvDisassemblyResult(
    val command: List<String>,
    val result: ToolResult
) {
    val text: String? get() = result.stdout.takeIf { result.success && it.isNotBlank() }
}

/**
 * Compiles a shader to SPIR-V and disassembles `.spv` files through the active toolchain profile.
 *
 * The active profile's execution path is used (`GpuToolchain.execute`), so LOCAL,
 * CLION_SSH_DEFAULT and PLUGIN_SSH_SHARED_FS behave like every other GPU action. For a shared
 * filesystem the artifact is written directly into the mapped tree and is never downloaded.
 */
internal object SpirvCompileService {

    private val LOG = Logger.getInstance(SpirvCompileService::class.java)

    const val COMPILE_ACTION_ID = "compile-shader"
    const val DISASSEMBLE_ACTION_ID = "disassemble-spirv"

    fun compile(project: Project, sourcePath: String): ShaderCompileResult {
        val source = File(sourcePath)
        val sourceText = runCatching { source.readText() }.getOrDefault("")
        val stage = ShaderFiles.stage(sourcePath, sourceText)
            ?: return failure(
                "Cannot infer the shader stage for ${source.name}. Use a .vert/.frag/.comp/.geom/" +
                    ".tesc/.tese extension, name the file <name>.frag.glsl, or add " +
                    "#pragma shader_stage(fragment)."
            )
        val compiler = ShaderCompilerSelector.select(
            GpuToolchain.glslc(project),
            GpuToolchain.glslangValidator(project)
        ) ?: return failure(
            "No shader compiler found for profile '${GpuToolchain.activeProfile(project).name}'. " +
                "Install glslc or glslangValidator, or set its path in Settings | Tools | GPU Dev Accelerator."
        )

        val output = SpirvOutput.fileFor(source)
        runCatching { Files.createDirectories(output.parentFile.toPath()) }
            .onFailure { LOG.warn("Could not create SPIR-V output directory ${output.parentFile}", it) }
        val outputDirectory = output.parentFile.absolutePath
        val command = SpirvCommandBuilder.compile(
            compiler,
            sourcePath,
            output.absolutePath,
            stage,
            optionsFor(project, source)
        )
        val invocation = compileInvocation(project, source, output, command, outputDirectory)
        val result = GpuToolchain.execute(project, invocation, COMPILE_ACTION_ID)
        logFailure(sourcePath, result)
        return ShaderCompileResult(
            compiler,
            stage,
            command,
            output.absolutePath,
            result,
            if (result.success) validate(project, output, source) else null
        )
    }

    fun disassemble(project: Project, spvPath: String): SpirvDisassemblyResult =
        disassemble(project, spvPath, DisassemblyTarget.SPIRV_ASM)

    fun disassemble(project: Project, spvPath: String, target: DisassemblyTarget): SpirvDisassemblyResult {
        if (!GpuPipelineDispatch.canDisassembleExtension(File(spvPath).extension)) {
            return SpirvDisassemblyResult(
                emptyList(),
                ToolResult(-1, "", "No disassembly target for ${File(spvPath).name}", false)
            )
        }
        return when (target) {
            DisassemblyTarget.SPIRV_ASM -> disassembleSpirv(project, spvPath)
            DisassemblyTarget.VULKAN_ISA, DisassemblyTarget.AMD_ISA, DisassemblyTarget.NV_SHADER_ISA ->
                SpirvDisassemblyResult(
                    emptyList(),
                    ToolResult(-1, "", "${target.label} disassembly is not implemented yet", false)
                )
            DisassemblyTarget.PTX, DisassemblyTarget.SASS ->
                SpirvDisassemblyResult(
                    emptyList(),
                    ToolResult(-1, "", "${target.label} is produced from CUDA sources, not from SPIR-V binaries", false)
                )
        }
    }

    private fun disassembleSpirv(project: Project, spvPath: String): SpirvDisassemblyResult {
        val spirvDis = GpuToolchain.spirvDis(project)
            ?: return SpirvDisassemblyResult(
                emptyList(),
                ToolResult(-1, "", "spirv-dis was not found for the active toolchain profile", false)
            )
        val command = SpirvCommandBuilder.disassemble(spirvDis, spvPath)
        val invocation = ToolInvocation(
            command,
            File(spvPath).parentFile,
            listOf(ToolArtifact(File(spvPath), ToolArtifactKind.INPUT))
        )
        val result = GpuToolchain.execute(project, invocation, DISASSEMBLE_ACTION_ID)
        if (!result.success) {
            LOG.warn("spirv-dis failed for $spvPath: exit=${result.exitCode}, timedOut=${result.timedOut}")
        }
        return SpirvDisassemblyResult(command, result)
    }

    /**
     * For a remote backend the output directory may not exist on the host, so a leading
     * `mkdir -p <mapped dir>` runs under the same transport. Its path is a declared artifact, so
     * the shared-FS mapping rewrites it exactly like the compiler's `-o` argument.
     */
    private fun compileInvocation(
        project: Project,
        source: File,
        output: File,
        command: List<String>,
        outputDirectory: String
    ): ToolInvocation {
        val includeDirectories = includeDirectories(project, source)
        val artifacts = buildList {
            add(ToolArtifact(source, ToolArtifactKind.INPUT))
            add(ToolArtifact(output, ToolArtifactKind.OUTPUT))
            add(ToolArtifact(File(outputDirectory), ToolArtifactKind.PATH_REFERENCE))
            includeDirectories.forEach { add(ToolArtifact(File(it), ToolArtifactKind.PATH_REFERENCE)) }
        }
        val mkdir = if (GpuToolchain.isRemote(project)) listOf("mkdir", "-p", outputDirectory) else null
        return ToolInvocation(
            command = mkdir ?: command,
            workDir = source.parentFile,
            artifacts = artifacts,
            followUpCommands = if (mkdir != null) listOf(command) else emptyList()
        )
    }

    private fun optionsFor(project: Project, source: File): ShaderCompileOptions {
        val profile = GpuToolchain.activeProfile(project)
        return ShaderCompileOptions(
            includeDirectories = includeDirectories(project, source),
            optimize = profile.buildPreset != NvccBuildPreset.DEBUG,
            debug = profile.buildPreset == NvccBuildPreset.DEBUG,
            hlsl = ShaderFiles.isHlsl(source.path)
        )
    }

    private fun includeDirectories(project: Project, source: File): List<String> =
        listOfNotNull(source.parentFile?.absolutePath, project.basePath)
            .filter { it.isNotBlank() }
            .distinct()

    /** Runs `spirv-val` after a successful compile; a validation failure never hides the artifact. */
    private fun validate(project: Project, output: File, source: File): ToolResult? {
        if (!output.exists()) return null
        val spirvVal = GpuToolchain.spirvVal(project) ?: return null
        val invocation = ToolInvocation(
            listOf(spirvVal, output.absolutePath),
            source.parentFile,
            listOf(ToolArtifact(output, ToolArtifactKind.INPUT))
        )
        return GpuToolchain.execute(project, invocation, COMPILE_ACTION_ID)
    }

    private fun failure(message: String): ShaderCompileResult = ShaderCompileResult(
        null,
        null,
        emptyList(),
        null,
        ToolResult(-1, "", message, false)
    )

    private fun logFailure(sourcePath: String, result: ToolResult) {
        if (!result.success) {
            LOG.warn(
                "SPIR-V compile failed for $sourcePath: exit=${result.exitCode}, " +
                    "timedOut=${result.timedOut}: ${result.combined.take(500)}"
            )
        }
    }
}
