/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.gpudev.projectplugin.manifest.PluginCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Guards the shipped skeleton: every template file must be packaged, the manifest and payloads must
 * parse as JSON, and nothing may leak a real project or a real address. Resources are resolved from
 * the test classpath, so the test never depends on the checkout layout.
 */
class TemplateResourcesTest {
    @Test
    fun `every template file is packaged`() {
        TEMPLATE_FILES.forEach { name ->
            assertNotNull(read(name), "missing template resource $name")
        }
    }

    @Test
    fun `manifest declares the documented fields`() {
        val manifest = parseObject("plugin.json")
        assertEquals("example", manifest.get("id").asString)
        assertEquals("Example project plugin", manifest.get("name").asString)
        assertEquals(1, manifest.get("apiVersion").asInt)
        assertEquals(">=2026.10", manifest.get("requiresGpuDev").asString)

        val provides = manifest.getAsJsonArray("provides").map { it.asString }
        assertEquals(setOf("kernels", "presets", "transport"), provides.toSet())
        assertFalse(provides.contains("commands"), "commands is declared by the commands key, not by provides")
        assertEquals(provides.size, provides.toSet().size, "duplicate capability")
        provides.forEach { capability ->
            val payload = manifest.get(capability)?.asString
            assertNotNull(payload, "capability $capability has no payload key")
            assertNotNull(read(payload!!), "manifest points at missing payload $payload")
        }
    }

    @Test
    fun `hello command runs the example script with python3`() {
        val commands = parseObject("plugin.json").getAsJsonObject("commands")
        val hello = commands.getAsJsonObject("hello")
        val argv = hello.getAsJsonArray("argv").map { it.asString }
        assertTrue(argv.contains("python3"), "hello must call python3: $argv")
        assertTrue(argv.any { it.endsWith("scripts/example.py") }, "hello must call the example script")
        assertTrue(argv.any { it.contains("{plugin}") }, "hello must use the {plugin} placeholder")
        assertEquals(5000L, hello.get("timeoutMs").asLong)
    }

    @Test
    fun `transport-report command matches the real command contract`() {
        val commands = parseObject("plugin.json").getAsJsonObject("commands")
        val command = commands.getAsJsonObject("transport-report")
        assertNotNull(command, "manifest must declare the transport-report command")

        val argv = command.getAsJsonArray("argv").map { it.asString }
        assertTrue(argv.contains("python3"), "transport-report must call python3: $argv")
        assertTrue(
            argv.any { it.endsWith("scripts/example_transport.py") },
            "transport-report must call example_transport.py: $argv"
        )
        assertTrue(argv.contains("{log}"), "transport-report must pass the {log} placeholder: $argv")
        assertTrue(argv.contains("{out}"), "transport-report must pass the {out} placeholder: $argv")

        val timeout = command.get("timeoutMs").asLong
        assertTrue(
            timeout in PluginCommand.MIN_TIMEOUT_MS..PluginCommand.MAX_TIMEOUT_MS,
            "transport-report timeoutMs $timeout is outside " +
                "${PluginCommand.MIN_TIMEOUT_MS}..${PluginCommand.MAX_TIMEOUT_MS}"
        )

        val outputs = command.getAsJsonArray("outputs").map { it.asString }
        assertEquals(listOf("transport-report.json"), outputs)
    }

    @Test
    fun `kernel payload lists sources artifacts and compiling patterns`() {
        val kernels = parseObject("data/kernels.json")
        assertEquals(2, kernels.getAsJsonArray("sources").size())
        assertEquals(1, kernels.getAsJsonArray("artifacts").size())
        val patterns = kernels.getAsJsonArray("patterns")
        assertTrue(patterns.size() >= 2, "expected at least two patterns")
        patterns.forEach { element ->
            val pattern = element.asJsonObject
            Regex(pattern.get("regex").asString)
            val source = pattern.get("source").asString
            assertTrue(source.isNotBlank())
            assertFalse(source.startsWith("/"), "pattern source must be relative: $source")
        }
    }

    @Test
    fun `preset payload has one run and an ncu and nsys profiler`() {
        val presets = parseObject("data/presets.json")
        val runs = presets.getAsJsonArray("runs").map { it.asJsonObject }
        assertEquals(1, runs.size)
        runs.forEach { run ->
            assertTrue(run.get("program").asString.isNotBlank())
            assertFalse(run.get("program").asString.startsWith("/"), "program must be relative")
        }
        val profilers = presets.getAsJsonArray("profilers").map { it.asJsonObject }
        assertEquals(2, profilers.size)
        assertEquals(setOf("ncu", "nsys"), profilers.map { it.get("tool").asString }.toSet())
        val ids = (runs + profilers).map { it.get("id").asString }
        assertEquals(ids.size, ids.toSet().size, "preset ids must be unique")
    }

    @Test
    fun `transport payload has roles budget and cidr placeholders`() {
        val transport = parseObject("data/transport.json")
        val roles = transport.getAsJsonArray("roles").map { it.asJsonObject }
        assertEquals(2, roles.size)
        roles.forEach { role ->
            assertTrue(role.get("id").asString.isNotBlank())
            assertTrue(role.get("host").asString.isNotBlank())
        }
        val budget = transport.getAsJsonObject("budget")
        assertTrue(budget.size() >= 3, "expected several budget patterns")
        budget.entrySet().forEach { entry ->
            val regex = Regex(entry.value.asString)
            assertTrue(regex.pattern.contains("(?<"), "budget pattern ${entry.key} uses no named group")
        }
        val meta = transport.getAsJsonObject("transport")
        assertEquals("vram->net->vram", meta.get("kind").asString)
        assertTrue(meta.get("source").asString.isNotBlank())
        assertTrue(meta.get("destination").asString.isNotBlank())
    }

    @Test
    fun `example script stands alone`() {
        val script = readRequired("scripts/example.py")
        assertTrue(script.isNotBlank(), "example.py is empty")
        assertTrue(script.startsWith("#!/usr/bin/env python3"), "example.py lost its shebang")
        assertTrue(script.contains("import json"), "example.py must print JSON")
        assertTrue(script.contains("\"message\""), "example.py must emit a message key")
        assertTrue(script.contains("return 2") || script.contains("sys.exit(2)"), "unknown args must exit 2")
        script.lines().drop(1).forEach { line ->
            assertNull(absolutePathIn(line), "absolute path in example.py: $line")
        }
    }

    @Test
    fun `transport report script matches the command contract`() {
        val script = readRequired("scripts/example_transport.py")
        assertTrue(script.isNotBlank(), "example_transport.py is empty")
        assertTrue(script.startsWith("#!/usr/bin/env python3"), "example_transport.py lost its shebang")
        assertTrue(script.contains("--log"), "example_transport.py must accept --log")
        assertTrue(script.contains("--out"), "example_transport.py must accept --out")
        assertTrue(SCHEMA_ONE.containsMatchIn(script), "example_transport.py must emit schema 1")
        script.lines().drop(1).forEach { line ->
            assertNull(absolutePathIn(line), "absolute path in example_transport.py: $line")
        }
    }

    @Test
    fun `no template file names a real project or a real address`() {
        TEMPLATE_FILES.forEach { name ->
            val text = readRequired(name)
            assertFalse(text.contains("dissagr", ignoreCase = true), "$name names a real project")
            assertNull(realIpv4In(text), "$name contains a real IP address")
        }
    }

    private fun parseObject(name: String): JsonObject {
        val text = readRequired(name)
        val parsed = JsonParser.parseString(text)
        assertTrue(parsed.isJsonObject, "$name is not a JSON object")
        return parsed.asJsonObject
    }

    private fun readRequired(name: String): String {
        val text = read(name)
        assertNotNull(text, "missing template resource $name")
        return requireNotNull(text)
    }

    private fun read(name: String): String? =
        javaClass.getResource("$TEMPLATE_ROOT/$name")?.readText()

    private fun absolutePathIn(line: String): String? =
        ABSOLUTE_PATH.find(line)?.value

    private fun realIpv4In(text: String): String? =
        IPV4.findAll(text)
            .map { it.value }
            .firstOrNull { !isDocumentationAddress(it) }

    private fun isDocumentationAddress(address: String): Boolean =
        address.substringBeforeLast('.') in DOCUMENTATION_PREFIXES

    private companion object {
        const val TEMPLATE_ROOT: String = "/project-plugin-template"

        val TEMPLATE_FILES: List<String> = listOf(
            "plugin.json",
            "data/kernels.json",
            "data/presets.json",
            "data/transport.json",
            "scripts/example.py",
            "scripts/example_transport.py",
            "README.md",
            "pointer.example",
        )

        val ABSOLUTE_PATH: Regex = Regex("""(^|[\s"'=(])/[A-Za-z0-9._-]""")

        val SCHEMA_ONE: Regex = Regex(""""schema"\s*:\s*1\b""")

        val IPV4: Regex = Regex("""\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b""")

        /** RFC 5737 documentation ranges: placeholders, never a real network. */
        val DOCUMENTATION_PREFIXES: Set<String> = setOf("192.0.2", "198.51.100", "203.0.113")
    }
}
