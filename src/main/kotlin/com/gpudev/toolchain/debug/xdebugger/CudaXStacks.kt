/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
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
     * Keeps the existing four-argument call sites valid: until a process wires the MI evaluator,
     * frames still expose an evaluator, but they fail the evaluation explicitly instead of hanging.
     */
    private val evaluationUnavailable: (String, XDebuggerEvaluator.XEvaluationCallback) -> Unit =
        { _, callback -> callback.errorOccurred("Expression evaluation is not available") }

    /** The frame-scoped actions the platform asks a stack frame to perform. */
    internal data class CudaFrameActions(
        val select: (Int) -> Unit,
        val evaluate: (String, XDebuggerEvaluator.XEvaluationCallback) -> Unit
    )

    /**
     * The stop's only stack: cuda-gdb reports the focused thread, and the selected frame owns the
     * variables, so a sibling frame shows none until the session switches to it.
     */
    fun suspendContext(
        snapshot: CudaFocusSnapshot,
        localPath: (String) -> String?,
        expand: (CudaVariableRef) -> Unit,
        select: (Int) -> Unit,
        evaluate: (String, XDebuggerEvaluator.XEvaluationCallback) -> Unit = evaluationUnavailable
    ): XSuspendContext {
        val actions = CudaFrameActions(select, evaluate)
        val stack = CudaXExecutionStack(snapshot.frames) { frame ->
            val variables = if (frame.level == snapshot.selectedFrame) snapshot.variables else emptyList()
            frame(frame, variables, localPath, expand, actions)
        }
        return CudaXSuspendContext(stack)
    }

    fun frame(
        frame: CudaStackFrame,
        variables: List<CudaVariable>,
        localPath: (String) -> String?,
        expand: (CudaVariableRef) -> Unit,
        actions: CudaFrameActions = CudaFrameActions({ }, evaluationUnavailable)
    ): XStackFrame = CudaXStackFrame(
        frame = frame,
        variables = variables,
        localPath = localPath,
        expand = expand,
        select = { actions.select(frame.level) },
        evaluateExpr = actions.evaluate
    )
}
