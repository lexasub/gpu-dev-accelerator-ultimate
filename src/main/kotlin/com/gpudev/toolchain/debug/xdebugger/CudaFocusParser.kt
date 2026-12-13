/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Parses the current CUDA focus from cuda-gdb's focus output.
 *
 * Accepts both forms documented in the CUDA-GDB manual:
 * `block (0,0,0), thread (0,0,0), device 0, sm 0, warp 0, lane 0` and the
 * `[Switching focus to CUDA kernel 1, grid 2, block (8,0,0), thread (67,0,0), ...]`
 * announcement. Coordinates are optional, so a 1-D `thread (15)` also parses.
 */
internal object CudaFocusParser {

    fun parse(text: String): CudaFocusPath? {
        val normalized = text.replace(Regex("""\s+"""), " ").trim()
        if (normalized.isEmpty()) return null
        val path = CudaFocusPath(
            kernel = numberAfter(normalized, "kernel"),
            block = dim3After(normalized, "block"),
            thread = dim3After(normalized, "thread"),
            device = numberAfter(normalized, "device"),
            sm = numberAfter(normalized, "sm"),
            warp = numberAfter(normalized, "warp"),
            lane = numberAfter(normalized, "lane")
        )
        return if (path.isEmpty) null else path
    }

    private fun numberAfter(text: String, label: String): Int? =
        Regex("""\b""" + label + """ (\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()

    private fun dim3After(text: String, label: String): CudaDim3? {
        val match = Regex("""\b""" + label + """ \((\d+)(?:,(\d+))?(?:,(\d+))?\)""").find(text)
            ?: return null
        return CudaDim3(
            x = match.groupValues[1].toIntOrNull() ?: return null,
            y = match.groupValues[2].toIntOrNull() ?: 1,
            z = match.groupValues[3].toIntOrNull() ?: 1
        )
    }
}
