/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.xdebugger.frame.XExecutionStack
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XSuspendContext

/**
 * Builds the Debug tool window tree from one snapshot.
 *
 * Kept outside [CudaXDebugProcess] so the process only translates MI events, and so the mapping
 * "frame + variables → stack frame" is one place instead of a closure factory inside a big class.
 */
internal object CudaXStacks {

    /**
     * The stop's only stack: cuda-gdb reports the focused thread, and the selected frame owns the
     * variables, so a sibling frame shows none until the session switches to it.
     */
    fun suspendContext(
        snapshot: CudaFocusSnapshot,
        localPath: (String) -> String?,
        expand: (CudaVariableRef) -> Unit,
        select: (Int) -> Unit
    ): XSuspendContext {
        val stack = CudaXExecutionStack(snapshot.frames) { frame ->
            val variables = if (frame.level == snapshot.selectedFrame) snapshot.variables else emptyList()
            frame(frame, variables, localPath, expand, select)
        }
        return CudaXSuspendContext(stack)
    }

    fun frame(
        frame: CudaStackFrame,
        variables: List<CudaVariable>,
        localPath: (String) -> String?,
        expand: (CudaVariableRef) -> Unit,
        select: (Int) -> Unit
    ): XStackFrame = CudaXStackFrame(
        frame = frame,
        variables = variables,
        localPath = localPath,
        expand = expand,
        select = { select(frame.level) }
    )
}
