/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.presets

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import java.io.StringReader

/** Profiler tools accepted by the `profilers` presets. */
enum class ProfilerTool(val wireName: String) {
    NCU("ncu"),
    NSYS("nsys")
}

/**
 * One run preset: a program relative to the project root, optional arguments and an optional
 * working directory. `id` is unique within the catalog's runs.
 */
data class RunPreset(
    val id: String,
    val program: String,
    val args: List<String> = emptyList(),
    val cwd: String? = null
)

/**
 * One profiler preset targeting a run id. Known options (`ncuSet`, `nsysTrace`) are kept as
 * strings in [options]; absent options are omitted.
 */
data class ProfilerPreset(
    val id: String,
    val target: String,
    val tool: ProfilerTool,
    val options: Map<String, String> = emptyMap()
)

/** Parsed `presets.json` payload. Both groups are always present; either may be empty. */
data class PresetCatalog(
    val runs: List<RunPreset>,
    val profilers: List<ProfilerPreset>
) {
    companion object {
        const val ROOT: String = "presets.json"
        val KNOWN_KEYS: Set<String> = setOf("runs", "profilers")
        val PROFILER_OPTION_KEYS: Set<String> = setOf("ncuSet", "nsysTrace")
    }
}

/** Result of parsing a presets payload. Warnings never fail the parse. */
sealed interface PresetParseResult {
    data class Ok(
        val catalog: PresetCatalog,
        val warnings: List<ValidationIssue> = emptyList()
    ) : PresetParseResult

    data class Failed(val issues: List<ValidationIssue>) : PresetParseResult
}

/**
 * Strict reader for the `presets` capability payload.
 *
 * Never throws: malformed JSON, a wrong type, a missing required field, a blank required value,
 * an invalid tool or a duplicate id inside `runs`/`profilers` becomes a [ValidationIssue] in
 * [PresetParseResult.Failed]. Unknown top-level keys are warnings in [PresetParseResult.Ok],
 * matching [com.gpudev.projectplugin.validate.PluginValidator]; unknown nested keys are ignored.
 */
class PresetCatalogParser {

    /** Parses [text]. Issue paths are rooted at [PresetCatalog.ROOT]. */
    fun parse(text: String): PresetParseResult {
        val (root, problem) = parseRoot(text)
        if (root == null) {
            return PresetParseResult.Failed(listOf(error(PresetCatalog.ROOT, problem ?: "not valid JSON")))
        }
        val issues = mutableListOf<ValidationIssue>()
        val warnings = mutableListOf<ValidationIssue>()
        warnUnknownKeys(root, warnings)
        val runs = readRuns(root, issues)
        val profilers = readProfilers(root, issues)
        if (issues.isNotEmpty()) {
            return PresetParseResult.Failed(issues.toList())
        }
        return PresetParseResult.Ok(PresetCatalog(runs, profilers), warnings.toList())
    }

    private fun parseRoot(text: String): Pair<JsonObject?, String?> {
        if (text.isBlank()) {
            return null to "the presets payload is empty"
        }
        val root = try {
            StringReader(text).use { source ->
                JsonReader(source).use { reader ->
                    reader.strictness = Strictness.STRICT
                    JsonParser.parseReader(reader)
                }
            }
        } catch (_: JsonParseException) {
            return null to "not valid JSON"
        } catch (_: StackOverflowError) {
            return null to "not valid JSON: document is nested too deeply"
        }
        if (root !is JsonObject) {
            return null to "the presets payload must be a JSON object"
        }
        return root to null
    }

    private fun readRuns(root: JsonObject, issues: MutableList<ValidationIssue>): List<RunPreset> {
        val path = "${PresetCatalog.ROOT}:runs"
        val array = readArray(root, "runs", path, issues) ?: return emptyList()
        val runs = mutableListOf<RunPreset>()
        val ids = mutableSetOf<String>()
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val obj = element as? JsonObject
            if (obj == null) {
                issues += error(itemPath, "run must be an object")
            } else {
                readRun(obj, itemPath, ids, issues)?.let { runs += it }
            }
        }
        return runs
    }

    private fun readProfilers(root: JsonObject, issues: MutableList<ValidationIssue>): List<ProfilerPreset> {
        val path = "${PresetCatalog.ROOT}:profilers"
        val array = readArray(root, "profilers", path, issues) ?: return emptyList()
        val profilers = mutableListOf<ProfilerPreset>()
        val ids = mutableSetOf<String>()
        array.forEachIndexed { index, element ->
            val itemPath = "$path[$index]"
            val obj = element as? JsonObject
            if (obj == null) {
                issues += error(itemPath, "profiler must be an object")
            } else {
                readProfiler(obj, itemPath, ids, issues)?.let { profilers += it }
            }
        }
        return profilers
    }

    private fun readRun(
        obj: JsonObject,
        path: String,
        ids: MutableSet<String>,
        issues: MutableList<ValidationIssue>
    ): RunPreset? {
        val before = issues.size
        val id = readUniqueId(obj, path, ids, issues)
        val program = readString(obj, "program", path, issues, required = true)
        val args = readArgs(obj, path, issues)
        val cwd = readString(obj, "cwd", path, issues, required = false)
        return if (id != null && program != null && issues.size == before) {
            RunPreset(id = id, program = program, args = args ?: emptyList(), cwd = cwd)
        } else {
            null
        }
    }

    private fun readProfiler(
        obj: JsonObject,
        path: String,
        ids: MutableSet<String>,
        issues: MutableList<ValidationIssue>
    ): ProfilerPreset? {
        val before = issues.size
        val id = readUniqueId(obj, path, ids, issues)
        val target = readString(obj, "target", path, issues, required = true)
        val rawTool = readString(obj, "tool", path, issues, required = true)
        val tool = rawTool?.let { wire -> ProfilerTool.entries.firstOrNull { it.wireName == wire } }
        if (rawTool != null && tool == null) {
            issues += error("$path.tool", "tool must be 'ncu' or 'nsys'")
        }
        val options = readOptions(obj, path, issues)
        if (issues.size != before) return null
        if (id == null || target == null || tool == null) return null
        return ProfilerPreset(id = id, target = target, tool = tool, options = options)
    }

    private fun readOptions(
        obj: JsonObject,
        path: String,
        issues: MutableList<ValidationIssue>
    ): Map<String, String> {
        val options = LinkedHashMap<String, String>()
        for (key in PresetCatalog.PROFILER_OPTION_KEYS) {
            readString(obj, key, path, issues, required = false)?.let { options[key] = it }
        }
        return options
    }

    private fun readUniqueId(
        obj: JsonObject,
        path: String,
        ids: MutableSet<String>,
        issues: MutableList<ValidationIssue>
    ): String? {
        val id = readString(obj, "id", path, issues, required = true) ?: return null
        if (!ids.add(id)) {
            issues += error("$path.id", "duplicate preset id '$id'")
            return null
        }
        return id
    }

    private fun readString(
        obj: JsonObject,
        field: String,
        path: String,
        issues: MutableList<ValidationIssue>,
        required: Boolean
    ): String? {
        val element = obj.get(field)
        if (element == null) {
            if (required) {
                issues += error("$path.$field", "$field is required")
            }
            return null
        }
        val value = element.takeIf { it is JsonPrimitive && it.isString }?.asString
        if (value == null) {
            issues += error("$path.$field", "$field must be a string")
            return null
        }
        if (value.isBlank()) {
            issues += error("$path.$field", "$field must not be blank")
            return null
        }
        return value
    }

    private fun readArgs(obj: JsonObject, path: String, issues: MutableList<ValidationIssue>): List<String>? {
        val element = obj.get("args") ?: return null
        if (element !is JsonArray) {
            issues += error("$path.args", "args must be an array of strings")
            return null
        }
        val values = mutableListOf<String>()
        element.forEachIndexed { index, item ->
            val value = item.takeIf { it is JsonPrimitive && it.isString }?.asString
            if (value == null) {
                issues += error("$path.args[$index]", "args[$index] must be a string")
            } else {
                values += value
            }
        }
        return if (values.size == element.size()) values else null
    }

    private fun readArray(
        root: JsonObject,
        field: String,
        path: String,
        issues: MutableList<ValidationIssue>
    ): JsonArray? {
        val element = root.get(field)
        if (element == null) {
            issues += error(path, "$field is required")
            return null
        }
        if (element !is JsonArray) {
            issues += error(path, "$field must be an array of preset objects")
            return null
        }
        return element
    }

    private fun warnUnknownKeys(root: JsonObject, warnings: MutableList<ValidationIssue>) {
        for (key in root.keySet() - PresetCatalog.KNOWN_KEYS) {
            warnings += ValidationIssue(Severity.WARNING, "${PresetCatalog.ROOT}:$key", "unknown key '$key'")
        }
    }
}

private fun error(path: String, message: String): ValidationIssue =
    ValidationIssue(Severity.ERROR, path, message)
