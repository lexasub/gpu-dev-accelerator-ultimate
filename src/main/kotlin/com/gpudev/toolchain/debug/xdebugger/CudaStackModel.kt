/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/** One row of `-stack-list-frames`; [file] is the short name, [fullName] the absolute path. */
internal data class CudaStackFrame(
    val level: Int,
    val function: String,
    val file: String = "",
    val fullName: String = "",
    val line: Int? = null,
    val address: String = ""
) {
    /** `file:line` (or the absolute path) for the tree and status line, blank when unknown. */
    val location: String
        get() {
            val name = file.ifBlank { fullName }
            if (name.isBlank()) return ""
            return if (line == null) name else "$name:$line"
        }
}

/**
 * One frame variable from `-stack-list-variables --simple-values`, or one MI var-object child.
 *
 * [varObj] is the MI handle (`var1`, `var1.x`) once it exists; an empty value means the IDE has to
 * run `-var-create` before the node can be expanded. [expandable] is a type-based hint, so pointer
 * and aggregate rows still offer expansion even when MI printed no value for them.
 */
internal data class CudaVariable(
    val name: String,
    val value: String = "",
    val type: String = "",
    val isArgument: Boolean = false,
    val varObj: String = "",
    val expandable: Boolean = false,
    val children: List<CudaVariable> = emptyList()
) {
    val displayValue: String
        get() = value.ifBlank { type.ifBlank { if (expandable) "{...}" else "<unavailable>" } }

    /**
     * gdb prints a synthetic `public`/`private`/`protected` child for C++ aggregates; it carries no
     * type and only exists to group real members, so the tree flattens it once its children exist.
     */
    val isAccessSpecifier: Boolean
        get() = name in ACCESS_SPECIFIERS && type.isBlank()
}

/** The `-var-create` result: the generated handle plus the top-level value/type it discovered. */
internal data class CudaVarObject(
    val name: String,
    val value: String = "",
    val type: String = "",
    val numChildren: Int = 0
)

/** The `-var-list-children --all-values` result. */
internal data class CudaVarChildren(
    val children: List<CudaVariable>,
    val hasMore: Boolean = false
)

/** Identifies the variable expansion request that produced a tree node. */
internal data class CudaVariableRef(
    val level: Int,
    val expression: String,
    val varObj: String = ""
)

/** One register row from `info registers` for the current lane/focus. */
internal data class CudaRegister(
    val name: String,
    val hexValue: String,
    val decoded: String = ""
) {
    val displayValue: String
        get() = listOf(hexValue, decoded).filter { it.isNotBlank() }.joinToString(" ")
}

private val ACCESS_SPECIFIERS = setOf("public", "private", "protected")
