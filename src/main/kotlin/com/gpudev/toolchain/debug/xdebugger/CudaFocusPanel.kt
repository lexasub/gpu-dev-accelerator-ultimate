/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.event.TreeExpansionEvent
import javax.swing.event.TreeWillExpandListener
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreePath

/**
 * Tool-window panel for the native cuda-gdb MI session.
 *
 * Shows the kernel → block → warp → lane tree from [CudaFocusTreeBuilder], lets the user switch
 * cuda-gdb focus by selecting a node, and forwards step/continue/interrupt to the same MI process
 * through [CudaFocusService]. No Swing code parses MI text; the panel only renders a snapshot.
 */
internal class CudaFocusPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {

    private val service: CudaFocusService = project.getService(CudaFocusService::class.java)

    private val tree = JTree()
    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode("No CUDA focus data"))
    private val status = JBLabel()
    private val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))
    private val configBar = CudaFocusConfigurationBar(project, service)

    private lateinit var startButton: JButton
    private lateinit var debuggerButton: JButton
    private lateinit var refreshButton: JButton
    private lateinit var focusButton: JButton
    private lateinit var stepIntoButton: JButton
    private lateinit var stepOverButton: JButton
    private lateinit var continueButton: JButton
    private lateinit var interruptButton: JButton
    private lateinit var terminateButton: JButton

    private var lastSnapshot: CudaFocusSnapshot? = null
    private var lastSelectedFrame: Int? = null

    private var disposed = false

    private val stateListener: (CudaFocusService.State) -> Unit = { state ->
        ApplicationManager.getApplication().invokeLater {
            if (!disposed) render(state)
        }
    }

    init {
        border = JBUI.Borders.empty(6)
        add(createHeader(), BorderLayout.NORTH)
        tree.model = treeModel
        tree.showsRootHandles = true
        tree.isRootVisible = false
        tree.addTreeSelectionListener {
            val node = selectedNode()
            focusButton.isEnabled = service.currentState().connected && node != null && !node.focus.isEmpty
            selectFrame(node)
        }
        tree.addTreeWillExpandListener(object : TreeWillExpandListener {
            override fun treeWillExpand(event: TreeExpansionEvent) = expandVariable(event)
            override fun treeWillCollapse(event: TreeExpansionEvent) = Unit
        })
        add(JBScrollPane(tree), BorderLayout.CENTER)
        status.border = JBUI.Borders.emptyTop(4)
        add(status, BorderLayout.SOUTH)
        service.addListener(stateListener)
        render(service.currentState())
    }

    private fun createHeader(): JPanel {
        createToolbar()
        return JPanel(BorderLayout(0, 4)).apply {
            add(configBar, BorderLayout.NORTH)
            add(toolbar, BorderLayout.SOUTH)
        }
    }

    private fun createToolbar(): JPanel {
        startButton = button("Start") { startSelected() }
        debuggerButton = button("Debugger…") { service.startInDebugger(configBar.selectedConfiguration()) }
        refreshButton = button("Refresh") { service.refresh() }
        focusButton = button("Set Focus") { focusSelected() }
        stepIntoButton = button("Step Into") { service.stepInto() }
        stepOverButton = button("Step Over") { service.stepOver() }
        continueButton = button("Continue") { service.continueExecution() }
        interruptButton = button("Interrupt") { service.interrupt() }
        terminateButton = button("Terminate") { service.stop() }
        toolbar.add(startButton)
        toolbar.add(debuggerButton)
        toolbar.add(refreshButton)
        toolbar.add(focusButton)
        toolbar.add(stepIntoButton)
        toolbar.add(stepOverButton)
        toolbar.add(continueButton)
        toolbar.add(interruptButton)
        toolbar.add(terminateButton)
        return toolbar
    }

    private fun button(text: String, action: () -> Unit): JButton = JButton(text).apply {
        margin = JBUI.insets(2, 8)
        addActionListener { action() }
    }

    private fun startSelected() {
        val configuration = configBar.selectedConfiguration()
        if (configuration == null) {
            service.report(
                "No CUDA GDB configuration yet — click New…, choose the executable or attach PID, " +
                    "save it, then press Start."
            )
            configBar.createConfiguration()
            return
        }
        service.select(configuration)
        service.start(configuration)?.let(service::report)
    }

    private fun selectedNode(): CudaFocusNode? {
        val path = tree.selectionPath ?: return null
        val treeNode = path.lastPathComponent as? DefaultMutableTreeNode ?: return null
        return (treeNode.userObject as? CudaTreeItem)?.node
    }

    private fun focusSelected() {
        val path = selectedNode()?.focus ?: return
        if (!path.isEmpty) service.focus(path)
    }

    private fun selectFrame(node: CudaFocusNode?) {
        if (node?.kind != CudaFocusNodeKind.FRAME) return
        val level = node.frameLevel ?: return
        if (level == lastSelectedFrame) return
        lastSelectedFrame = level
        service.selectFrame(level)
    }

    private fun expandVariable(event: TreeExpansionEvent) {
        val treeNode = event.path.lastPathComponent as? DefaultMutableTreeNode ?: return
        val node = (treeNode.userObject as? CudaTreeItem)?.node ?: return
        if (node.kind != CudaFocusNodeKind.VARIABLE || !node.expandable || node.expanded) return
        node.variable?.let(service::expandVariable)
    }

    private fun render(state: CudaFocusService.State) {
        if (disposed) return
        if (!state.connected && configBar.isEmpty()) {
            // A configuration may have been added through Run | Edit Configurations while this tab was open.
            configBar.ensureLoaded()
        }
        startButton.isEnabled = !state.connected
        refreshButton.isEnabled = state.connected
        focusButton.isEnabled = state.connected && selectedNode()?.let { !it.focus.isEmpty } == true
        stepIntoButton.isEnabled = state.connected && !state.running
        stepOverButton.isEnabled = state.connected && !state.running
        continueButton.isEnabled = state.connected
        interruptButton.isEnabled = state.connected && state.running
        terminateButton.isEnabled = state.connected
        status.text = statusText(state)
        if (state.snapshot != lastSnapshot) {
            lastSnapshot = state.snapshot
            rebuild(state.snapshot)
        }
    }

    private fun statusText(state: CudaFocusService.State): String {
        val focus = state.snapshot.focus.describe()
        val frame = state.snapshot.frames.firstOrNull { it.level == state.snapshot.selectedFrame }
        val warning = state.snapshot.warnings.firstOrNull()
        val noConfiguration = !state.connected && service.configurations().isEmpty()
        val message = if (noConfiguration) {
            "No CUDA GDB configuration yet — click New…, choose the executable or attach PID, " +
                "save it, then press Start."
        } else {
            state.message
        }
        val parts = buildList {
            add(message)
            if (frame != null) add("frame #${frame.level} ${frame.function} ${frame.location}".trim())
            if (focus != null) add("focus: $focus")
            if (warning != null) add("warning: $warning")
        }
        return parts.filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    private fun rebuild(snapshot: CudaFocusSnapshot) {
        val root = DefaultMutableTreeNode("CUDA focus")
        CudaFocusTreeBuilder.build(snapshot).forEach { append(root, it) }
        lastSelectedFrame = snapshot.selectedFrame
        treeModel.setRoot(root)
        expandMarked(root)
    }

    private fun expandMarked(node: DefaultMutableTreeNode) {
        val item = node.userObject as? CudaTreeItem
        val topLevel = (node.parent as? DefaultMutableTreeNode)?.userObject !is CudaTreeItem
        if (topLevel || item == null || item.node.expanded) tree.expandPath(TreePath(node.path))
        val children = node.children()
        while (children.hasMoreElements()) {
            expandMarked(children.nextElement() as DefaultMutableTreeNode)
        }
    }

    private fun append(parent: DefaultMutableTreeNode, node: CudaFocusNode) {
        val treeNode = DefaultMutableTreeNode(CudaTreeItem(node))
        parent.add(treeNode)
        if (node.children.isEmpty() && node.expandable) {
            // A placeholder gives the JTree an expansion handle; the first expand request asks MI.
            treeNode.add(DefaultMutableTreeNode("Loading..."))
        } else {
            node.children.forEach { append(treeNode, it) }
        }
    }

    override fun dispose() {
        disposed = true
        service.removeListener(stateListener)
    }

    private data class CudaTreeItem(val node: CudaFocusNode) {
        override fun toString(): String =
            if (node.detail.isBlank()) node.label else "${node.label}  ·  ${node.detail}"
    }
}
