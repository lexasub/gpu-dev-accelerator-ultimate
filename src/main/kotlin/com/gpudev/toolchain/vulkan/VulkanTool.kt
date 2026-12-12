/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.vulkan

import com.gpudev.toolchain.GpuTool
import com.gpudev.toolchain.ToolDomain
import com.gpudev.toolchain.settings.ToolchainProfile

/** A Vulkan / SPIR-V executable that a profile's Vulkan SDK root can provide. */
internal enum class VulkanTool(
    override val posixName: String,
    override val windowsName: String
) : GpuTool {
    GLSLC("glslc", "glslc.exe"),
    GLSLANG_VALIDATOR("glslangValidator", "glslangValidator.exe"),
    SPIRV_DIS("spirv-dis", "spirv-dis.exe"),
    SPIRV_VAL("spirv-val", "spirv-val.exe"),
    VULKANINFO("vulkaninfo", "vulkaninfo.exe"),
    RENDERDOC("renderdoccmd", "renderdoccmd.exe");

    override val domain: ToolDomain get() = ToolDomain.VULKAN

    /** Executable names to try on PATH and in well-known locations, including legacy aliases. */
    override fun aliases(): List<String> = when (this) {
        GLSLANG_VALIDATOR -> listOf(posixName, "glslang")
        else -> listOf(posixName)
    }
}

/** One tool path that would be derived from a profile's Vulkan SDK root. */
internal data class DerivedVulkanToolPath(val tool: VulkanTool, val path: String)

/**
 * Resolves `<vulkanSdk>/bin/<tool>` for profiles that pin a Vulkan SDK.
 *
 * Windows uses the SDK's documented `\Bin` directory and `.exe` names; POSIX uses `bin/`. Explicit
 * per-tool paths always win, and a blank [ToolchainProfile.vulkanSdk] disables derivation so PATH
 * and the well-known install locations remain the fallback.
 */
internal object VulkanToolkitPaths {

    private val WINDOWS_ROOT = Regex("""^([A-Za-z]:[\\/]|\\\\)""")

    /** True when [vulkanSdk] uses Windows syntax (`C:\...`, `C:/...` or a UNC path). */
    fun looksWindows(vulkanSdk: String): Boolean = WINDOWS_ROOT.containsMatchIn(vulkanSdk.trim())

    /** `<root>/bin` (POSIX) or `<root>\Bin` (Windows); `null` for a blank root. */
    fun binDirectory(vulkanSdk: String, windows: Boolean = looksWindows(vulkanSdk)): String? {
        val root = vulkanSdk.trim()
        if (root.isEmpty()) return null
        return if (windows) {
            val base = root.trimEnd('\\', '/').replace('/', '\\')
            if (base.isEmpty()) "\\Bin" else "$base\\Bin"
        } else {
            val base = root.trimEnd('/')
            if (base.isEmpty()) "/bin" else "$base/bin"
        }
    }

    /** Full executable path under the SDK root, or `null` when [vulkanSdk] is blank. */
    fun derive(vulkanSdk: String, tool: VulkanTool, windows: Boolean = looksWindows(vulkanSdk)): String? {
        val bin = binDirectory(vulkanSdk, windows) ?: return null
        val separator = if (windows) "\\" else "/"
        return bin + separator + tool.executable(windows)
    }

    /** The explicit path configured for [tool]; empty means "not configured". */
    fun explicitPath(profile: ToolchainProfile, tool: VulkanTool): String = when (tool) {
        VulkanTool.GLSLC -> profile.glslcPath
        VulkanTool.GLSLANG_VALIDATOR -> profile.glslangValidatorPath
        VulkanTool.SPIRV_DIS -> profile.spirvDisPath
        VulkanTool.SPIRV_VAL -> profile.spirvValPath
        VulkanTool.VULKANINFO -> profile.vulkanInfoPath
        VulkanTool.RENDERDOC -> profile.renderdocPath
    }.trim()

    /** Tools that would derive a path from the SDK because their explicit field is blank. */
    fun derivedTools(profile: ToolchainProfile): List<DerivedVulkanToolPath> {
        if (profile.vulkanSdk.isBlank()) return emptyList()
        return VulkanTool.values().mapNotNull { tool ->
            if (explicitPath(profile, tool).isNotEmpty()) return@mapNotNull null
            derive(profile.vulkanSdk, tool)?.let { DerivedVulkanToolPath(tool, it) }
        }
    }

    /** One-line diagnostics description, or `null` when no Vulkan SDK root is pinned. */
    fun sdkSummary(profile: ToolchainProfile): String? {
        val root = profile.vulkanSdk.trim()
        if (root.isEmpty()) return null
        val derived = derivedTools(profile)
        return if (derived.isEmpty()) {
            "$root (all tool paths are set explicitly)"
        } else {
            "$root (derives ${derived.joinToString { it.tool.posixName }})"
        }
    }
}
