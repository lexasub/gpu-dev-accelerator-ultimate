/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.xdebugger.frame.XExecutionStack
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XSuspendContext

/**
 * The single thread a cuda-gdb stop produces.
 *
 * cuda-gdb reports the focus and the stack of the selected thread, not a thread list, so one stack
 * is the whole truth. Frames are built lazily by [frameFactory], which is how a click on frame *n*
 * can trigger `-stack-select-frame n` without rebuilding the siblings.
 */
internal class CudaXExecutionStack(
    private val frames: List<CudaStackFrame>,
    private val frameFactory: (CudaStackFrame) -> XStackFrame
) : XExecutionStack("cuda-gdb") {

    private val topFrame: XStackFrame? = frames.firstOrNull()?.let(frameFactory)

    override fun getTopFrame(): XStackFrame? = topFrame

    override fun computeStackFrames(firstFrameIndex: Int, container: XStackFrameContainer) {
        val tail = frames.drop(firstFrameIndex).map(frameFactory)
        container.addStackFrames(tail, true)
    }
}

/** One stop: the stack, or nothing while the inferior runs. */
internal class CudaXSuspendContext(private val stack: XExecutionStack) : XSuspendContext() {

    override fun getActiveExecutionStack(): XExecutionStack = stack
}
