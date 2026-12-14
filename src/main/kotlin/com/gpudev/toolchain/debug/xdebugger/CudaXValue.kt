/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.xdebugger.frame.XCompositeNode
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValueChildrenList
import com.intellij.xdebugger.frame.XValueNode
import com.intellij.xdebugger.frame.XValuePlace
import com.intellij.ui.SimpleTextAttributes

/**
 * One frame variable (or one aggregate member) in the Debug tool window.
 *
 * Values cuda-gdb already printed are rendered as-is; a nested aggregate stays a node and asks the
 * session for its children when the user expands it. Device-side address spaces (`@local`,
 * `@private`, …) are kept in the type column verbatim — they are what tells a CUDA developer where
 * the value actually lives.
 */
internal class CudaXValue(
    private val variable: CudaVariable,
    private val level: Int,
    private val expression: String,
    private val expand: (CudaVariableRef) -> Unit
) : XValue() {

    override fun computePresentation(node: XValueNode, place: XValuePlace) {
        val type = variable.type.ifBlank { if (variable.expandable) "aggregate" else "value" }
        node.setPresentation(null, type, variable.displayValue, hasChildren)
    }

    override fun computeChildren(node: XCompositeNode) {
        if (variable.children.isEmpty()) {
            requestExpansion(node)
            return
        }
        val members = variable.children.flatMap(::membersOf)
        if (members.isEmpty()) {
            requestExpansion(node)
            return
        }
        val children = XValueChildrenList(members.size)
        members.forEach { member ->
            children.add(member.name, CudaXValue(member, level, "$expression.${member.name}", expand))
        }
        node.addChildren(children, true)
    }

    /** gdb's synthetic public/private node only groups members: flatten it. */
    private fun membersOf(source: CudaVariable): List<CudaVariable> =
        if (source.isAccessSpecifier) source.children else listOf(source)

    /** Nothing is known yet: ask the session for the children and show the placeholder meanwhile. */
    private fun requestExpansion(node: XCompositeNode) {
        if (!hasChildren) {
            node.addChildren(XValueChildrenList.EMPTY, true)
            return
        }
        expand(CudaVariableRef(level, expression, variable.varObj))
        node.setMessage("Loading…", null, SimpleTextAttributes.GRAYED_ATTRIBUTES, null)
    }

    private val hasChildren: Boolean get() = variable.expandable || variable.children.isNotEmpty()
}
