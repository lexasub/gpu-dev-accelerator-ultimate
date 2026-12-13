/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Pure parsers for the GDB/MI stack and variable commands.
 *
 * The payload is the part of a `^done,...` record after the class name, i.e. what
 * [CudaMiRecord.Result.body] carries. Every parser skips malformed rows instead of throwing: a
 * newer cuda-gdb may add fields, and one odd frame must not hide the rest of the stack.
 */
internal object CudaMiStackParser {

    fun parseFrames(body: String): List<CudaStackFrame> =
        CudaMiValueParser.parseFields(body)
            .tuples("stack")
            .mapNotNull(::toFrame)
            .sortedBy { it.level }

    fun parseVariables(body: String): List<CudaVariable> =
        CudaMiValueParser.parseFields(body)
            .tuples("variables")
            .mapNotNull(::toVariable)

    fun parseVarCreate(body: String): CudaVarObject? {
        val fields = CudaMiValueParser.parseFields(body)
        val name = fields.text("name")?.takeIf { it.isNotBlank() } ?: return null
        return CudaVarObject(
            name = name,
            value = fields.text("value").orEmpty(),
            type = fields.text("type").orEmpty(),
            numChildren = fields.text("numchild")?.toIntOrNull() ?: 0
        )
    }

    fun parseVarChildren(body: String): CudaVarChildren? {
        val fields = CudaMiValueParser.parseFields(body)
        val children = fields.tuples("children").mapNotNull(::toChild)
        return CudaVarChildren(
            children = children,
            hasMore = fields.text("has_more") == "1"
        )
    }

    /**
     * Type-based expansion hint mirroring the DAP adapter: MI reports `numchild` only after a
     * var-object exists, so pointers, references, aggregates and arrays are expandable on sight.
     */
    fun canExpand(numChildren: Int, type: String): Boolean {
        if (numChildren > 0) return true
        val normalized = type.trim()
        if (normalized.isEmpty()) return false
        val reference = normalized.endsWith("*") || normalized.endsWith("&")
        val aggregate = AGGREGATE_PREFIXES.any { normalized.startsWith(it) }
        val array = normalized.contains('[') && normalized.contains(']')
        return reference || aggregate || array
    }

    private fun toFrame(fields: CudaMiValue.Tuple): CudaStackFrame? {
        val level = fields.text("level")?.toIntOrNull() ?: return null
        return CudaStackFrame(
            level = level,
            function = fields.text("func") ?: fields.text("addr") ?: "??",
            file = fields.text("file").orEmpty(),
            fullName = fields.text("fullname").orEmpty(),
            line = fields.text("line")?.toIntOrNull(),
            address = fields.text("addr").orEmpty()
        )
    }

    private fun toVariable(fields: CudaMiValue.Tuple): CudaVariable? {
        val name = fields.text("name")?.takeIf { it.isNotBlank() } ?: return null
        val type = fields.text("type").orEmpty()
        val numChildren = fields.text("numchild")?.toIntOrNull() ?: 0
        return CudaVariable(
            name = name,
            value = fields.text("value").orEmpty(),
            type = type,
            isArgument = fields.text("arg") == "1",
            expandable = canExpand(numChildren, type)
        )
    }

    /** A var-object child uses the MI handle as name and carries the display expression in `exp`. */
    private fun toChild(fields: CudaMiValue.Tuple): CudaVariable? {
        val handle = fields.text("name")?.takeIf { it.isNotBlank() } ?: return null
        val type = fields.text("type").orEmpty()
        val numChildren = fields.text("numchild")?.toIntOrNull() ?: 0
        return CudaVariable(
            name = fields.text("exp")?.takeIf { it.isNotBlank() } ?: handle,
            value = fields.text("value").orEmpty(),
            type = type,
            varObj = handle,
            expandable = canExpand(numChildren, type)
        )
    }

    private val AGGREGATE_PREFIXES = listOf(
        "struct ", "class ", "union ", "std::",
        "int2", "int3", "int4", "uint2", "uint3", "uint4",
        "float2", "float3", "float4", "double2", "double3", "double4",
        "dim3", "cuComplex", "cuDoubleComplex"
    )
}
