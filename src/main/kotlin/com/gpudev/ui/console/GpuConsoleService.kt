/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.ui.console

import com.intellij.execution.filters.Filter
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.execution.filters.OpenFileHyperlinkInfo
import com.intellij.execution.filters.TextConsoleBuilderFactory
import com.intellij.execution.ui.ConsoleView
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.content.ContentFactory
import com.gpudev.toolchain.settings.ToolchainPresentation
import java.awt.datatransfer.StringSelection
import com.gpudev.toolchain.GpuToolchain
import com.gpudev.toolchain.ToolchainResolver
import com.gpudev.toolchain.exec.ExecutedCommand
import com.gpudev.toolchain.exec.PathMapper

/**
 * Owns the "GPU Dev" tool window console. All output from GPU tool
 * invocations lands here instead of modal dialogs.
 */
@Service(Service.Level.PROJECT)
class GpuConsoleService(private val project: Project) : Disposable {

    private var console: ConsoleView? = null

    fun print(header: String, body: String, error: Boolean = false) {
        val c = obtainConsole()
        if (c == null) {
            LOG.warn("GPU Dev console unavailable (tool window '$TOOL_WINDOW_ID' not found). Dropped: $header")
            return
        }
        c.print("=== $header ===\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        printProfileBanner(c)
        if (body.isNotBlank()) {
            c.print(body.trimEnd() + "\n\n", if (error) ConsoleViewContentType.ERROR_OUTPUT else ConsoleViewContentType.NORMAL_OUTPUT)
        }
        activate()
    }

    /**
     * Names the profile/host that produced the following output. Resolved here, in the single
     * place where tool output is printed, so no action has to remember to report it.
     */
    private fun printProfileBanner(console: ConsoleView) {
        val profile = runCatching { ToolchainResolver.resolve(project).profile }.getOrNull() ?: return
        console.print(ToolchainPresentation.consoleBanner(profile) + "\n", ConsoleViewContentType.SYSTEM_OUTPUT)
    }

    /**
     * Echoes the exact, redacted line that ran. The line is printed in the [COMMAND_PREFIX] shape
     * so [GpuCommandCopyFilter] can make it clickable; the filter copies the same text that
     * "Copy Command" would, including the working directory.
     */
    internal fun printCommand(command: ExecutedCommand) {
        val c = obtainConsole()
        if (c == null) {
            LOG.warn("GPU Dev console unavailable; command not echoed: ${command.command}")
            return
        }
        c.print(command.consoleLabel() + command.command + "\n", ConsoleViewContentType.SYSTEM_OUTPUT)
        activate()
    }

    private fun obtainConsole(): ConsoleView? {
        console?.let { return it }
        val toolWindow = ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID) ?: return null
        val c = TextConsoleBuilderFactory.getInstance().createBuilder(project).console
        c.addMessageFilter(GpuSourceLineFilter(project))
        c.addMessageFilter(GpuCommandCopyFilter())
        Disposer.register(this, c)
        val content = ContentFactory.getInstance().createContent(c.component, "Output", false)
        toolWindow.contentManager.addContent(content)
        console = c
        return c
    }

    private fun activate() {
        ToolWindowManager.getInstance(project).getToolWindow(TOOL_WINDOW_ID)?.show()
    }

    override fun dispose() {
        console = null
    }

    companion object {
        private val LOG = Logger.getInstance(GpuConsoleService::class.java)
        const val TOOL_WINDOW_ID = "GPU Dev"

        /** Console echo prefix for an executed command line; kept in sync with the copy filter. */
        const val COMMAND_PREFIX = "Command: "

        fun getInstance(project: Project): GpuConsoleService = project.getService(GpuConsoleService::class.java)
    }
}

/**
 * Turns the echoed command line into a clickable copy action, so every console entry can be
 * copied on its own without a per-entry UI. Only the text after the label is copied; the label may
 * carry a remote-origin note, for example `Command (plugin SSH remote): ssh ...`.
 */
internal class GpuCommandCopyFilter : Filter {

    private val prefix = Regex("^Command(?: \\([^)]*\\))?: ")

    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        val match = prefix.find(line) ?: return null
        val startOffset = entireLength - line.length + match.range.last + 1
        if (startOffset >= entireLength) return null
        return Filter.Result(startOffset, entireLength, CopyCommandHyperlink(line.substring(match.range.last + 1)))
    }
}

private class CopyCommandHyperlink(private val command: String) : HyperlinkInfo {
    override fun navigate(project: Project) {
        CopyPasteManager.getInstance().setContents(StringSelection(command + "\n"))
    }
}

/**
 * Makes nvcc/compute-sanitizer/cuda-gdb source references clickable.
 * Matches `path.cu(42): error ...` (nvcc) and `path.cu:42` (gcc-style/sanitizer/gdb).
 *
 * [mapper] pins the path translation for a long-lived console (the cuda-gdb session passes the
 * mapper of the profile it launched with). When it is `null`, the active toolchain adapter is asked
 * per line: [GpuToolchain.localPath] runs once per matching line on the EDT, and the adapter it
 * needs is cached per project (see [CachedToolExecutionAdapter]), so only the path mapping itself
 * is repeated here.
 */
class GpuSourceLineFilter(private val project: Project, private val mapper: PathMapper? = null) : Filter {

    private val patterns = listOf(
        Regex("""(/[^\s():]+\.(?:cu|cuh|metal|cl|c|cpp|cc|h|hpp|vert|frag|comp|geom|tesc|tese|glsl|hlsl))\((\d+)\)"""),
        Regex("""(/[^\s():]+\.(?:cu|cuh|metal|cl|c|cpp|cc|h|hpp|vert|frag|comp|geom|tesc|tese|glsl|hlsl)):(\d+)""")
    )

    override fun applyFilter(line: String, entireLength: Int): Filter.Result? {
        for (pattern in patterns) {
            val m = pattern.find(line)
            val file = m?.let {
                LocalFileSystem.getInstance().findFileByPath(localPath(it.groupValues[1]))
            } ?: continue
            val lineNumber = (m.groupValues[2].toIntOrNull() ?: 1) - 1
            val startOffset = entireLength - line.length + m.range.first
            return Filter.Result(
                startOffset,
                startOffset + (m.range.last - m.range.first + 1),
                OpenFileHyperlinkInfo(project, file, lineNumber.coerceAtLeast(0))
            )
        }
        return null
    }

    /** The path to open: translated back to the IDE's filesystem, or the printed path as a fallback. */
    private fun localPath(toolchainPath: String): String {
        val mapped = if (mapper != null) {
            mapper.toLocal(toolchainPath)
        } else {
            runCatching { GpuToolchain.localPath(project, toolchainPath) }.getOrNull()
        }
        return mapped ?: toolchainPath
    }
}
