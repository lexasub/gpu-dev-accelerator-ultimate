/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.manifest

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.math.floor

/**
 * Strict reader for `plugin.json`.
 *
 * Every problem — malformed JSON, a wrong type, an unknown key, a capability without a payload —
 * becomes a [ValidationIssue]; nothing is thrown and nothing is silently ignored. A manifest is
 * returned only when the whole document is understood.
 */
class ManifestParser {

    /** Parses [text]. A blank document, bad JSON or a non-object document yields [ManifestParseResult.Failed]. */
    fun parse(text: String): ManifestParseResult {
        if (text.isBlank()) {
            return ManifestParseResult.Failed(listOf(issue(ROOT, "the manifest is empty")))
        }
        val root = try {
            JsonParser.parseString(text)
        } catch (_: JsonParseException) {
            return ManifestParseResult.Failed(listOf(issue(ROOT, "not valid JSON")))
        } catch (_: StackOverflowError) {
            // Untrusted manifests may nest arrays deeper than the reader's recursion allows.
            return ManifestParseResult.Failed(listOf(issue(ROOT, "not valid JSON")))
        }
        if (root !is JsonObject) {
            return ManifestParseResult.Failed(listOf(issue(ROOT, "the manifest must be a JSON object")))
        }
        return build(root)
    }

    /** Reads [path] and parses it. A missing, oversized or unreadable file is a failure, never an exception. */
    fun parseFile(path: Path, maxBytes: Long = MAX_MANIFEST_BYTES): ManifestParseResult {
        val text = runCatching {
            if (!Files.isRegularFile(path)) throw IOException("not a regular file")
            Files.newInputStream(path).use { input ->
                val limit = minOf(maxBytes + 1, Int.MAX_VALUE.toLong()).toInt()
                val bytes = input.readNBytes(limit)
                if (bytes.size.toLong() > maxBytes) throw IOException("file is too large")
                String(bytes, StandardCharsets.UTF_8)
            }
        }.getOrElse { failure ->
            val reason = when (failure) {
                is NoSuchFileException -> "no such file"
                is SecurityException -> "access denied"
                else -> failure.message ?: "unknown error"
            }
            return ManifestParseResult.Failed(listOf(issue(ROOT, "cannot read $path: $reason")))
        }
        return parse(text)
    }

    private fun build(root: JsonObject): ManifestParseResult {
        val issues = mutableListOf<ValidationIssue>()
        for (key in root.keySet()) {
            if (key !in PluginManifest.KNOWN_KEYS) {
                issues += issue(ROOT, "unknown key '$key'")
            }
        }
        val reader = FieldReader(issues)

        val id = readId(root, reader)
        val name = readName(root, reader)
        val apiVersion = readApiVersion(root, reader)
        val requiresGpuDev = reader.string(root, "requiresGpuDev", "$ROOT:requiresGpuDev")
        val provides = readProvides(root, reader)
        val commands = readCommands(root, reader)
        val payloads = PluginManifest.KNOWN_CAPABILITIES.associateWith {
            reader.string(root, it, "$ROOT:$it")
        }
        checkPayloads(provides, root, reader)

        if (id == null || name == null || apiVersion == null) {
            return ManifestParseResult.Failed(issues.toList())
        }
        if (issues.isNotEmpty()) {
            return ManifestParseResult.Failed(issues.toList())
        }
        return ManifestParseResult.Ok(
            PluginManifest(
                id = id,
                name = name,
                apiVersion = apiVersion,
                requiresGpuDev = requiresGpuDev,
                provides = provides,
                commands = commands,
                kernels = payloads["kernels"],
                presets = payloads["presets"],
                transport = payloads["transport"],
            )
        )
    }

    private fun readId(root: JsonObject, reader: FieldReader): String? {
        val path = "$ROOT:id"
        val raw = reader.string(root, "id", path, StringFlags.REQUIRED_NON_BLANK) ?: return null
        if (!PluginId.isValid(raw)) {
            reader.error(path, "id must match [a-z0-9][a-z0-9-]{1,31}")
            return null
        }
        return raw
    }

    private fun readName(root: JsonObject, reader: FieldReader): String? {
        val path = "$ROOT:name"
        val raw = reader.string(root, "name", path, StringFlags.REQUIRED_NON_BLANK) ?: return null
        if (raw.length !in 1..MAX_NAME_LENGTH) {
            reader.error(path, "name must be 1..$MAX_NAME_LENGTH characters")
            return null
        }
        return raw
    }

    private fun readApiVersion(root: JsonObject, reader: FieldReader): Int? {
        val path = "$ROOT:apiVersion"
        val element = root.get("apiVersion")
        if (element == null) {
            reader.error(path, "apiVersion is required")
            return null
        }
        val value = reader.long(element)?.takeIf { it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() }
        if (value == null) {
            reader.error(path, "apiVersion must be an integer")
            return null
        }
        if (value != PluginManifest.API_VERSION.toLong()) {
            reader.error(path, "apiVersion $value is not supported, expected ${PluginManifest.API_VERSION}")
            return null
        }
        return value.toInt()
    }

    private fun readProvides(root: JsonObject, reader: FieldReader): List<String> {
        val path = "$ROOT:provides"
        val element = root.get("provides")
        if (element == null) {
            reader.error(path, "provides is required")
            return emptyList()
        }
        if (element !is JsonArray) {
            reader.error(path, "provides must be an array of strings")
            return emptyList()
        }
        // "provides" covers payload capabilities only; a command-only plugin may declare an empty list.
        if (element.size() == 0 && !root.has(COMMANDS_CAPABILITY)) {
            reader.error(path, "provides must not be empty when no commands are declared")
            return emptyList()
        }
        val values = reader.stringArray(element, path, "provides")
        val seen = mutableSetOf<String>()
        for (capability in values) {
            val known = capability in PluginManifest.KNOWN_CAPABILITIES || capability == COMMANDS_CAPABILITY
            if (!known) {
                reader.error(path, "unknown capability '$capability'")
            }
            if (!seen.add(capability)) {
                reader.error(path, "duplicate capability '$capability'")
            }
        }
        return values
    }

    private fun readCommands(root: JsonObject, reader: FieldReader): Map<String, PluginCommand> {
        val element = root.get("commands") ?: return emptyMap()
        if (element !is JsonObject) {
            reader.error("$ROOT:commands", "commands must be an object of command objects")
            return emptyMap()
        }
        val commands = LinkedHashMap<String, PluginCommand>()
        for ((name, value) in element.entrySet()) {
            readCommand(name, value, reader)?.let { commands[name] = it }
        }
        return commands
    }

    private fun readCommand(
        name: String,
        element: JsonElement,
        reader: FieldReader,
    ): PluginCommand? {
        val path = "commands:$name"
        if (element !is JsonObject) {
            reader.error(path, "command must be a JSON object")
            return null
        }
        for (key in element.keySet()) {
            if (key !in COMMAND_KEYS) {
                reader.error(path, "unknown key '$key'")
            }
        }
        val argv = readArgv(element, path, reader)
        val timeoutMs = readCommandTimeout(element, path, reader)
        val outputsElement = element.get("outputs")
        val outputs = when {
            outputsElement == null -> emptyList()
            outputsElement is JsonArray -> reader.stringArray(outputsElement, path, "outputs")
            else -> {
                reader.error(path, "outputs must be an array of strings")
                emptyList()
            }
        }
        var workdir = reader.string(element, "workdir", path) ?: DEFAULT_WORKDIR
        workdirProblem(workdir)?.let { problem ->
            reader.error(path, problem)
            workdir = DEFAULT_WORKDIR
        }
        if (argv == null || timeoutMs == null) {
            return null
        }
        return PluginCommand(argv = argv, workdir = workdir, timeoutMs = timeoutMs, outputs = outputs)
    }

    private fun readArgv(obj: JsonObject, path: String, reader: FieldReader): List<String>? {
        val element = obj.get("argv")
        if (element == null) {
            reader.error(path, "argv is required")
            return null
        }
        if (element !is JsonArray) {
            reader.error(path, "argv must be a non-empty array of strings")
            return null
        }
        if (element.size() == 0) {
            reader.error(path, "argv must be a non-empty array of strings")
            return null
        }
        return reader.stringArray(element, path, "argv")
    }

    private fun workdirProblem(workdir: String): String? {
        if (workdir.isBlank()) {
            return "workdir must not be blank"
        }
        val traverses = workdir.split('/', '\\').any { it == ".." }
        if (workdir.startsWith("/") || workdir.startsWith("\\") || traverses) {
            return "workdir must be a relative path inside the plugin directory"
        }
        return null
    }

    private fun readCommandTimeout(
        obj: JsonObject,
        path: String,
        reader: FieldReader,
    ): Long? {
        val raw = obj.get("timeoutMs")
        val numeric = reader.long(raw)
        val timeoutMs = numeric?.takeIf { it in PluginCommand.MIN_TIMEOUT_MS..PluginCommand.MAX_TIMEOUT_MS }
        if (timeoutMs != null) {
            return timeoutMs
        }
        val range = "${PluginCommand.MIN_TIMEOUT_MS}..${PluginCommand.MAX_TIMEOUT_MS}"
        val problem = when {
            raw == null -> "timeoutMs is required"
            numeric == null -> "timeoutMs must be a number"
            else -> "timeoutMs $numeric is outside $range"
        }
        reader.error(path, problem)
        return null
    }

    private fun checkPayloads(provides: List<String>, root: JsonObject, reader: FieldReader) {
        for (capability in PluginManifest.KNOWN_CAPABILITIES) {
            val listed = capability in provides
            val present = root.has(capability)
            if (listed && !present) {
                reader.error("$ROOT:$capability", "'$capability' is listed in provides but its payload is missing")
            }
            if (present && !listed) {
                reader.error("$ROOT:$capability", "payload '$capability' is present but not listed in provides")
            }
        }
        if (COMMANDS_CAPABILITY in provides) {
            reader.error("$ROOT:$COMMANDS_CAPABILITY", "commands is declared by the commands key, not by provides")
        }
    }

    private companion object {
        const val ROOT = "plugin.json"
        const val DEFAULT_WORKDIR = "."
        const val COMMANDS_CAPABILITY = "commands"
        const val MAX_MANIFEST_BYTES: Long = 2L * 1024L * 1024L
        const val MAX_NAME_LENGTH = 80
        val COMMAND_KEYS: Set<String> = setOf("argv", "workdir", "timeoutMs", "outputs")
    }
}

/**
 * Shared field readers for [ManifestParser]. Every violation is appended to [issues] so the caller
 * can keep walking the document and report all problems in one pass.
 */
private class FieldReader(private val issues: MutableList<ValidationIssue>) {

    /** Appends an error [message] at [path]. */
    fun error(path: String, message: String) {
        issues += issue(path, message)
    }

    /** Reads [field] of [obj] as a string, applying the checks selected by [flags]. */
    fun string(
        obj: JsonObject,
        field: String,
        path: String,
        flags: StringFlags = StringFlags.OPTIONAL,
    ): String? {
        val element = obj.get(field)
        if (element == null) {
            if (flags.required) {
                error(path, "$field is required")
            }
            return null
        }
        if (element !is JsonPrimitive || !element.isString) {
            error(path, "$field must be a string")
            return null
        }
        val value = element.asString
        if (flags.nonBlank && value.isBlank()) {
            error(path, "$field must not be blank")
            return null
        }
        return value
    }

    /** Reads every element of [array] as a string, reporting the index of any other type. */
    fun stringArray(array: JsonArray, path: String, label: String): List<String> {
        val values = mutableListOf<String>()
        array.forEachIndexed { index, element ->
            if (element is JsonPrimitive && element.isString) {
                values += element.asString
            } else {
                error(path, "$label[$index] must be a string")
            }
        }
        return values
    }

    /** Reads [element] as an integral number that still fits in a [Long]. */
    fun long(element: JsonElement?): Long? {
        val primitive = element as? JsonPrimitive ?: return null
        if (!primitive.isNumber) {
            return null
        }
        val value = primitive.asDouble
        if (!value.isFinite() || value != floor(value)) {
            return null
        }
        if (value < Long.MIN_VALUE.toDouble() || value > Long.MAX_VALUE.toDouble()) {
            return null
        }
        return value.toLong()
    }
}

/** The checks [FieldReader.string] applies after the type check. */
private data class StringFlags(val required: Boolean, val nonBlank: Boolean) {
    companion object {
        val OPTIONAL: StringFlags = StringFlags(required = false, nonBlank = false)
        val REQUIRED_NON_BLANK: StringFlags = StringFlags(required = true, nonBlank = true)
    }
}

private fun issue(path: String, message: String): ValidationIssue =
    ValidationIssue(Severity.ERROR, path, message)
