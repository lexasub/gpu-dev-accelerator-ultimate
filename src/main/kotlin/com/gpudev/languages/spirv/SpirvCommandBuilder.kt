/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

import java.io.File

/** Where SPIR-V output lands: a sibling `build/spirv` directory next to the shader. */
internal object SpirvOutput {

    const val DIRECTORY = "build/spirv"

    fun directoryFor(source: File): File = File(source.parentFile, DIRECTORY)

    fun fileFor(source: File): File = File(directoryFor(source), nameFor(source))

    /** `triangle.vert` -> `triangle.spv`; `triangle.frag.glsl` -> `triangle.frag.spv`. */
    fun nameFor(source: File): String {
        val name = source.name
        val base = name.substringBeforeLast('.', name)
        return "$base.spv"
    }
}

/** Compiler flags of one shader compile, kept separate so command construction stays pure. */
internal data class ShaderCompileOptions(
    val includeDirectories: List<String> = emptyList(),
    val optimize: Boolean = true,
    val debug: Boolean = false,
    val hlsl: Boolean = false
)

/**
 * Builds `glslc`/`glslangValidator` and `spirv-dis` command lines.
 *
 * glslc is preferred: it selects the stage with `-fshader-stage=`, reads HLSL with `-x hlsl`, and
 * writes the artifact with `-o`. glslangValidator uses `-S <stage>`, `-D` for HLSL and `-o`.
 */
internal object SpirvCommandBuilder {

    fun compileGlslc(
        compilerPath: String,
        sourcePath: String,
        outputPath: String,
        stage: ShaderStage,
        options: ShaderCompileOptions
    ): List<String> = buildList {
        add(compilerPath)
        add("-fshader-stage=${stage.glslcName}")
        if (options.hlsl) addAll(listOf("-x", "hlsl"))
        addAll(listOf("-o", outputPath))
        options.includeDirectories.forEach { add("-I$it") }
        if (options.optimize) add("-O")
        if (options.debug) add("-g")
        add(sourcePath)
    }

    fun compileGlslang(
        compilerPath: String,
        sourcePath: String,
        outputPath: String,
        stage: ShaderStage,
        options: ShaderCompileOptions
    ): List<String> = buildList {
        add(compilerPath)
        add("-V")
        addAll(listOf("-S", stage.glslangName))
        if (options.hlsl) add("-D")
        addAll(listOf("-o", outputPath))
        options.includeDirectories.forEach { add("-I$it") }
        if (options.optimize) add("-Os")
        if (options.debug) add("-g")
        add(sourcePath)
    }

    fun compile(
        compiler: ShaderCompiler,
        sourcePath: String,
        outputPath: String,
        stage: ShaderStage,
        options: ShaderCompileOptions
    ): List<String> = when (compiler.kind) {
        ShaderCompilerKind.GLSLC ->
            compileGlslc(compiler.path, sourcePath, outputPath, stage, options)
        ShaderCompilerKind.GLSLANG_VALIDATOR ->
            compileGlslang(compiler.path, sourcePath, outputPath, stage, options)
    }

    fun disassemble(spirvDisPath: String, spvPath: String): List<String> =
        listOf(spirvDisPath, spvPath)
}

internal enum class ShaderCompilerKind(val label: String) {
    GLSLC("glslc"),
    GLSLANG_VALIDATOR("glslangValidator")
}

internal data class ShaderCompiler(val kind: ShaderCompilerKind, val path: String)

/** Chooses the shader compiler from what the active profile's machine actually resolved. */
internal object ShaderCompilerSelector {
    fun select(glslc: String?, glslangValidator: String?): ShaderCompiler? = when {
        glslc != null -> ShaderCompiler(ShaderCompilerKind.GLSLC, glslc)
        glslangValidator != null -> ShaderCompiler(ShaderCompilerKind.GLSLANG_VALIDATOR, glslangValidator)
        else -> null
    }
}
