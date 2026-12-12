/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.nvcc

import com.gpudev.toolchain.GpuTool
import com.gpudev.toolchain.ToolDomain
import com.gpudev.toolchain.settings.ToolchainProfile

/** A CUDA Toolkit executable that a profile's toolkit root can provide. */
internal enum class CudaTool(
    override val posixName: String,
    override val windowsName: String
) : GpuTool {
    NVCC("nvcc", "nvcc.exe"),
    SANITIZER("compute-sanitizer", "compute-sanitizer.exe"),
    NCU("ncu", "ncu.exe"),
    NSYS("nsys", "nsys.exe"),
    NVDISASM("nvdisasm", "nvdisasm.exe"),
    NVIDIA_SMI("nvidia-smi", "nvidia-smi.exe"),
    CUDA_GDB("cuda-gdb", "cuda-gdb.exe");

    override val domain: ToolDomain get() = ToolDomain.CUDA

    /** Executable names to try on PATH and in well-known locations, including legacy aliases. */
    override fun aliases(): List<String> = when (this) {
        SANITIZER -> listOf(posixName, "cuda-memcheck")
        NCU -> listOf(posixName, "nvprof")
        else -> listOf(posixName)
    }
}

/** One tool path that would be derived from a profile's CUDA toolkit root. */
internal data class DerivedToolPath(val tool: CudaTool, val path: String)

/**
 * Resolves `<cudaRoot>/bin/<tool>` for profiles that pin a CUDA Toolkit version.
 *
 * The layout is POSIX by default. A Windows-shaped root (drive letter or UNC prefix) switches to
 * `\bin\<tool>.exe`, so the local Windows toolkit keeps working without a separate setting.
 * Everything here is pure: no filesystem probes, no IntelliJ state, no process environment.
 *
 * Precedence is deliberately one-way: an explicit per-tool path always wins, and a blank
 * [ToolchainProfile.cudaRoot] disables derivation entirely (the previous behaviour).
 */
internal object CudaToolkitPaths {

    private val WINDOWS_ROOT = Regex("""^([A-Za-z]:[\\/]|\\\\)""")

    /** True when [cudaRoot] uses Windows syntax (`C:\...`, `C:/...` or a UNC path). */
    fun looksWindows(cudaRoot: String): Boolean = WINDOWS_ROOT.containsMatchIn(cudaRoot.trim())

    /** `<root>/bin` (POSIX) or `<root>\bin` (Windows); `null` for a blank root. */
    fun binDirectory(cudaRoot: String, windows: Boolean = looksWindows(cudaRoot)): String? {
        val root = cudaRoot.trim()
        if (root.isEmpty()) return null
        return if (windows) {
            val base = root.trimEnd('\\', '/').replace('/', '\\')
            if (base.isEmpty()) "\\bin" else "$base\\bin"
        } else {
            val base = root.trimEnd('/')
            if (base.isEmpty()) "/bin" else "$base/bin"
        }
    }

    /** Full executable path under the toolkit root, or `null` when [cudaRoot] is blank. */
    fun derive(cudaRoot: String, tool: CudaTool, windows: Boolean = looksWindows(cudaRoot)): String? {
        val bin = binDirectory(cudaRoot, windows) ?: return null
        val separator = if (windows) "\\" else "/"
        return bin + separator + tool.executable(windows)
    }

    /** The explicit path configured for [tool]; empty means "not configured". */
    fun explicitPath(profile: ToolchainProfile, tool: CudaTool): String = when (tool) {
        CudaTool.NVCC -> profile.nvccPath
        CudaTool.SANITIZER -> profile.sanitizerPath
        CudaTool.NCU -> profile.ncuPath
        CudaTool.NSYS -> profile.nsysPath
        CudaTool.NVDISASM -> profile.nvdisasmPath
        CudaTool.NVIDIA_SMI -> profile.nvidiaSmiPath
        CudaTool.CUDA_GDB -> profile.cudaGdbPath
    }.trim()

    /**
     * Path the execution layer should resolve for [tool]: the explicit path when set, otherwise a
     * path derived from [ToolchainProfile.cudaRoot], otherwise empty (resolve from PATH as before).
     */
    fun effectivePath(profile: ToolchainProfile, tool: CudaTool): String {
        val explicit = explicitPath(profile, tool)
        if (explicit.isNotEmpty()) return explicit
        return derive(profile.cudaRoot, tool).orEmpty()
    }

    /** Tools that would derive a path from the root because their explicit field is blank. */
    fun derivedTools(profile: ToolchainProfile): List<DerivedToolPath> {
        if (profile.cudaRoot.isBlank()) return emptyList()
        return CudaTool.values().mapNotNull { tool ->
            if (explicitPath(profile, tool).isNotEmpty()) return@mapNotNull null
            derive(profile.cudaRoot, tool)?.let { DerivedToolPath(tool, it) }
        }
    }

    /** One-line diagnostics description, or `null` when no toolkit root is pinned. */
    fun toolkitSummary(profile: ToolchainProfile): String? {
        val root = profile.cudaRoot.trim()
        if (root.isEmpty()) return null
        val derived = derivedTools(profile)
        return if (derived.isEmpty()) {
            "$root (all tool paths are set explicitly)"
        } else {
            "$root (derives ${derived.joinToString { it.tool.posixName }})"
        }
    }
}
