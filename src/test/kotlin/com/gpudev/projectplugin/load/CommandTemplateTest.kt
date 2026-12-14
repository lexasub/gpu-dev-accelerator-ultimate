/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CommandTemplateTest {
    private val allVars = mapOf(
        "out" to "/tmp/out",
        "project" to "/project",
        "plugin" to "/plugins/demo",
        "temp" to "/tmp/scratch"
    )

    @Test
    fun `allowed placeholders are exactly the four documented names`() {
        assertEquals(setOf("log", "out", "project", "plugin", "temp"), CommandTemplate.ALLOWED_PLACEHOLDERS)
    }

    @Test
    fun `placeholders keeps first seen order without duplicates`() {
        val argv = listOf("--out={out}", "{project}/kernels.json", "--again", "{out}", "{plugin}", "{temp}")

        assertEquals(
            listOf("out", "project", "plugin", "temp"),
            CommandTemplate.placeholders(argv).toList()
        )
    }

    @Test
    fun `placeholders ignores text without braces and doubled braces`() {
        val argv = listOf("-p={project}", "{{literal}}", "no-placeholders", "{temp}/x")

        assertEquals(setOf("project", "temp"), CommandTemplate.placeholders(argv))
    }

    @Test
    fun `render substitutes every allowed variable`() {
        val argv = listOf("{out}", "--project={project}", "{plugin}", "{temp}")

        assertEquals(
            listOf("/tmp/out", "--project=/project", "/plugins/demo", "/tmp/scratch"),
            CommandTemplate.render(argv, allVars)
        )
    }

    @Test
    fun `render leaves unknown tokens verbatim even when a value exists`() {
        val argv = listOf("{host}", "--path={nope}")
        val vars = allVars + ("host" to "gpu-node")

        assertEquals(argv, CommandTemplate.render(argv, vars))
    }

    @Test
    fun `render leaves allowed placeholder verbatim when no value is given`() {
        assertEquals(listOf("{project}"), CommandTemplate.render(listOf("{project}"), mapOf("out" to "/tmp/out")))
    }

    @Test
    fun `render leaves argv without braces unchanged`() {
        val argv = listOf("cmake", "-S", ".", "-B", "build")

        assertEquals(argv, CommandTemplate.render(argv, allVars))
    }

    @Test
    fun `unresolved is empty after rendering with all variables`() {
        val argv = listOf("{out}", "--project={project}", "{plugin}", "{temp}")

        assertEquals(emptySet<String>(), CommandTemplate.unresolved(CommandTemplate.render(argv, allVars)))
    }

    @Test
    fun `unresolved reports allowed placeholders left by missing variables`() {
        val rendered = CommandTemplate.render(listOf("{out}", "{project}", "{plugin}"), mapOf("out" to "/tmp/out"))

        assertEquals(linkedSetOf("project", "plugin"), CommandTemplate.unresolved(rendered))
    }

    @Test
    fun `unresolved ignores unknown tokens`() {
        assertEquals(emptySet<String>(), CommandTemplate.unresolved(listOf("{host}", "--path={nope}", "{OUT}")))
        assertEquals(setOf("out"), CommandTemplate.unresolved(listOf("{host}", "{out}", "{nope}")))
    }

    @Test
    fun `unresolved ignores doubled braces`() {
        assertEquals(emptySet<String>(), CommandTemplate.unresolved(listOf("{{out}}", "a{{project}}b", "{{log}}")))
    }

    @Test
    fun `unresolved deduplicates repeated tokens`() {
        val argv = listOf("{out}", "{out}", "--log={log}", "{out}", "{log}")

        assertEquals(setOf("out", "log"), CommandTemplate.unresolved(argv))
    }

    @Test
    fun `render keeps doubled braces literal`() {
        val argv = listOf("{{out}}", "a{{project}}b")

        assertEquals(argv, CommandTemplate.render(argv, allVars))
    }
}
