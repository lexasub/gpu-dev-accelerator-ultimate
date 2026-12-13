/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XLineBreakpointType

/**
 * Line breakpoints in the sources cuda-gdb can open.
 *
 * A CUDA program is compiled from `.cu`/`.cuh` but often also from `.c`/`.cpp`/`.h`, and the same
 * debugger stops in either. The type carries no properties: cuda-gdb breakpoints are addressed by
 * file and line, and the condition stays on the platform breakpoint itself.
 */
internal class CudaLineBreakpointType : XLineBreakpointType<CudaBreakpointProperties>(
    ID,
    "CUDA source line"
) {

    override fun createBreakpointProperties(file: VirtualFile, line: Int): CudaBreakpointProperties =
        CudaBreakpointProperties()

    override fun canPutAt(file: VirtualFile, line: Int, project: Project): Boolean =
        file.extension?.lowercase() in EXTENSIONS

    companion object {
        const val ID: String = "CudaLineBreakpoint"

        /** Extensions the CUDA toolkit compiles and cuda-gdb resolves back to a source line. */
        val EXTENSIONS: Set<String> = setOf(
            "cu", "cuh", "c", "h", "cpp", "cxx", "cc", "hpp", "hxx", "hh"
        )
    }
}

/** No persisted state: the location lives in the breakpoint, not in its properties. */
internal class CudaBreakpointProperties : XBreakpointProperties<CudaBreakpointProperties.State>() {

    data class State(val unused: Boolean = false)

    override fun getState(): State? = null

    override fun loadState(state: State) = Unit

    override fun noStateLoaded() = Unit
}
