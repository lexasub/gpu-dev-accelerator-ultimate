/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.ColoredTextContainer
import com.intellij.ui.SimpleTextAttributes
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.XCompositeNode
import com.intellij.xdebugger.frame.XStackFrame
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.impl.XSourcePositionImpl
import java.io.File

/**
 * One `-stack-list-frames` row in the Debug tool window.
 *
 * The frame owns its source position (so "Jump to Source" and the editor gutter work) and the
 * variables cuda-gdb reported for it. Selecting a frame asks the session to switch to it, which is
 * what makes the variables column follow the click.
 */
internal class CudaXStackFrame(
    private val frame: CudaStackFrame,
    private val variables: List<CudaVariable>,
    private val localPath: (String) -> String?,
    private val expand: (CudaVariableRef) -> Unit,
    private val select: () -> Unit,
    private val evaluateExpr: (String, XDebuggerEvaluator.XEvaluationCallback) -> Unit
) : XStackFrame() {

    private var selectionRequested = false

    override fun getSourcePosition(): XSourcePosition? {
        val line = frame.line ?: return null
        val printed = frame.fullName.ifBlank { frame.file }
        if (printed.isBlank()) return null
        val local = localPath(printed) ?: printed
        val file = LocalFileSystem.getInstance().findFileByPath(local) ?: return null
        return XSourcePositionImpl.create(file, (line - 1).coerceAtLeast(0))
    }

    /** Evaluation is delegated to the session/MI side; the frame only adapts the platform callback. */
    override fun getEvaluator(): XDebuggerEvaluator? = object : XDebuggerEvaluator() {
        override fun evaluate(
            expression: String,
            callback: XDebuggerEvaluator.XEvaluationCallback,
            expressionPosition: XSourcePosition?
        ) {
            evaluateExpr(expression, callback)
        }
    }

    override fun customizePresentation(component: ColoredTextContainer) {
        component.append(frame.function.ifBlank { "<frame ${frame.level}>" }, SimpleTextAttributes.REGULAR_ATTRIBUTES)
        if (frame.location.isNotBlank()) {
            component.append(" (${frame.location})", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
        if (frame.address.isNotBlank()) {
            component.append(" ${frame.address}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
        }
    }

    override fun computeChildren(node: XCompositeNode) {
        if (!selectionRequested) {
            selectionRequested = true
            select()
        }
        if (variables.isEmpty()) return
        val children = XValueChildrenList(variables.size)
        variables.forEach { variable ->
            if (variable.isAccessSpecifier) {
                variable.children.forEach { member ->
                    children.add(member.name, CudaXValue(member, frame.level, member.name, expand))
                }
            } else {
                children.add(variable.name, CudaXValue(variable, frame.level, variable.name, expand))
            }
        }
        node.addChildren(children, true)
    }

    override fun getEqualityObject(): Any = frame.level

    /** Debugger path for a frame that only printed a short file name, e.g. `add.cu`. */
    fun fallbackPath(projectBase: File?): String? = projectBase?.let { File(it, frame.file).path }
}
