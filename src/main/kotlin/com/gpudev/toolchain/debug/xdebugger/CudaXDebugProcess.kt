/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.execution.ui.ExecutionConsole
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.process.ProcessHandler
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XExpression
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.breakpoints.XBreakpointHandler
import com.intellij.xdebugger.breakpoints.XLineBreakpoint
import com.intellij.xdebugger.evaluation.EvaluationMode
import com.intellij.xdebugger.evaluation.XDebuggerEditorsProvider
import com.intellij.xdebugger.frame.XValue
import com.intellij.xdebugger.frame.XValueNode
import com.intellij.xdebugger.frame.XValuePlace

/**
 * The native cuda-gdb session in the platform Debug tool window.
 *
 * It reuses the whole MI stack ([CudaMiSession], parsers, snapshot assembler): the tool window and
 * the Debugger tab are two views of one protocol, not two implementations. The difference is what
 * the platform adds around it — frames with source navigation, line breakpoints, step commands and
 * a process tab whose Stop button owns the process.
 *
 * Suspension is driven by [CudaMiEvent.Refreshed], not by the first table snapshot: at a stop the
 * session emits frames only after the seven `info cuda` tables, and showing the tree before that
 * would briefly claim "no stack".
 */
internal class CudaXDebugProcess(
    session: XDebugSession,
    private val project: Project,
    plan: CudaMiLaunchPlan.Ready
) : XDebugProcess(session) {

    private val wiring = CudaXSessionWiring(session, plan)

    override fun getEditorsProvider(): XDebuggerEditorsProvider = CudaXEditorsProvider

    override fun getBreakpointHandlers(): Array<XBreakpointHandler<*>> = arrayOf(wiring.breakpointHandler)

    override fun checkCanInitBreakpoints(): Boolean = true

    override fun doGetProcessHandler(): ProcessHandler = wiring.processHandler()

    override fun sessionInitialized() = wiring.start()

    override fun resume() = wiring.resume()

    override fun startStepInto() = wiring.stepInto()

    override fun startStepOver() = wiring.stepOver()

    override fun startStepOut() = wiring.stepOut()

    override fun startPausing() = wiring.pause()

    override fun stop() = wiring.stop()

    override fun createConsole(): ExecutionConsole =
        TextConsoleBuilderFactory.getInstance().createBuilder(project).console

    override fun getCurrentStateMessage(): String = wiring.stateMessage()
}

/**
 * Owns the objects one debug run needs and speaks the platform's verbs in MI commands.
 *
 * The channel, the breakpoint registry, the MI session and the breakpoint handler all have to be
 * wired to each other before the first command can be sent, and each of them has to be reachable
 * from the process overrides. Keeping them together means the process declares what the platform
 * asks of it and nothing about how they talk, and the callbacks are bound in one place.
 */
internal class CudaXSessionWiring(
    private val session: XDebugSession,
    plan: CudaMiLaunchPlan.Ready
) {

    private val channel = CudaMiProcessHandler(plan.argv, plan.workDirectory)
    private val registry = CudaBreakpointRegistry()
    private val bridge = CudaXSessionBridge(session) { path -> plan.mapper?.toLocal(path) }
    private val mi = CudaMiSession(channel, bridge::onMiEvent)

    val breakpointHandler = CudaXBreakpointHandler(
        send = mi::sendBreakpointCommand,
        registry = registry,
        toDebuggerPath = { path -> plan.mapper?.toRemote(path) ?: path },
        verify = ::markVerified,
        invalidate = ::markInvalid
    )

    init {
        bridge.attach(mi)
        mi.onCommandResult = { body -> breakpointHandler.markVerified(registry.acceptResponse(body)) }
        mi.onCommandError = { message -> breakpointHandler.markInvalid(registry.rejectResponse(), message) }
    }

    fun processHandler(): ProcessHandler = channel

    fun start() {
        channel.startNotify()
        mi.start()
    }

    fun resume() = mi.continueExecution()

    fun stepInto() = mi.stepInto()

    fun stepOver() = mi.stepOver()

    fun stepOut() = mi.execute(CudaMiExecution.FINISH)

    fun pause() = mi.interrupt()

    fun stop() = mi.close()

    fun stateMessage(): String = bridge.stateMessage()

    private fun markVerified(breakpoint: XLineBreakpoint<*>) {
        runOnEdt { session.setBreakpointVerified(breakpoint) }
    }

    private fun markInvalid(breakpoint: XLineBreakpoint<*>, message: String) {
        runOnEdt { session.setBreakpointInvalid(breakpoint, message.ifBlank { "cuda-gdb rejected breakpoint" }) }
    }

    private fun runOnEdt(action: () -> Unit) {
        val application = ApplicationManager.getApplication()
        if (application == null || application.isDispatchThread) {
            action()
        } else {
            application.invokeLater(action)
        }
    }
}

/**
 * Translates MI events into platform session callbacks and owns the stop state they derive from.
 *
 * The process stays a set of platform overrides; what "current state" reports, when the session is
 * told it resumed, and when a stop is published all live here, so the event order documented on
 * [CudaXDebugProcess] is implemented once instead of being spread across the overrides.
 */
internal class CudaXSessionBridge(
    private val session: XDebugSession,
    private val toLocalPath: (String) -> String?
) {

    @Volatile
    private var snapshot = CudaFocusSnapshot()

    @Volatile
    private var suspended = false

    private var expand: (CudaVariableRef) -> Unit = {}

    private var select: (Int) -> Unit = {}

    private var evaluate: (String, com.intellij.xdebugger.evaluation.XDebuggerEvaluator.XEvaluationCallback) -> Unit =
        { _, callback -> callback.errorOccurred("Expression evaluation is not available") }

    /**
     * Binds the MI actions a published stop needs. Called once from [CudaXSessionWiring]'s
     * constructor, before [CudaMiSession.start], so no stop can reach an unbound bridge.
     */
    fun attach(mi: CudaMiSession) {
        expand = mi::expandVariable
        select = mi::selectFrame
        evaluate = { expression, callback ->
            mi.evaluate(
                expression,
                { value -> callback.evaluated(CudaXEvaluationValue(expression, value ?: "<no value>")) },
                callback::errorOccurred
            )
        }
    }

    fun stateMessage(): String = snapshot.warnings.firstOrNull() ?: if (suspended) "Stopped" else "Running"

    fun onMiEvent(event: CudaMiEvent) {
        when (event) {
            is CudaMiEvent.Snapshot -> snapshot = event.snapshot
            CudaMiEvent.Stopped -> suspended = true
            CudaMiEvent.Running -> {
                suspended = false
                onEdt { session.sessionResumed() }
            }

            CudaMiEvent.Refreshed -> if (suspended) {
                val context = CudaXStacks.suspendContext(snapshot, toLocalPath, expand, select, evaluate)
                onEdt { session.positionReached(context) }
            }

            CudaMiEvent.Disconnected -> onEdt { session.stop() }
            is CudaMiEvent.Message -> if (event.text.isNotBlank()) {
                session.reportMessage(event.text, com.intellij.openapi.ui.MessageType.INFO)
            }
        }
    }

    private fun onEdt(action: () -> Unit) {
        ApplicationManager.getApplication().invokeLater(action)
    }
}

/** Renders one `-data-evaluate-expression` result as a read-only XValue. */
internal class CudaXEvaluationValue(
    private val expression: String,
    private val value: String
) : XValue() {
    override fun computePresentation(node: XValueNode, place: XValuePlace) {
        node.setPresentation(null, "result", value, false)
    }
}

/**
 * Evaluate-expression editor for the Debug tool window.
 *
 * cuda-gdb expressions are plain text; the provider shows the evaluate field and frames delegate
 * evaluation to the MI session via [CudaMiSession.evaluate].
 */
internal object CudaXEditorsProvider : XDebuggerEditorsProvider() {

    override fun getFileType(): FileType = PlainTextFileType.INSTANCE

    override fun createDocument(
        project: Project,
        expression: XExpression,
        sourcePosition: XSourcePosition?,
        mode: EvaluationMode
    ): Document = EditorFactory.getInstance().createDocument(expression.expression)
}
