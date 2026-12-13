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
        val message: String = "Create or select a CUDA GDB run configuration, then press Start"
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

    /** Starts the selected `CUDA GDB` configuration as an MI session; returns an error message. */
    fun start(): String? {
        if (synchronized(lock) { session != null }) return "A cuda-gdb MI session is already running"
        val configuration = selectedConfiguration()
            ?: return "Create a CUDA GDB run configuration first"
        val plan = CudaMiSessionStarter.plan(project, configuration.toSpec())
        val ready = when (plan) {
            is CudaMiLaunchPlan.Failure -> return plan.message
            is CudaMiLaunchPlan.Ready -> plan
        }
        val newSession = CudaMiSession(
            CudaMiProcessChannel(ready.argv, ready.workDirectory),
            ::onEvent
        )
        synchronized(lock) { session = newSession }
        return try {
            newSession.start()
            val attached = synchronized(lock) { session === newSession }
            if (!attached) return "cuda-gdb exited during startup"
            val next = state.copy(
                connected = true,
                message = ready.header ?: "cuda-gdb MI session for ${ready.title}"
            )
            synchronized(lock) { state = next }
            listeners.forEach { it(next) }
            null
        } catch (e: Exception) {
            newSession.close()
            synchronized(lock) { if (session === newSession) session = null }
            val message = e.localizedMessage ?: "Could not start cuda-gdb in MI mode"
            val next = state.copy(connected = false, running = false, message = message)
            synchronized(lock) { state = next }
            listeners.forEach { it(next) }
            message
        }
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

    private fun selectedConfiguration(): CudaGdbRunConfiguration? {
        val manager = RunManager.getInstance(project)
        val selected = manager.selectedConfiguration?.configuration as? CudaGdbRunConfiguration
        return selected ?: manager.allConfigurationsList.filterIsInstance<CudaGdbRunConfiguration>()
            .firstOrNull()
    }

    private fun onEvent(event: CudaMiEvent) {
        val next = synchronized(lock) {
            state = when (event) {
                is CudaMiEvent.Snapshot -> state.copy(connected = true, snapshot = event.snapshot)
                is CudaMiEvent.Message -> state.copy(connected = true, message = event.text)
                CudaMiEvent.Running -> state.copy(connected = true, running = true, message = "Running")
                CudaMiEvent.Stopped -> state.copy(connected = true, running = false, message = "Stopped")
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
