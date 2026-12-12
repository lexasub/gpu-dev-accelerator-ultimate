/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.settings

/** What the UI must show for one probe run ("Test connection", "Detect now"). */
internal enum class ProbePhase {
    /** Nothing was probed in this UI session, or the result was cleared. */
    IDLE,

    /** The pooled probe is in flight; the progress bar is visible and the button says "Cancel". */
    RUNNING,

    /** The probe returned and its outcome belongs to the current run. */
    COMPLETED,

    /** A later settings change orphaned the run; its result is dropped and explained. */
    SUPERSEDED,

    /** The user cancelled; the detached thread may still finish harmlessly. */
    CANCELLED,

    /** The hard deadline passed without an answer; the UI is restored and the late result ignored. */
    TIMED_OUT
}

/** Decision returned by [ProbeUiState.complete]: the next state and whether to apply the outcome. */
internal data class ProbeCompletion(val state: ProbeUiState, val applyResult: Boolean)

/**
 * Pure state machine behind a probe button. Swing-free and clock-free, so every transition is
 * unit-testable: the caller passes `nowMillis` instead of reading a clock and renders labels
 * itself.
 *
 * The invariant that fixes the "probing forever" bug: **every** terminal transition
 * ([complete] for the owning run, [cancel], [supersede]) yields a state whose [isRunning] is
 * `false` and whose [controlsEnabled] is `true`. Only the *application of the result* is gated by
 * [generation]; restoring the controls never is.
 *
 * A late completion of an orphaned run cannot clear a newer run either: callbacks carry the
 * generation they started with, and a mismatch is dropped without touching the current state.
 */
internal data class ProbeUiState(
    /** Bumped by every [start] and every [interrupt]; callbacks compare it for equality. */
    val generation: Long = 0L,
    val phase: ProbePhase = ProbePhase.IDLE,
    /** Short human target, e.g. "alice@gpu.example" or "the local machine". */
    val target: String = "",
    /** Copyable block describing the exact command(s) being probed, when one can be rendered. */
    val command: String? = null,
    val startedAtMillis: Long = 0L,
    /** Hard upper bound for one run; the timer forces a terminal state once it passes. */
    val budgetMillis: Long = DEFAULT_BUDGET_MILLIS,
    /** Explanatory text shown instead of a result: superseded, cancelled, timed out, stale settings. */
    val notice: String? = null
) {
    val isRunning: Boolean get() = phase == ProbePhase.RUNNING

    val controlsEnabled: Boolean get() = !isRunning

    /** Starts a run; every earlier callback is invalidated by the new generation. */
    fun start(
        target: String,
        command: String?,
        nowMillis: Long,
        budgetMillis: Long = DEFAULT_BUDGET_MILLIS
    ): ProbeUiState = ProbeUiState(
        generation = generation + 1,
        phase = ProbePhase.RUNNING,
        target = target,
        command = command,
        startedAtMillis = nowMillis,
        budgetMillis = budgetMillis,
        notice = null
    )

    /**
     * The pooled probe finished. The outcome may be applied only when it belongs to the current
     * run; a stale completion is dropped and leaves the (already restored) UI untouched.
     */
    fun complete(completedGeneration: Long): ProbeCompletion =
        if (isRunning && completedGeneration == generation) {
            ProbeCompletion(copy(phase = ProbePhase.COMPLETED, notice = null), applyResult = true)
        } else {
            ProbeCompletion(this, applyResult = false)
        }

    /** User cancel: restore the UI now; the detached thread finishes harmlessly. */
    fun cancel(reason: String = CANCELLED_NOTICE): ProbeUiState =
        interrupt(ProbePhase.CANCELLED, reason)

    /** A settings change orphaned the run: restore the UI and say why no result is shown. */
    fun supersede(reason: String = SUPERSEDED_NOTICE): ProbeUiState =
        interrupt(ProbePhase.SUPERSEDED, reason)

    /** Replaces the notice, ending a still-running run so the UI cannot stay busy. */
    fun withNotice(message: String): ProbeUiState =
        if (isRunning) interrupt(ProbePhase.SUPERSEDED, message) else copy(notice = message)

    /** True when a run has been in flight for at least its budget. */
    fun deadlineExceeded(nowMillis: Long): Boolean =
        isRunning && nowMillis - startedAtMillis >= budgetMillis

    /**
     * Forces the terminal [ProbePhase.TIMED_OUT] state once [deadlineExceeded]; a no-op before the
     * deadline and after any earlier terminal transition. Bumping the generation makes the late
     * worker completion fail the generation check, so its outcome cannot overwrite this notice.
     */
    fun timeout(nowMillis: Long): ProbeUiState =
        if (deadlineExceeded(nowMillis)) interrupt(ProbePhase.TIMED_OUT, timeoutNotice()) else this

    /** Applies [timeout] only when due; the Swing timer calls this on every tick. */
    fun watchdog(nowMillis: Long): ProbeUiState = timeout(nowMillis)

    /** Explicit "no answer" notice naming the budget in whole seconds. */
    fun timeoutNotice(): String = "No answer after ${budgetMillis / 1000L} s — " +
        "the target may be unreachable; test again."

    /** Seconds since [startedAtMillis]; zero unless a run is in flight. */
    fun elapsedSeconds(nowMillis: Long): Long =
        if (isRunning) ((nowMillis - startedAtMillis).coerceAtLeast(0L)) / 1000L else 0L

    /** True once a slow probe deserves an explicit "still running" hint instead of silent waiting. */
    fun showsElapsed(nowMillis: Long): Boolean =
        isRunning && nowMillis - startedAtMillis >= WATCHDOG_AFTER_MILLIS

    /** One-line status for the probe label; empty when there is nothing to announce. */
    fun statusText(nowMillis: Long): String = when {
        isRunning -> buildString {
            append("Probing ").append(target).append('…')
            if (showsElapsed(nowMillis)) append(' ').append(elapsedSeconds(nowMillis)).append(" s")
        }
        else -> notice.orEmpty()
    }

    private fun interrupt(phase: ProbePhase, reason: String): ProbeUiState =
        if (isRunning) {
            copy(
                generation = generation + 1,
                phase = phase,
                startedAtMillis = 0L,
                notice = reason
            )
        } else {
            this
        }

    companion object {
        /** After this long, the status shows elapsed seconds so "slow" is distinguishable from "stuck". */
        const val WATCHDOG_AFTER_MILLIS = 5_000L

        /** Fallback budget when a caller has no profile-derived value (two minutes). */
        const val DEFAULT_BUDGET_MILLIS = 120_000L

        const val SUPERSEDED_NOTICE =
            "Probe finished, but the settings changed meanwhile — test again."
        const val CANCELLED_NOTICE = "Probe cancelled — test again when the settings are ready."
    }
}
