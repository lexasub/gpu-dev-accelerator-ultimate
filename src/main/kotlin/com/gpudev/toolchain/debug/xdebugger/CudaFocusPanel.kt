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

    private lateinit var startButton: JButton
    private lateinit var refreshButton: JButton
    private lateinit var focusButton: JButton
    private lateinit var stepIntoButton: JButton
    private lateinit var stepOverButton: JButton
    private lateinit var continueButton: JButton
    private lateinit var interruptButton: JButton
    private lateinit var terminateButton: JButton

    private var lastSnapshot: CudaFocusSnapshot? = null

    private val stateListener: (CudaFocusService.State) -> Unit = { state ->
        ApplicationManager.getApplication().invokeLater { render(state) }
    }

    init {
        border = JBUI.Borders.empty(6)
        add(createToolbar(), BorderLayout.NORTH)
        tree.model = treeModel
        tree.showsRootHandles = true
        tree.isRootVisible = false
        tree.addTreeSelectionListener {
            focusButton.isEnabled = service.currentState().connected && selectedNode() != null
        }
        add(JBScrollPane(tree), BorderLayout.CENTER)
        status.border = JBUI.Borders.emptyTop(4)
        add(status, BorderLayout.SOUTH)
        service.addListener(stateListener)
        render(service.currentState())
    }

    private fun createToolbar(): JPanel {
        startButton = button("Start") { service.start() }
        refreshButton = button("Refresh") { service.refresh() }
        focusButton = button("Set Focus") { focusSelected() }
        stepIntoButton = button("Step Into") { service.stepInto() }
        stepOverButton = button("Step Over") { service.stepOver() }
        continueButton = button("Continue") { service.continueExecution() }
        interruptButton = button("Interrupt") { service.interrupt() }
        terminateButton = button("Terminate") { service.stop() }
        toolbar.add(startButton)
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

    private fun selectedNode(): CudaFocusNode? {
        val path = tree.selectionPath ?: return null
        val treeNode = path.lastPathComponent as? DefaultMutableTreeNode ?: return null
        return (treeNode.userObject as? CudaTreeItem)?.node
    }

    private fun focusSelected() {
        selectedNode()?.let { service.focus(it.focus) }
    }

    private fun render(state: CudaFocusService.State) {
        startButton.isEnabled = !state.connected
        refreshButton.isEnabled = state.connected
        focusButton.isEnabled = state.connected && selectedNode() != null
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
        val warning = state.snapshot.warnings.firstOrNull()
        val parts = buildList {
            add(state.message)
            if (focus != null) add("focus: $focus")
            if (warning != null) add("warning: $warning")
        }
        return parts.filter { it.isNotBlank() }.joinToString("  ·  ")
    }

    private fun rebuild(snapshot: CudaFocusSnapshot) {
        val root = DefaultMutableTreeNode("CUDA focus")
        CudaFocusTreeBuilder.build(snapshot).forEach { append(root, it) }
        treeModel.setRoot(root)
        for (index in 0 until root.childCount) {
            tree.expandPath(TreePath(root.getPath() + root.getChildAt(index)))
        }
    }

    private fun append(parent: DefaultMutableTreeNode, node: CudaFocusNode) {
        val treeNode = DefaultMutableTreeNode(CudaTreeItem(node))
        parent.add(treeNode)
        node.children.forEach { append(treeNode, it) }
    }

    override fun dispose() {
        service.removeListener(stateListener)
    }

    private data class CudaTreeItem(val node: CudaFocusNode) {
        override fun toString(): String =
            if (node.detail.isBlank()) node.label else "${node.label}  ·  ${node.detail}"
    }
}
