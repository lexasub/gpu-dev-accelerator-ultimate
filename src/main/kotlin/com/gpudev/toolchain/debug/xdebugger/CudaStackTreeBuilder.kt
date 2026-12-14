/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Builds the stack half of the debugger tree: frames, and the variables of the selected frame.
 *
 * Variables live under the selected frame (as XDebugger does), and an expanded variable keeps its
 * children nested. Pure and Swing-free so selection/expansion rules are unit-testable.
 */
internal object CudaStackTreeBuilder {

    fun build(snapshot: CudaFocusSnapshot): CudaFocusNode? {
        if (snapshot.frames.isEmpty()) return null
        val selected = snapshot.selectedFrame
        val registerNodes = registerNodes(snapshot.registers)
        return CudaFocusNode(
            kind = CudaFocusNodeKind.STACK,
            label = "Stack",
            detail = "${snapshot.frames.size} frame(s)",
            expanded = true,
            children = registerNodes + snapshot.frames.map { frameNode(it, selected, snapshot.variables) }
        )
    }

    private fun frameNode(
        frame: CudaStackFrame,
        selected: Int?,
        variables: List<CudaVariable>
    ): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.FRAME,
        label = "#${frame.level} ${frame.function}",
        detail = listOfNotNull(frame.location.ifBlank { null }, frame.address.ifBlank { null })
            .joinToString(" · "),
        frameLevel = frame.level,
        expanded = frame.level == selected,
        children = if (frame.level == selected) variables.map { variableNode(frame.level, it) } else emptyList()
    )

    private fun variableNode(level: Int, variable: CudaVariable): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.VARIABLE,
        label = "${variable.name} = ${variable.displayValue}",
        detail = variable.type,
        frameLevel = level,
        variable = CudaVariableRef(level, variable.name, variable.varObj),
        expandable = variable.expandable,
        expanded = variable.children.isNotEmpty(),
        children = variable.children.map { variableNode(level, it) }
    )

    private fun registerNodes(registers: List<CudaRegister>): List<CudaFocusNode> {
        if (registers.isEmpty()) return emptyList()
        return listOf(
            CudaFocusNode(
                kind = CudaFocusNodeKind.REGISTER,
                label = "Registers",
                detail = "${registers.size}",
                expanded = false,
                children = registers.map(::registerNode)
            )
        )
    }

    private fun registerNode(register: CudaRegister): CudaFocusNode = CudaFocusNode(
        kind = CudaFocusNodeKind.VARIABLE,
        label = "${register.name} = ${register.displayValue}",
        detail = "",
        expandable = false
    )
}
