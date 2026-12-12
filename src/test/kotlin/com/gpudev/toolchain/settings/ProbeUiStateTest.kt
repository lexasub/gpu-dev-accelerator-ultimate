/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The bug this guards against: a probe callback that returns early on a generation mismatch used
 * to leave the UI on "Probing…" with disabled controls forever. Every terminal transition must end
 * with the controls enabled, no matter which generation the callback carries.
 */
class ProbeUiStateTest {

    @Test
    fun `starting a probe disables controls and bumps the generation`() {
        val started = ProbeUiState().start("alice@gpu.example", "ssh alice@gpu.example 'true'", 1_000L)

        assertEquals(ProbePhase.RUNNING, started.phase)
        assertTrue(started.isRunning)
        assertFalse(started.controlsEnabled)
        assertEquals(1L, started.generation)
        assertEquals("alice@gpu.example", started.target)
        assertEquals("ssh alice@gpu.example 'true'", started.command)
        assertNull(started.notice)
    }

    @Test
    fun `completing the owning run applies the result and restores controls`() {
        val started = ProbeUiState().start("host", null, 0L)
        val completion = started.complete(started.generation)

        assertTrue(completion.applyResult)
        assertEquals(ProbePhase.COMPLETED, completion.state.phase)
        assertFalse(completion.state.isRunning)
        assertTrue(completion.state.controlsEnabled)
    }

    @Test
    fun `a superseded run still restores controls and explains why nothing applied`() {
        val started = ProbeUiState().start("host", "ssh host 'true'", 0L)
        val superseded = started.supersede()

        assertEquals(ProbePhase.SUPERSEDED, superseded.phase)
        assertFalse(superseded.isRunning)
        assertTrue(superseded.controlsEnabled)
        assertTrue(superseded.notice!!.contains("test again"))

        val completion = superseded.complete(started.generation)
        assertFalse(completion.applyResult)
        assertFalse(completion.state.isRunning)
        assertTrue(completion.state.controlsEnabled)
    }

    @Test
    fun `a cancelled run restores controls and drops the late result`() {
        val started = ProbeUiState().start("host", null, 0L)
        val cancelled = started.cancel()

        assertEquals(ProbePhase.CANCELLED, cancelled.phase)
        assertFalse(cancelled.isRunning)
        assertTrue(cancelled.controlsEnabled)
        assertEquals(ProbeUiState.CANCELLED_NOTICE, cancelled.notice)

        val completion = cancelled.complete(started.generation)
        assertFalse(completion.applyResult)
        assertFalse(completion.state.isRunning)
    }

    @Test
    fun `a stale completion never clears a newer run`() {
        val first = ProbeUiState().start("first", null, 0L)
        val second = first.cancel().start("second", null, 1_000L)

        val stale = second.complete(first.generation)
        assertFalse(stale.applyResult)
        assertTrue(stale.state.isRunning)
        assertEquals("second", stale.state.target)

        val fresh = stale.state.complete(second.generation)
        assertTrue(fresh.applyResult)
        assertTrue(fresh.state.controlsEnabled)
    }

    @Test
    fun `elapsed seconds appear only after the watchdog threshold`() {
        val started = ProbeUiState().start("host", null, 10_000L)

        assertFalse(started.showsElapsed(14_999L))
        assertEquals("Probing host…", started.statusText(14_999L))

        assertTrue(started.showsElapsed(15_000L))
        assertEquals(5L, started.elapsedSeconds(15_000L))
        assertEquals("Probing host… 5 s", started.statusText(15_000L))
        assertEquals("Probing host… 12 s", started.statusText(22_000L))
    }

    @Test
    fun `an idle state has no elapsed time and no status`() {
        val state = ProbeUiState()

        assertFalse(state.isRunning)
        assertTrue(state.controlsEnabled)
        assertEquals(0L, state.elapsedSeconds(999_999L))
        assertFalse(state.showsElapsed(999_999L))
        assertEquals("", state.statusText(999_999L))
    }

    @Test
    fun `deadline forces a terminal timeout notice and ignores a late completion`() {
        val started = ProbeUiState().start("host", "ssh host 'true'", 0L, budgetMillis = 10_000L)

        assertFalse(started.deadlineExceeded(9_999L))
        assertTrue(started.deadlineExceeded(10_000L))
        assertTrue(started.timeout(9_999L).isRunning)

        val timedOut = started.watchdog(10_000L)

        assertEquals(ProbePhase.TIMED_OUT, timedOut.phase)
        assertFalse(timedOut.isRunning)
        assertTrue(timedOut.controlsEnabled)
        assertEquals(
            "No answer after 10 s — the target may be unreachable; test again.",
            timedOut.notice
        )
        assertEquals(timedOut, timedOut.watchdog(60_000L))

        val late = timedOut.complete(started.generation)
        assertFalse(late.applyResult)
        assertFalse(late.state.isRunning)
        assertTrue(late.state.controlsEnabled)
        assertEquals(timedOut.notice, late.state.notice)
    }

    @Test
    fun `a run inside its budget is not timed out`() {
        val started = ProbeUiState().start("host", null, 5_000L, budgetMillis = 30_000L)

        assertEquals(started, started.watchdog(34_999L))
        assertTrue(started.isRunning)
        assertTrue(started.timeoutNotice().startsWith("No answer after 30 s"))
    }

    @Test
    fun `a notice keeps the last command for diagnosis`() {
        val started = ProbeUiState().start("host", "ssh host 'nvidia-smi'", 0L)
        val noted = started.withNotice(ProbeUiState.SUPERSEDED_NOTICE)

        assertEquals(ProbeUiState.SUPERSEDED_NOTICE, noted.notice)
        assertEquals("ssh host 'nvidia-smi'", noted.command)
        assertTrue(noted.controlsEnabled)
    }
}
