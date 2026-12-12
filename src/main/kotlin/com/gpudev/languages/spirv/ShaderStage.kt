/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.languages.spirv

import java.io.File

/** GLSL/HLSL shader stages and their tool-specific spellings. */
internal enum class ShaderStage(val glslcName: String, val glslangName: String) {
    VERTEX("vertex", "vert"),
    FRAGMENT("fragment", "frag"),
    COMPUTE("compute", "comp"),
    GEOMETRY("geometry", "geom"),
    TESS_CONTROL("tesscontrol", "tesc"),
    TESS_EVALUATION("tesseval", "tese");

    companion object {
        /** Stage from a shader extension (`vert`, `frag`, ...), or `null` for `.glsl`/`.hlsl`. */
        fun fromExtension(extension: String): ShaderStage? = when (extension.lowercase()) {
            "vert" -> VERTEX
            "frag" -> FRAGMENT
            "comp" -> COMPUTE
            "geom" -> GEOMETRY
            "tesc" -> TESS_CONTROL
            "tese" -> TESS_EVALUATION
            else -> null
        }

        fun fromPragmaName(name: String): ShaderStage? = when (name.lowercase()) {
            "vertex", "vert" -> VERTEX
            "fragment", "frag" -> FRAGMENT
            "compute", "comp" -> COMPUTE
            "geometry", "geom" -> GEOMETRY
            "tesscontrol", "tesc" -> TESS_CONTROL
            "tesseval", "tese" -> TESS_EVALUATION
            else -> null
        }
    }
}

/**
 * Recognizes shader source files and infers the stage used for `-fshader-stage`/`-S`.
 *
 * The final extension is authoritative when it names a stage. `.glsl` and `.hlsl` carry no stage
 * in the extension, so a `#pragma shader_stage(...)` line or a stage suffix in the file name
 * (`foo.frag.glsl`, `foo.comp.hlsl`) is used. When neither is present the action refuses to guess;
 * the console explains how to make the stage explicit.
 */
internal object ShaderFiles {

    private val SHADER_EXTENSIONS = setOf("vert", "frag", "comp", "geom", "tesc", "tese", "glsl", "hlsl")

    private val PRAGMA = Regex("""(?m)^\s*#pragma\s+shader_stage\s*\(\s*([A-Za-z_]+)\s*\)""")

    fun isShader(path: String): Boolean = File(path).extension.lowercase() in SHADER_EXTENSIONS

    fun isHlsl(path: String): Boolean = File(path).extension.equals("hlsl", ignoreCase = true)

    /** Stage from the extension, the file name, or a `#pragma shader_stage(...)` in [source]. */
    fun stage(path: String, source: String = ""): ShaderStage? {
        val file = File(path)
        ShaderStage.fromExtension(file.extension)?.let { return it }
        fromName(file.name)?.let { return it }
        return PRAGMA.find(source)?.groupValues?.getOrNull(1)?.let(ShaderStage::fromPragmaName)
    }

    private fun fromName(name: String): ShaderStage? =
        name.lowercase().split('.').drop(1).firstNotNullOfOrNull(ShaderStage::fromExtension)
}
