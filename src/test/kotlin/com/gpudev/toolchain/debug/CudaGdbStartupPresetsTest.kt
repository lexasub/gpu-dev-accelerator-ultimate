/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug

import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CudaGdbStartupPresetsTest {

    @Test
    fun `no preset renders no arguments`() {
        assertEquals(emptyList<String>(), CudaGdbStartupPresets.NONE.render())
        assertTrue(CudaGdbStartupPresets.NONE.isEmpty)
    }

    @Test
    fun `each preset renders one documented -ex command`() {
        assertEquals(
            listOf("-ex", "set cuda break_on_launch application"),
            CudaGdbStartupPresets(breakOnLaunch = true).render()
        )
        assertEquals(
            listOf("-ex", "set cuda api_failures stop"),
            CudaGdbStartupPresets(breakOnError = true).render()
        )
        assertEquals(
            listOf("-ex", "set pagination off"),
            CudaGdbStartupPresets(noPagination = true).render()
        )
        assertEquals(
            listOf("-ex", "run"),
            CudaGdbStartupPresets(runOnStart = true).render()
        )
    }

    @Test
    fun `combined presets keep the fixed pagination launch error run order`() {
        val presets = CudaGdbStartupPresets(
            breakOnLaunch = true,
            breakOnError = true,
            noPagination = true,
            runOnStart = true
        )
        assertEquals(
            listOf(
                "-ex", "set pagination off",
                "-ex", "set cuda break_on_launch application",
                "-ex", "set cuda api_failures stop",
                "-ex", "run"
            ),
            presets.render()
        )
        assertFalse(presets.isEmpty)
    }

    @Test
    fun `attach rendering keeps the setup commands and drops run`() {
        val presets = CudaGdbStartupPresets(
            breakOnLaunch = true,
            breakOnError = true,
            noPagination = true,
            runOnStart = true
        )
        assertEquals(
            listOf(
                "-ex", "set pagination off",
                "-ex", "set cuda break_on_launch application",
                "-ex", "set cuda api_failures stop"
            ),
            presets.render(includeRun = false)
        )
        assertEquals(presets.render(includeRun = false), presets.forAttach().render())
        assertFalse(presets.forAttach().runOnStart)
    }

    @Test
    fun `profile flags map to presets without inventing values`() {
        assertEquals(CudaGdbStartupPresets.NONE, CudaGdbStartupPresets.of(ToolchainProfile()))

        val profile = ToolchainProfile(
            gdbBreakOnLaunch = true,
            gdbNoPagination = true,
            gdbRunOnStart = true
        )
        assertEquals(
            CudaGdbStartupPresets(breakOnLaunch = true, noPagination = true, runOnStart = true),
            CudaGdbStartupPresets.of(profile)
        )
    }

    @Test
    fun `display quotes commands for the dialog preview`() {
        assertEquals(
            "",
            CudaGdbStartupPresets.NONE.display()
        )
        assertEquals(
            "-ex \"set pagination off\" -ex \"set cuda break_on_launch application\" -ex \"run\"",
            CudaGdbStartupPresets(breakOnLaunch = true, noPagination = true, runOnStart = true).display()
        )
        assertEquals(
            "-ex \"set cuda api_failures stop\"",
            CudaGdbStartupPresets(breakOnError = true).display(includeRun = false)
        )
    }
}
