/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.exec

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SanitizerCommandTest {

    private val tool = "/usr/local/cuda/compute-sanitizer/compute-sanitizer"

    @Test
    fun `memcheck is the default and asks for absolute source paths`() {
        val command = SanitizerCommand.build(tool, "/tmp/app")

        assertEquals(
            listOf(tool, "--tool", "memcheck", "--strip-paths", "no", "/tmp/app"),
            command
        )
    }

    @Test
    fun `every check type maps to its compute-sanitizer tool flag`() {
        val flags = SanitizerCheck.values().associate { check ->
            check to SanitizerCommand.build(tool, "/tmp/app", SanitizerOptions(check = check))
                .dropWhile { it != "--tool" }
                .drop(1)
                .first()
        }

        assertEquals(
            mapOf(
                SanitizerCheck.MEMCHECK to "memcheck",
                SanitizerCheck.RACECHECK to "racecheck",
                SanitizerCheck.INITCHECK to "initcheck",
                SanitizerCheck.SYNCHECK to "synccheck"
            ),
            flags
        )
    }

    @Test
    fun `optional target processes and print limit are stated explicitly`() {
        val command = SanitizerCommand.build(
            tool,
            "/tmp/app",
            SanitizerOptions(
                check = SanitizerCheck.RACECHECK,
                targetProcessesAll = true,
                printLimit = 25
            )
        )

        assertEquals(
            listOf(
                tool,
                "--tool", "racecheck",
                "--strip-paths", "no",
                "--target-processes", "all",
                "--print-limit", "25",
                "/tmp/app"
            ),
            command
        )
    }

    @Test
    fun `non-positive print limit keeps the tool default`() {
        val command = SanitizerCommand.build(tool, "/tmp/app", SanitizerOptions(printLimit = 0))

        assertFalse(command.contains("--print-limit"))
        assertFalse(command.contains("--target-processes"))
    }

    @Test
    fun `program arguments follow the executable`() {
        val command = SanitizerCommand.build(
            tool,
            "/tmp/app",
            SanitizerOptions(programArguments = listOf("--iterations", "10", "input.bin"))
        )

        assertEquals(
            listOf(tool, "--tool", "memcheck", "--strip-paths", "no", "/tmp/app", "--iterations", "10", "input.bin"),
            command
        )
    }

    @Test
    fun `legacy cuda-memcheck gets the same tool flag but no strip-paths option`() {
        val legacy = "/usr/local/cuda/bin/cuda-memcheck"

        val command = SanitizerCommand.build(legacy, "/tmp/app", SanitizerOptions(check = SanitizerCheck.INITCHECK))

        assertEquals(listOf(legacy, "--tool", "initcheck", "/tmp/app"), command)
        assertFalse(command.contains("--strip-paths"))
    }

    @Test
    fun `tool flavour is detected from the executable name`() {
        assertTrue(SanitizerCommand.isComputeSanitizer(tool))
        assertFalse(SanitizerCommand.isComputeSanitizer("/opt/cuda/bin/cuda-memcheck"))
        assertTrue(SanitizerCommand.isCudaMemcheck("/opt/cuda/bin/cuda-memcheck"))
        assertFalse(SanitizerCommand.isCudaMemcheck(tool))
    }
}
