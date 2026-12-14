/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.gpudev.toolchain.debug.runconfig.CudaGdbRunConfiguration
import com.intellij.execution.RunManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Project-level owner of the native cuda-gdb MI session and the state the focus panel renders.
 *
 * The panel never touches a process directly: it calls this service, which resolves the selected
 * `CUDA GDB` run configuration, starts [CudaMiSession], and forwards focus/step/frame actions.
 *
 * One method per forwarded action keeps the panel/service boundary explicit; the class is not a
 * catch-all, and folding unrelated calls into a dispatcher would make the call sites less readable.
 */
@Suppress("TooManyFunctions")
@Service(Service.Level.PROJECT)
internal class CudaFocusService(private val project: Project) : Disposable {

    data class State(
        val connected: Boolean = false,
        val running: Boolean = false,
        val snapshot: CudaFocusSnapshot = CudaFocusSnapshot(),
        val message: String = "Choose a CUDA GDB configuration (or click New…) and press Start"
    )

    private val listeners = CopyOnWriteArrayList<(State) -> Unit>()
    private val lock = Any()
    private var session: CudaMiSession? = null
    private var state = State()

    fun addListener(listener: (State) -> Unit) {
        listeners += listener
        listener(currentState())
    }

    fun removeListener(listener: (State) -> Unit) {
        listeners -= listener
    }

    fun currentState(): State = synchronized(lock) { state }

    /** All `CUDA GDB` configurations in this project, in Run Manager order. */
    fun configurations(): List<CudaGdbRunConfiguration> =
        RunManager.getInstance(project).allConfigurationsList.filterIsInstance<CudaGdbRunConfiguration>()

    /** The configuration the Run Manager currently points at, or the first CUDA GDB one. */
    fun selectedConfiguration(): CudaGdbRunConfiguration? {
        val manager = RunManager.getInstance(project)
        val selected = manager.selectedConfiguration?.configuration as? CudaGdbRunConfiguration
        return selected ?: configurations().firstOrNull()
    }

    /** Makes [configuration] the Run Manager selection so the rest of the IDE agrees with the panel. */
    fun select(configuration: CudaGdbRunConfiguration?) {
        if (configuration == null) return
        val manager = RunManager.getInstance(project)
        val settings = manager.findSettings(configuration) ?: return
        manager.selectedConfiguration = settings
    }

    /** Shows [message] in the panel status line (used for actionable Start errors). */
    fun report(message: String) {
        val next = synchronized(lock) { state.copy(message = message).also { state = it } }
        listeners.forEach { it(next) }
    }

    /** Starts [configuration] (or the selected one) as an MI session; returns an error message. */
    fun start(configuration: CudaGdbRunConfiguration? = null): String? {
        if (synchronized(lock) { session != null }) return "A cuda-gdb MI session is already running"
        val target = configuration ?: selectedConfiguration()
            ?: return "No CUDA GDB configuration yet — click New… in the GPU CUDA Debug tool window"
        val ready = when (val plan = CudaMiSessionStarter.plan(project, target.toSpec())) {
            is CudaMiLaunchPlan.Failure -> return plan.message
            is CudaMiLaunchPlan.Ready -> plan
        }
        return startSession(ready)
    }

    private fun startSession(ready: CudaMiLaunchPlan.Ready): String? {
        var holder: CudaMiSession? = null
        val newSession = CudaMiSession(
            CudaMiProcessChannel(ready.argv, ready.workDirectory)
        ) { event -> onEvent(checkNotNull(holder), event) }
        holder = newSession
        synchronized(lock) { session = newSession }
        return try {
            newSession.start()
            publishStarted(newSession, ready)
        } catch (e: Exception) {
            newSession.close()
            publishStartFailure(newSession, e.localizedMessage ?: "Could not start cuda-gdb in MI mode")
        }
    }

    private fun publishStarted(newSession: CudaMiSession, ready: CudaMiLaunchPlan.Ready): String? {
        val next = synchronized(lock) {
            if (session !== newSession) return@synchronized null
            state.copy(
                connected = true,
                message = ready.header ?: "cuda-gdb MI session for ${ready.title}"
            ).also { state = it }
        }
        if (next == null) {
            newSession.close()
            return "cuda-gdb exited during startup"
        }
        listeners.forEach { it(next) }
        return null
    }

    private fun publishStartFailure(newSession: CudaMiSession, message: String): String {
        val next = synchronized(lock) {
            if (session === newSession) session = null
            state.copy(connected = false, running = false, message = message).also { state = it }
        }
        listeners.forEach { it(next) }
        return next.message
    }

    fun stop() {
        val existing = synchronized(lock) {
            val current = session
            session = null
            current
        }
        existing?.close()
        val next = currentState().copy(
            connected = false,
            running = false,
            message = "cuda-gdb MI session stopped"
        )
        synchronized(lock) { state = next }
        listeners.forEach { it(next) }
    }

    /**
     * Hands the selected configuration over to the platform Debug tool window.
     *
     * Both frontends drive the same MI protocol, so the tool-window session is stopped first: two
     * cuda-gdb processes would fight over the same inferior. The Debugger tab then owns the process
     * and its Stop button, while this panel keeps its state and reports failures.
     */
    fun startInDebugger(configuration: CudaGdbRunConfiguration? = null): String? {
        val target = configuration ?: selectedConfiguration()
            ?: return "No CUDA GDB configuration yet — click New… in the GPU CUDA Debug tool window"
        if (synchronized(lock) { session != null }) stop()
        val error = CudaXDebugLauncher.start(project, target)
        if (error != null) report(error)
        return error
    }

    fun refresh() {
        synchronized(lock) { session }?.refresh()
    }

    fun stepInto() {
        synchronized(lock) { session }?.stepInto()
    }

    fun stepOver() {
        synchronized(lock) { session }?.stepOver()
    }

    fun continueExecution() {
        synchronized(lock) { session }?.continueExecution()
    }

    fun interrupt() {
        synchronized(lock) { session }?.interrupt()
    }

    fun focus(path: CudaFocusPath) {
        val command = CudaFocusCommands.forPath(path) ?: return
        synchronized(lock) { session }?.execute(CudaFocusCommands.miConsole(command))
    }

    fun selectFrame(level: Int) {
        synchronized(lock) { session }?.selectFrame(level)
    }

    fun expandVariable(ref: CudaVariableRef) {
        synchronized(lock) { session }?.expandVariable(ref)
    }

    override fun dispose() {
        stop()
    }

    private fun onEvent(source: CudaMiSession, event: CudaMiEvent) {
        val next = synchronized(lock) {
            if (source !== session) return
            state = when (event) {
                is CudaMiEvent.Snapshot -> state.copy(connected = true, snapshot = event.snapshot)
                is CudaMiEvent.Message -> state.copy(connected = true, message = event.text)
                CudaMiEvent.Running -> state.copy(connected = true, running = true, message = "Running")
                CudaMiEvent.Stopped -> state.copy(connected = true, running = false, message = "Stopped")
                // The refresh pipeline finished; the panel already rendered each Snapshot.
                CudaMiEvent.Refreshed -> state
                CudaMiEvent.Disconnected -> {
                    session = null
                    state.copy(
                        connected = false,
                        running = false,
                        message = "cuda-gdb MI session ended"
                    )
                }
            }
            state
        }
        listeners.forEach { it(next) }
    }
}
