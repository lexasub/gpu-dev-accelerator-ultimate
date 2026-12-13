/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.ui

import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem

/**
 * Makes compiler/debugger source references clickable.
 * Matches `path.cu(42): error ...` (nvcc) and `path.cu:42` (gcc-style/sanitizer/gdb).
 *
 * [localPath] translates the printed path to the IDE filesystem (a remote console passes its path
 * mapper); returning `null` keeps the printed path. Source extensions cover C/C++/CUDA/Metal/
 * OpenCL and shader sources, so the filter is not tied to one tool.
 */
class SourceLineFilter(
    private val project: Project,
    private val localPath: (String) -> String?
) : Filter {

    private val sourceExtensions = "cu|cuh|metal|cl|c|cpp|cc|h|hpp|vert|frag|comp|geom|tesc|tese|glsl|hlsl"

    /**
     * Both shapes start at a token boundary: the lookbehind stops a relative path such as
     * `kernels/add.cu` from being matched from its last slash and reported as `/add.cu`.
     */
    private val patterns = listOf(
        Regex("""(?<![\w./-])(/[^\s():]+\.(?:$sourceExtensions))\((\d+)\)"""),
        Regex("""(?<![\w./-])(/[^\s():]+\.(?:$sourceExtensions)):(\d+)""")
    )

    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        for (pattern in patterns) {
            val m = pattern.find(line)
            val file = m?.let {
                LocalFileSystem.getInstance().findFileByPath(localPath(it.groupValues[1]) ?: it.groupValues[1])
            } ?: continue
            val lineNumber = (m.groupValues[2].toIntOrNull() ?: 1) - 1
            val startOffset = entireLength - line.length + m.range.first
            return Filter.Result(
                startOffset,
                startOffset + (m.range.last - m.range.first + 1),
                OpenFileHyperlinkInfo(project, file, lineNumber.coerceAtLeast(0))
            )
        }
        return null
    }
}
