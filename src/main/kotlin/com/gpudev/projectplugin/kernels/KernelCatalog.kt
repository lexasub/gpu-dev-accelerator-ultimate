/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.kernels

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.util.regex.PatternSyntaxException

/**
 * The parsed `data/kernels.json` payload: source globs, artifact globs and ordered name patterns.
 *
 * Matching uses [Regex.containsMatchIn] on the full name first, then on a [simpleName] fallback
 * (namespace, return type, template arguments and parameter list stripped). The first pattern in
 * declaration order wins.
 */
class KernelCatalog(
    val sources: List<String>,
    val artifacts: List<String>,
    val patterns: List<KernelPattern>
) {

    /** Returns the source and pattern index of the first matching pattern, or `null` if none matches. */
    fun match(kernelName: String): KernelMatch? {
        if (kernelName.isBlank()) return null
        for (candidate in candidateNames(kernelName)) {
            val index = patterns.indexOfFirst { it.matches(candidate) }
            if (index >= 0) return KernelMatch(patterns[index].source, index)
        }
        return null
    }

    companion object {
        /** Parses [text]. Any syntax, type or schema problem yields [KernelCatalogResult.Failed]. */
        fun parse(text: String): KernelCatalogResult {
            val element = parseElement(text)
                ?: return KernelCatalogResult.Failed(listOf("kernels payload is not valid JSON"))
            val payload = element as? JsonObject
                ?: return KernelCatalogResult.Failed(listOf("kernels payload must be a JSON object"))
            val errors = mutableListOf<String>()
            val sources = readStringArray(payload, "sources", errors)
            val artifacts = readStringArray(payload, "artifacts", errors)
            val patterns = readPatterns(payload, errors)
            if (errors.isNotEmpty()) return KernelCatalogResult.Failed(errors.toList())
            return KernelCatalogResult.Ok(KernelCatalog(sources, artifacts, patterns))
        }

        private fun parseElement(text: String): JsonElement? {
            if (text.isBlank()) return null
            return try {
                JsonParser.parseString(text)
            } catch (_: JsonParseException) {
                null
            } catch (_: StackOverflowError) {
                null
            }
        }

        private fun readStringArray(
            payload: JsonObject,
            key: String,
            errors: MutableList<String>
        ): List<String> {
            val array = payload.get(key)?.takeIf { it.isJsonArray }?.asJsonArray
            if (array == null) {
                errors += "$key: must be an array of non-blank strings"
                return emptyList()
            }
            val values = mutableListOf<String>()
            for ((index, element) in array.withIndex()) {
                val value = stringOrNull(element)
                if (value.isNullOrBlank()) {
                    errors += "$key[$index]: must be a non-blank string"
                } else {
                    values += value
                }
            }
            return values
        }

        private fun readPatterns(payload: JsonObject, errors: MutableList<String>): List<KernelPattern> {
            val array = payload.get("patterns")?.takeIf { it.isJsonArray }?.asJsonArray
            if (array == null) {
                errors += "patterns: must be an array of pattern objects"
                return emptyList()
            }
            val patterns = mutableListOf<KernelPattern>()
            for ((index, element) in array.withIndex()) {
                val pattern = readPattern(index, element, errors)
                if (pattern != null) patterns += pattern
            }
            return patterns
        }

        private fun readPattern(
            index: Int,
            element: JsonElement,
            errors: MutableList<String>
        ): KernelPattern? {
            val obj = element.takeIf { it.isJsonObject }?.asJsonObject
            if (obj == null) {
                errors += "patterns[$index]: must be an object"
                return null
            }
            val regex = stringOrNull(obj.get("regex"))
            val source = stringOrNull(obj.get("source"))
            if (regex.isNullOrBlank()) errors += "patterns[$index].regex: must be a non-blank string"
            if (source.isNullOrBlank()) errors += "patterns[$index].source: must be a non-blank string"
            if (regex.isNullOrBlank() || source.isNullOrBlank()) return null
            val compiled = compileRegex(regex)
            if (compiled == null) {
                errors += "patterns[$index].regex: invalid regex '$regex'"
                return null
            }
            return KernelPattern(regex, source, compiled)
        }

        private fun compileRegex(regex: String): Regex? = try {
            Regex(regex)
        } catch (_: PatternSyntaxException) {
            null
        }

        private fun stringOrNull(element: JsonElement?): String? =
            element?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
    }
}

/** One compiled kernel-name pattern. */
class KernelPattern internal constructor(
    val regex: String,
    val source: String,
    private val compiled: Regex
) {
    fun matches(name: String): Boolean = compiled.containsMatchIn(name)
}

/** The winning pattern for a kernel name: [patternIndex] is the 0-based position in the payload. */
data class KernelMatch(val source: String, val patternIndex: Int)

/** Result of [KernelCatalog.parse]; failures list every schema error found. */
sealed interface KernelCatalogResult {
    data class Ok(val catalog: KernelCatalog) : KernelCatalogResult
    data class Failed(val errors: List<String>) : KernelCatalogResult
}

/**
 * Derives a simple kernel name from a canonical (demangled) one by removing the parameter list,
 * template arguments and enclosing scope/return type. For example
 * `void ns::my_kernel<float, 8>(Params const&)` becomes `my_kernel`.
 */
internal fun simpleName(name: String): String {
    val head = stripTemplateArgs(name.substringBefore('(').trim())
    return head.substringAfterLast("::").substringAfterLast(' ').trim()
}

private fun candidateNames(kernelName: String): List<String> {
    val full = kernelName.trim()
    val simple = simpleName(full)
    return if (simple.isEmpty() || simple == full) listOf(full) else listOf(full, simple)
}

private fun stripTemplateArgs(name: String): String {
    val start = name.indexOf('<')
    if (start < 0) return name
    var depth = 0
    for (index in start until name.length) {
        if (name[index] == '<') depth++
        if (name[index] == '>' && --depth == 0) {
            return (name.substring(0, start) + name.substring(index + 1)).trim()
        }
    }
    return name.substring(0, start).trim()
}
