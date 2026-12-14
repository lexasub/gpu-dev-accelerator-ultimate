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
 * is the whole truth. Frame objects are built lazily by [frameFactory] and cached, so a click on
 * frame *n* can trigger `-stack-select-frame n` without rebuilding siblings or duplicating frames.
 */
internal class CudaXExecutionStack(
    private val frames: List<CudaStackFrame>,
    private val frameFactory: (CudaStackFrame) -> XStackFrame
) : XExecutionStack("cuda-gdb") {

    private val xFrames = arrayOfNulls<XStackFrame>(frames.size)

    private fun frameAt(index: Int): XStackFrame =
        xFrames[index] ?: frameFactory(frames[index]).also { xFrames[index] = it }

    override fun getTopFrame(): XStackFrame? = if (frames.isEmpty()) null else frameAt(0)

    override fun computeStackFrames(firstFrameIndex: Int, container: XStackFrameContainer) {
        val from = firstFrameIndex.coerceAtLeast(0)
        val tail = if (from >= frames.size) {
            emptyList()
        } else {
            (from until frames.size).map(::frameAt)
        }
        container.addStackFrames(tail, true)
    }
}

/** One stop: the stack, or nothing while the inferior runs. */
internal class CudaXSuspendContext(private val stack: XExecutionStack) : XSuspendContext() {

    override fun getActiveExecutionStack(): XExecutionStack = stack
}
