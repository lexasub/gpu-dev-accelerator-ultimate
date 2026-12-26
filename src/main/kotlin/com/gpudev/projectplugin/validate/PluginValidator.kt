/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.validate

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.gpudev.projectplugin.load.CommandTemplate
import com.gpudev.projectplugin.load.PluginDirectory
import com.gpudev.projectplugin.manifest.ManifestParseResult
import com.gpudev.projectplugin.manifest.ManifestParser
import com.gpudev.projectplugin.manifest.PluginCommand
import com.gpudev.projectplugin.manifest.PluginId
import com.gpudev.projectplugin.manifest.PluginManifest
import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import com.gpudev.projectplugin.presets.PresetCatalog
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.regex.PatternSyntaxException

/**
 * The executable form of the plugin contract: reads `plugin.json`, checks the manifest and every
 * declared capability payload, and reports each problem as a [ValidationIssue].
 *
 * Nothing here throws. A missing or broken manifest stops the run early, because every later check
 * needs the parsed manifest; a broken payload only skips that payload.
 */
class PluginValidator {

    fun validate(pluginDir: Path): ValidationReport {
        val issues = mutableListOf<ValidationIssue>()
        try {
            val directory = PluginDirectory(pluginDir)
            val manifest = readManifest(directory, issues) ?: return ValidationReport(issues.toList())
            validateFields(manifest, issues)
            validateProvides(manifest, issues)
            validatePayloadPaths(directory, manifest, issues)
            for ((name, command) in manifest.commands) {
                validateCommand(directory, name, command, issues)
            }
            manifest.kernels?.takeIf { it.isNotBlank() }?.let { validateKernels(directory, it, issues) }
            manifest.presets?.takeIf { it.isNotBlank() }?.let { validatePresets(directory, it, issues) }
            manifest.transport?.takeIf { it.isNotBlank() }?.let { validateTransport(directory, it, issues) }
        } catch (failure: Exception) {
            issues += error(MANIFEST_PATH, "validation aborted: ${failure.message ?: "unexpected error"}")
        }
        return ValidationReport(issues.toList())
    }

    private fun readManifest(
        directory: PluginDirectory,
        issues: MutableList<ValidationIssue>
    ): PluginManifest? {
        val manifestPath = directory.manifestPath()
        if (manifestPath == null) {
            val lexical = runCatching {
                directory.root.toAbsolutePath().normalize().resolve(PluginManifest.FILE_NAME)
            }.getOrNull()
            val exists = lexical != null && Files.exists(lexical, LinkOption.NOFOLLOW_LINKS)
            issues += error(
                MANIFEST_PATH,
                if (exists) {
                    "plugin manifest escapes the plugin directory or is not a readable regular file"
                } else {
                    "cannot read plugin.json: no such file"
                }
            )
            return null
        }
        return when (val result = ManifestParser().parseFile(manifestPath)) {
            is ManifestParseResult.Ok -> result.manifest
            is ManifestParseResult.Failed -> {
                issues += result.issues
                null
            }
        }
    }

    private fun validateFields(manifest: PluginManifest, issues: MutableList<ValidationIssue>) {
        if (!PluginId.isValid(manifest.id)) {
            issues += error("$MANIFEST_PATH:id", "id must match ${PluginId.PATTERN.pattern}")
        }
        if (manifest.name.length !in 1..MAX_NAME_LENGTH) {
            issues += error("$MANIFEST_PATH:name", "name must be 1..$MAX_NAME_LENGTH characters")
        }
        if (manifest.apiVersion != PluginManifest.API_VERSION) {
            issues += error(
                "$MANIFEST_PATH:apiVersion",
                "apiVersion ${manifest.apiVersion} is not supported, expected ${PluginManifest.API_VERSION}"
            )
        }
    }

    private fun validateProvides(manifest: PluginManifest, issues: MutableList<ValidationIssue>) {
        val seen = mutableSetOf<String>()
        for (capability in manifest.provides) {
            when {
                capability == COMMANDS_CAPABILITY ->
                    issues += error("$MANIFEST_PATH:provides", "commands is declared by the commands key, not by provides")
                capability !in PluginManifest.KNOWN_CAPABILITIES ->
                    issues += error("$MANIFEST_PATH:provides", "unknown capability '$capability'")
                !seen.add(capability) ->
                    issues += error("$MANIFEST_PATH:provides", "duplicate capability '$capability'")
            }
        }
        for (capability in PluginManifest.KNOWN_CAPABILITIES) {
            val payload = when (capability) {
                "kernels" -> manifest.kernels
                "presets" -> manifest.presets
                else -> manifest.transport
            }
            val listed = capability in manifest.provides
            if (listed && payload.isNullOrBlank()) {
                issues += error(
                    "$MANIFEST_PATH:$capability",
                    "'$capability' is listed in provides but has no payload path"
                )
            }
            if (!listed && !payload.isNullOrBlank()) {
                issues += error(
                    "$MANIFEST_PATH:$capability",
                    "payload '$capability' is set but '$capability' is missing from provides"
                )
            }
        }
    }

    private fun validatePayloadPaths(
        directory: PluginDirectory,
        manifest: PluginManifest,
        issues: MutableList<ValidationIssue>
    ) {
        for (relative in listOfNotNull(manifest.kernels, manifest.presets, manifest.transport)) {
            if (relative.isNotBlank()) {
                checkReferencedPath(directory, relative, issues)
            }
        }
    }

    private fun checkReferencedPath(
        directory: PluginDirectory,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        val requested = try {
            Path.of(relative.trim())
        } catch (failure: InvalidPathException) {
            issues += error(relative, "path is not usable: ${failure.reason}")
            return
        }
        if (requested.isAbsolute) {
            issues += error(relative, "path must be relative")
            return
        }
        if (directory.resolve(relative) != null) {
            return
        }
        val root = directory.root.toAbsolutePath().normalize()
        val lexical = runCatching { root.resolve(requested).normalize() }.getOrNull()
        val escapes = lexical == null || !lexical.startsWith(root) ||
            Files.exists(lexical, LinkOption.NOFOLLOW_LINKS)
        issues += if (escapes) {
            error(relative, "path escapes the plugin directory")
        } else {
            error(relative, "file not found")
        }
    }

    /**
     * Validates one command. Command name errors are reported at `plugin.json:commands`; issues
     * in the command body are reported at `commands:<name>`.
     */
    private fun validateCommand(
        directory: PluginDirectory,
        name: String,
        command: PluginCommand,
        issues: MutableList<ValidationIssue>
    ) {
        if (name.isBlank()) {
            issues += error("$MANIFEST_PATH:commands", "command name must not be blank")
        } else if (!COMMAND_NAME_PATTERN.matches(name)) {
            issues += error(
                "$MANIFEST_PATH:commands",
                "command name '$name' must match ${COMMAND_NAME_PATTERN.pattern}"
            )
        }
        val path = "commands:$name"
        if (command.timeoutMs !in PluginCommand.MIN_TIMEOUT_MS..PluginCommand.MAX_TIMEOUT_MS) {
            issues += error(
                path,
                "timeoutMs ${command.timeoutMs} is outside " +
                    "${PluginCommand.MIN_TIMEOUT_MS}..${PluginCommand.MAX_TIMEOUT_MS}"
            )
        }
        if (command.argv.isEmpty()) {
            issues += error(path, "argv must not be empty")
        }
        validateWorkdir(directory, path, command.workdir, issues)
        validateOutputs(path, command.outputs, issues)
        val unknown = CommandTemplate.placeholders(command.argv) - CommandTemplate.ALLOWED_PLACEHOLDERS
        for (placeholder in unknown) {
            issues += error(path, "unknown placeholder '{$placeholder}'")
        }
    }

    private fun loadPayload(
        directory: PluginDirectory,
        relative: String,
        issues: MutableList<ValidationIssue>
    ): JsonObject? {
        if (directory.resolve(relative) == null) {
            return null
        }
        val text = directory.readText(relative)
        if (text == null) {
            issues += error(relative, "file cannot be read")
            return null
        }
        val root = try {
            JsonParser.parseString(text)
        } catch (failure: Throwable) {
            val detail = when (failure) {
                is JsonParseException -> failure.message ?: "syntax error"
                is StackOverflowError -> "too deeply nested"
                else -> failure.message ?: failure::class.java.simpleName
            }
            issues += error(relative, "invalid JSON: $detail")
            return null
        }
        if (!root.isJsonObject) {
            issues += error(relative, "payload must be a JSON object")
            return null
        }
        return root.asJsonObject
    }

    private fun warnUnknownKeys(
        payload: JsonObject,
        known: Set<String>,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        for (key in payload.keySet() - known) {
            issues += ValidationIssue(Severity.WARNING, "$relative:$key", "unknown key '$key'")
        }
    }

    private fun validateKernels(
        directory: PluginDirectory,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        val payload = loadPayload(directory, relative, issues) ?: return
        warnUnknownKeys(payload, KERNEL_KEYS, relative, issues)
        for (key in KERNEL_ARRAY_KEYS) {
            val array = payload.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
            if (array == null) {
                issues += error("$relative:$key", "must be an array of non-blank strings")
                continue
            }
            for ((index, element) in array.withIndex()) {
                if (jsonString(element).isNullOrBlank()) {
                    issues += error("$relative:$key[$index]", "must be a non-blank string")
                }
            }
        }
        val patterns = payload.get("patterns")?.takeIf { it.isJsonArray }?.asJsonArray
        if (patterns == null) {
            issues += error("$relative:patterns", "must be an array of pattern objects")
            return
        }
        for ((index, element) in patterns.withIndex()) {
            val pattern = element.takeIf { it.isJsonObject }?.asJsonObject
            if (pattern == null) {
                issues += error("$relative:patterns[$index]", "must be an object")
                continue
            }
            val regex = jsonString(pattern.get("regex"))
            if (regex.isNullOrBlank()) {
                issues += error("$relative:patterns[$index].regex", "must be a non-blank string")
            } else {
                try {
                    Regex(regex)
                } catch (failure: PatternSyntaxException) {
                    issues += error(
                        "$relative:patterns[$index].regex",
                        "invalid regex '$regex': ${failure.description}"
                    )
                }
            }
            if (jsonString(pattern.get("source")).isNullOrBlank()) {
                issues += error("$relative:patterns[$index].source", "must be a non-blank string")
            }
        }
    }

    private fun validatePresets(
        directory: PluginDirectory,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        val payload = loadPayload(directory, relative, issues) ?: return
        warnUnknownKeys(payload, PRESET_KEYS, relative, issues)
        val runIds = mutableSetOf<String>()
        for (group in PRESET_GROUPS) {
            val ids = validatePresetGroup(payload, group, relative, issues)
            if (group == RUNS) {
                runIds += ids
            }
        }
        validateProfilerTargets(payload, runIds, relative, issues)
    }

    /**
     * Checks one preset group (`runs` or `profilers`): required fields, unique ids, the tool name
     * and group-specific optional fields. Returns the declared ids.
     */
    private fun validatePresetGroup(
        payload: JsonObject,
        group: String,
        relative: String,
        issues: MutableList<ValidationIssue>
    ): Set<String> {
        val array = payload.get(group)?.takeIf { it.isJsonArray }?.asJsonArray
        if (array == null) {
            issues += error("$relative:$group", "must be an array of preset objects")
            return emptySet()
        }
        val ids = mutableSetOf<String>()
        for ((index, element) in array.withIndex()) {
            val preset = element.takeIf { it.isJsonObject }?.asJsonObject
            val path = "$relative:$group[$index]"
            if (preset == null) {
                issues += error(path, "must be an object")
                continue
            }
            val id = jsonString(preset.get("id"))
            if (id.isNullOrBlank()) {
                issues += error("$path.id", "must be a non-blank string")
            } else if (!ids.add(id)) {
                issues += error("$path.id", "duplicate preset id '$id'")
            }
            val required = if (group == RUNS) "program" else "target"
            if (jsonString(preset.get(required)).isNullOrBlank()) {
                issues += error("$path.$required", "must be a non-blank string")
            }
            val tool = jsonString(preset.get("tool"))
            if (group == PROFILERS && (tool == null || tool !in PROFILER_TOOLS)) {
                issues += error("$path.tool", "tool must be 'ncu' or 'nsys'")
            }
            if (group == RUNS) {
                validateRunPresetFields(preset, path, issues)
            } else {
                validateProfilerPresetFields(preset, path, issues)
            }
        }
        return ids
    }

    private fun validateTransport(
        directory: PluginDirectory,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        val payload = loadPayload(directory, relative, issues) ?: return
        warnUnknownKeys(payload, TRANSPORT_KEYS, relative, issues)
        validateRoles(payload, relative, issues)
        val budget = payload.get("budget")?.takeIf { it.isJsonObject }?.asJsonObject
        if (budget == null) {
            issues += error("$relative:budget", "must be an object of non-blank strings")
        } else {
            for ((key, value) in budget.entrySet()) {
                val regex = jsonString(value)
                if (regex.isNullOrBlank()) {
                    issues += error("$relative:budget.$key", "must be a non-blank string")
                    continue
                }
                try {
                    Regex(regex)
                } catch (failure: PatternSyntaxException) {
                    issues += error("$relative:budget.$key", "invalid regex '$regex': ${failure.description}")
                }
            }
        }
        validateTransportMeta(payload, relative, issues)
    }

    /** Checks the `roles` array: every role must be an object with a non-blank `id` and `host`. */
    private fun validateRoles(
        payload: JsonObject,
        relative: String,
        issues: MutableList<ValidationIssue>
    ) {
        val roles = payload.get("roles")?.takeIf { it.isJsonArray }?.asJsonArray
        if (roles == null) {
            issues += error("$relative:roles", "must be an array of role objects")
            return
        }
        for ((index, element) in roles.withIndex()) {
            val role = element.takeIf { it.isJsonObject }?.asJsonObject
            if (role == null) {
                issues += error("$relative:roles[$index]", "must be an object")
                continue
            }
            if (jsonString(role.get("id")).isNullOrBlank()) {
                issues += error("$relative:roles[$index].id", "must be a non-blank string")
            }
            if (jsonString(role.get("host")).isNullOrBlank()) {
                issues += error("$relative:roles[$index].host", "must be a non-blank string")
            }
        }
    }

    private companion object {
        const val MANIFEST_PATH = "plugin.json"
        const val COMMANDS_CAPABILITY = "commands"
        const val MAX_NAME_LENGTH = 80
        const val RUNS = "runs"
        const val PROFILERS = "profilers"

        val KERNEL_KEYS = setOf("sources", "artifacts", "patterns")
        val KERNEL_ARRAY_KEYS = listOf("sources", "artifacts")
        val PRESET_GROUPS = listOf(RUNS, PROFILERS)
        val PRESET_KEYS = setOf("runs", "profilers")
        val PROFILER_TOOLS = setOf("ncu", "nsys")
        // dataPathCidr/managementCidr are legacy keys: accepted silently, ignored by the IDE.
        val TRANSPORT_KEYS = setOf(
            "roles", "budget", "transport", "dataPathCidr", "managementCidr"
        )
    }
}

/** Command names are lowercase kebab-case, 2 to 64 characters. */
private val COMMAND_NAME_PATTERN = Regex("[a-z0-9][a-z0-9-]{1,63}")

/** A JSON string value, or `null` when the element is missing, null or a non-string primitive. */
private fun jsonString(element: JsonElement?): String? =
    element?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

private val TRANSPORT_META_KEYS = setOf("kind", "source", "destination")

/** Optional `transport` object describing what carries the KV blocks (`kind`/`source`/`destination`). */
private fun validateTransportMeta(
    payload: JsonObject,
    relative: String,
    issues: MutableList<ValidationIssue>
) {
    if (!payload.has("transport")) return
    val meta = payload.get("transport")?.takeIf { it.isJsonObject }?.asJsonObject
    if (meta == null) {
        issues += error("$relative:transport", "must be an object with kind/source/destination strings")
        return
    }
    for (key in meta.keySet() - TRANSPORT_META_KEYS) {
        issues += ValidationIssue(Severity.WARNING, "$relative:transport:$key", "unknown key '$key'")
    }
    for (key in TRANSPORT_META_KEYS) {
        if (meta.has(key) && jsonString(meta.get(key)).isNullOrBlank()) {
            issues += error("$relative:transport.$key", "must be a non-blank string")
        }
    }
}

private fun error(path: String, message: String): ValidationIssue =
    ValidationIssue(Severity.ERROR, path, message)

private fun validateRunPresetFields(
    preset: JsonObject,
    path: String,
    issues: MutableList<ValidationIssue>
) {
    if (preset.has("args")) validatePresetArgs(preset, path, issues)
    if (preset.has("cwd") && jsonString(preset.get("cwd")).isNullOrBlank()) {
        issues += error("$path.cwd", "cwd must be a non-blank string")
    }
}


private fun validatePresetArgs(
    preset: JsonObject,
    path: String,
    issues: MutableList<ValidationIssue>
) {
    val args = preset.get("args")?.takeIf { it.isJsonArray }?.asJsonArray
    if (args == null) {
        issues += error("$path.args", "args must be an array of strings")
        return
    }
    for ((index, element) in args.withIndex()) {
        if (jsonString(element).isNullOrBlank()) {
            issues += error("$path.args[$index]", "args[$index] must be a non-blank string")
        }
    }
}

private fun validateProfilerPresetFields(
    preset: JsonObject,
    path: String,
    issues: MutableList<ValidationIssue>
) {
    for (key in PresetCatalog.PROFILER_OPTION_KEYS) {
        if (preset.has(key) && jsonString(preset.get(key)).isNullOrBlank()) {
            issues += error("$path.$key", "$key must be a non-blank string")
        }
    }
}

private fun validateProfilerTargets(
    payload: JsonObject,
    runIds: Set<String>,
    relative: String,
    issues: MutableList<ValidationIssue>
) {
    val profilers = payload.get("profilers")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
    for ((index, element) in profilers.withIndex()) {
        val profiler = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
        val target = jsonString(profiler.get("target"))
        if (!target.isNullOrBlank() && target !in runIds) {
            issues += error(
                "$relative:profilers[$index].target",
                "target '$target' references an unknown run id"
            )
        }
    }
}

private fun validateWorkdir(
    directory: PluginDirectory,
    path: String,
    workdir: String,
    issues: MutableList<ValidationIssue>
) {
    if (workdir.isBlank()) {
        issues += error(path, "workdir must not be blank")
        return
    }
    val parsed = try {
        Path.of(workdir)
    } catch (failure: InvalidPathException) {
        issues += error(path, "workdir is not a usable path: ${failure.reason}")
        return
    }
    if (parsed.isAbsolute || parsed.normalize().startsWith("..")) {
        issues += error(path, "workdir must be a relative path inside the plugin directory")
        return
    }
    val resolved = directory.resolve(workdir)
    if (resolved == null || !Files.isDirectory(resolved)) {
        issues += error(path, "workdir must resolve to an existing directory inside the plugin directory")
    }
}

private fun validateOutputs(path: String, outputs: List<String>, issues: MutableList<ValidationIssue>) {
    val seen = mutableSetOf<String>()
    for (output in outputs) {
        when {
            output.isBlank() -> issues += error(path, "output name must not be blank")
            output == "." || output == ".." ->
                issues += error(path, "output '$output' must be a file name, not a directory reference")
            output.contains('/') || output.contains('\\') ->
                issues += error(path, "output '$output' must be a file name without path separators")
            !seen.add(output) -> issues += error(path, "duplicate output '$output'")
        }
    }
}
