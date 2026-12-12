/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class SpirvCommandBuilderTest {

    @Test
    fun `stage comes from every shader extension`() {
        assertEquals(ShaderStage.VERTEX, ShaderFiles.stage("/s/a.vert"))
        assertEquals(ShaderStage.FRAGMENT, ShaderFiles.stage("/s/a.frag"))
        assertEquals(ShaderStage.COMPUTE, ShaderFiles.stage("/s/a.comp"))
        assertEquals(ShaderStage.GEOMETRY, ShaderFiles.stage("/s/a.geom"))
        assertEquals(ShaderStage.TESS_CONTROL, ShaderFiles.stage("/s/a.tesc"))
        assertEquals(ShaderStage.TESS_EVALUATION, ShaderFiles.stage("/s/a.tese"))
    }

    @Test
    fun `glsl and hlsl infer the stage from the name or a pragma`() {
        assertEquals(ShaderStage.FRAGMENT, ShaderFiles.stage("/s/triangle.frag.glsl"))
        assertEquals(ShaderStage.COMPUTE, ShaderFiles.stage("/s/reduce.comp.hlsl"))
        assertEquals(
            ShaderStage.VERTEX,
            ShaderFiles.stage("/s/triangle.glsl", "#version 450\n#pragma shader_stage(vertex)\nvoid main() {}")
        )
        assertEquals(
            ShaderStage.FRAGMENT,
            ShaderFiles.stage("/s/triangle.hlsl", "// shader\n#pragma shader_stage(fragment)\n")
        )
        assertNull(ShaderFiles.stage("/s/triangle.glsl", "void main() {}"))
        assertFalse(ShaderFiles.isShader("/s/triangle.cu"))
    }

    @Test
    fun `glslc command carries the stage, output, include dirs, optimization and flags`() {
        val command = SpirvCommandBuilder.compileGlslc(
            "/usr/bin/glslc",
            "/src/tri.frag",
            "/src/build/spirv/tri.spv",
            ShaderStage.FRAGMENT,
            ShaderCompileOptions(
                includeDirectories = listOf("/src", "/src/include"),
                optimize = true,
                debug = false
            )
        )

        assertEquals(
            listOf(
                "/usr/bin/glslc",
                "-fshader-stage=fragment",
                "-o",
                "/src/build/spirv/tri.spv",
                "-I/src",
                "-I/src/include",
                "-O",
                "/src/tri.frag"
            ),
            command
        )
    }

    @Test
    fun `debug builds replace optimization and HLSL adds the glslc language switch`() {
        val command = SpirvCommandBuilder.compileGlslc(
            "glslc",
            "/src/tri.hlsl",
            "/src/build/spirv/tri.spv",
            ShaderStage.VERTEX,
            ShaderCompileOptions(optimize = false, debug = true, hlsl = true)
        )

        assertTrue(command.containsAll(listOf("-x", "hlsl", "-g")))
        assertFalse(command.contains("-O"))
    }

    @Test
    fun `glslang uses its own stage names and optimization switch`() {
        val command = SpirvCommandBuilder.compileGlslang(
            "/usr/bin/glslangValidator",
            "/src/tri.tesc",
            "/src/build/spirv/tri.spv",
            ShaderStage.TESS_CONTROL,
            ShaderCompileOptions(includeDirectories = listOf("/src"), optimize = true)
        )

        assertEquals(
            listOf(
                "/usr/bin/glslangValidator",
                "-V",
                "-S",
                "tesc",
                "-o",
                "/src/build/spirv/tri.spv",
                "-I/src",
                "-Os",
                "/src/tri.tesc"
            ),
            command
        )
    }

    @Test
    fun `compiler selection prefers glslc and falls back to glslangValidator`() {
        assertEquals(
            ShaderCompilerKind.GLSLC,
            ShaderCompilerSelector.select("/usr/bin/glslc", "/usr/bin/glslangValidator")!!.kind
        )
        assertEquals(
            ShaderCompilerKind.GLSLANG_VALIDATOR,
            ShaderCompilerSelector.select(null, "/usr/bin/glslangValidator")!!.kind
        )
        assertNull(ShaderCompilerSelector.select(null, null))
    }

    @Test
    fun `SPIR-V output lands in a sibling build-spirv directory`() {
        assertEquals(
            "/src/build/spirv/triangle.spv",
            SpirvOutput.fileFor(File("/src/triangle.vert")).path
        )
        assertEquals("triangle.frag.spv", SpirvOutput.nameFor(File("/src/triangle.frag.glsl")))
        assertEquals("no-extension.spv", SpirvOutput.nameFor(File("/src/no-extension")))
    }

    @Test
    fun `disassembly invokes spirv-dis on the artifact`() {
        assertEquals(
            listOf("/usr/bin/spirv-dis", "/src/build/spirv/triangle.spv"),
            SpirvCommandBuilder.disassemble("/usr/bin/spirv-dis", "/src/build/spirv/triangle.spv")
        )
    }
}
