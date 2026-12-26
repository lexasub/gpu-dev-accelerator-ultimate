/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.ui

import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea

/**
 * Makes a diagnostic label clickable: clicking opens the full text in a scrollable read-only
 * area with a Copy button. Hover tooltips are deliberately not used: long multi-line
 * diagnostics flicker or dismiss while the pointer is inside the label.
 */
internal fun installDiagnosticBehavior(label: JLabel) {
    label.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
    label.toolTipText = null
    label.addMouseListener(object : MouseAdapter() {
        override fun mouseClicked(e: MouseEvent) {
            val value = label.text?.takeIf { it.isNotBlank() } ?: return
            showDiagnosticDialog(label, value)
        }
    })
}

private fun showDiagnosticDialog(parent: JLabel, value: String) {
    val area = JTextArea(value).apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        caretPosition = 0
    }
    val scroll = JScrollPane(area).apply {
        preferredSize = Dimension(900, 400)
    }
    val copy = JButton("Copy").apply {
        addActionListener {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(value), null)
        }
    }
    val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 0, 0)).apply { add(copy) }
    val panel = JPanel(BorderLayout(0, 8)).apply {
        add(scroll, BorderLayout.CENTER)
        add(buttons, BorderLayout.SOUTH)
    }
    JOptionPane.showMessageDialog(parent, panel, "Diagnostics", JOptionPane.PLAIN_MESSAGE)
}
