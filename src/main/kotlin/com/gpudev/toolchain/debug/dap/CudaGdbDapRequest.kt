/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.nio.file.Path

/**
 * Path translators for one DAP request. The defaults are identity so local plans need no mapper.
 *
 * [argument] is applied only to absolute program arguments and must not throw: an unmapped
 * absolute argument stays unchanged instead of failing the debug session.
 */
internal data class DapPathMapping(
    val program: (String) -> String = { it },
    val cwd: (String) -> String = { it },
    val argument: (String) -> String = { it }
)

/**
 * Pure helpers for building cuda-gdb DAP requests from loosely-typed option sources.
 *
 * LSP4IJ exposes DAP parameters as JSON strings and/or typed option interfaces that differ across
 * versions. This object normalizes those inputs into the adapter's expected argument shape.
 */
internal object CudaGdbDapRequest {

    fun launchArguments(
        program: String,
        cwd: String?,
        optionArgs: Map<String, Any?> = emptyMap(),
        pathMapping: DapPathMapping = DapPathMapping()
    ): Map<String, Any> {
        val explicitProgram = (optionArgs["program"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveProgram = explicitProgram ?: program.trim()
        val mappedProgram = if (effectiveProgram.isBlank()) "" else pathMapping.program(effectiveProgram)
        val args = stringList(optionArgs["args"]).map { argument ->
            if (CudaGdbDapPaths.isAbsolutePath(argument)) pathMapping.argument(argument) else argument
        }
        val explicitCwd = (optionArgs["cwd"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: (optionArgs["workingDirectory"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val effectiveCwd = explicitCwd ?: cwd?.trim()?.takeIf { it.isNotEmpty() }
        val mappedCwd = effectiveCwd?.let(pathMapping.cwd)
        val env = stringMap(optionArgs["env"])
        val stopOnEntry = optionArgs["stopOnEntry"] as? Boolean == true
        val miDebuggerPath = (optionArgs["miDebuggerPath"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val cudaGdbPath = (optionArgs["cudaGdbPath"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val exceptionFilters = exceptionFilters(optionArgs)

        val result = linkedMapOf<String, Any>()
        if (mappedProgram.isNotBlank()) result["program"] = mappedProgram
        if (args.isNotEmpty()) result["args"] = args
        if (!mappedCwd.isNullOrBlank()) result["cwd"] = mappedCwd
        if (env.isNotEmpty()) result["env"] = env.toSortedMap()
        if (stopOnEntry) result["stopOnEntry"] = true
        if (miDebuggerPath != null) result["miDebuggerPath"] = miDebuggerPath
        if (cudaGdbPath != null) result["cudaGdbPath"] = cudaGdbPath
        if (exceptionFilters.isNotEmpty()) result["exceptionFilters"] = exceptionFilters
        return result
    }

    /**
     * Exception filters requested in the launch configuration (`exceptionFilters`).
     *
     * Accepts a JSON array of filter ids or a comma/space separated string. The adapter maps
     * ids to cuda-gdb CUDA exception settings and gdb catchpoints; unknown ids are ignored by
     * the adapter, so no filtering happens here beyond trimming/deduplication.
     */
    fun exceptionFilters(optionArgs: Map<String, Any?> = emptyMap()): List<String> {
        val raw = optionArgs["exceptionFilters"] ?: return emptyList()
        val values = when (raw) {
            is String -> raw.split(',', ' ', '\t', '\n')
            else -> stringList(raw)
        }
        return values.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }

    fun attachPid(optionArgs: Map<String, Any?> = emptyMap()): Int? {
        val raw = optionArgs["processId"] ?: optionArgs["pid"]
        return when (raw) {
            is Number -> raw.toInt().takeIf { it > 0 }
            is String -> raw.trim().toIntOrNull()?.takeIf { it > 0 }
            else -> null
        }
    }

    fun attachArguments(optionArgs: Map<String, Any?> = emptyMap()): Map<String, Any> {
        val pid = attachPid(optionArgs) ?: 0
        val result = linkedMapOf<String, Any>("pid" to pid, "processId" to pid)
        val miDebuggerPath = (optionArgs["miDebuggerPath"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val cudaGdbPath = (optionArgs["cudaGdbPath"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        if (miDebuggerPath != null) result["miDebuggerPath"] = miDebuggerPath
        if (cudaGdbPath != null) result["cudaGdbPath"] = cudaGdbPath
        return result
    }

    fun parseJsonObject(raw: String?): Map<String, Any?> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val element = JsonParser.parseString(raw)
            val obj = element as? JsonObject ?: return emptyMap()
            obj.entrySet().associate { (key, value) -> key to value.toJvm() }
        } catch (_: Throwable) {
            emptyMap()
        }
    }

    fun stringList(value: Any?): List<String> = when (value) {
        is List<*> -> value.mapNotNull { it?.toString() }
        is JsonArray -> value.mapNotNull { it.asStringOrNull() }
        is String -> if (value.isBlank()) emptyList() else listOf(value)
        else -> emptyList()
    }

    fun stringMap(value: Any?): Map<String, String> = when (value) {
        is Map<*, *> -> value.entries.mapNotNull { (k, v) ->
            val key = k?.toString() ?: return@mapNotNull null
            val str = v?.toString() ?: return@mapNotNull null
            key to str
        }.toMap()
        is JsonObject -> value.entrySet().mapNotNull { (k, v) -> v.asStringOrNull()?.let { k to it } }.toMap()
        else -> emptyMap()
    }

    fun stableAdapterScriptPath(baseDir: Path): Path = baseDir.resolve("cuda_gdb_dap_adapter.py")

    private fun JsonElement.toJvm(): Any? = when {
        isJsonNull || this is JsonNull -> null
        isJsonObject -> asJsonObject.entrySet().associate { (k, v) -> k to v.toJvm() }
        isJsonArray -> asJsonArray.map { it.toJvm() }
        isJsonPrimitive -> asJsonPrimitive.toJvmPrimitive()
        else -> null
    }

    private fun JsonPrimitive.toJvmPrimitive(): Any? = when {
        isBoolean -> asBoolean
        isNumber -> {
            val n = asNumber
            val d = n.toDouble()
            if (d.isFinite() && d % 1.0 == 0.0) {
                val l = n.toLong()
                if (l >= Int.MIN_VALUE && l <= Int.MAX_VALUE) l.toInt() else l
            } else {
                d
            }
        }
        isString -> asString
        else -> asString
    }

    private fun JsonElement.asStringOrNull(): String? = when {
        isJsonNull -> null
        isJsonPrimitive && asJsonPrimitive.isString -> asString
        isJsonPrimitive -> asString
        else -> null
    }
}
