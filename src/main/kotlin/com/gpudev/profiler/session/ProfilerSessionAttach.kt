/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

/**
 * Attach support is a property of the *installed* CLI, not of the plugin: Nsight Systems moved
 * command shapes between releases and does not ship an attach-to-PID switch at all in 2026.3.
 *
 * The action therefore prints the tool's own help and only builds attach argv when the help text
 * advertises the switch. Parsing lives here, away from Swing and process code, so the accepted
 * contracts are unit-tested against the real help output captured from the QA host.
 */
internal object ProfilerSessionAttach {

    /** The help command whose output decides whether attach is available. */
    fun helpCommand(toolPath: String, tool: ProfilerSessionTool): List<String> = when (tool) {
        ProfilerSessionTool.NCU -> listOf(toolPath, "--help")
        ProfilerSessionTool.NSYS -> listOf(toolPath, "profile", "--help")
    }

    /**
     * True when [helpText] documents the attach shape this plugin builds.
     *
     * NCU advertises `--mode=attach` and `--process-id`; NSYS 2026.3 advertises neither, and its
     * `--attach` is rejected as an unrecognised option.
     */
    fun supports(tool: ProfilerSessionTool, helpText: String): Boolean = when (tool) {
        ProfilerSessionTool.NCU ->
            NCU_PROCESS_ID.containsMatchIn(helpText) && NCU_ATTACH_MODE.containsMatchIn(helpText)
        ProfilerSessionTool.NSYS -> NSYS_ATTACH.containsMatchIn(helpText)
    }

    /** Actionable explanation for a CLI whose help does not contain the attach switch. */
    fun unsupportedMessage(tool: ProfilerSessionTool): String = when (tool) {
        ProfilerSessionTool.NCU ->
            "The installed Nsight Compute CLI does not document --process-id, so it cannot attach " +
                "to a running process. Upgrade the CUDA Toolkit or profile the program from launch."
        ProfilerSessionTool.NSYS ->
            "The installed Nsight Systems CLI has no attach-to-PID switch: `nsys profile --attach " +
                "<pid>` is rejected as an unrecognised option (verified with nsys 2026.3.2). " +
                "Attach from the Nsight Systems GUI, or profile the program from launch instead."
    }

    private val NSYS_ATTACH = Regex("""(?m)^\s*--attach(?:[=\s]|$)""")
    private val NCU_PROCESS_ID = Regex("""(?m)^\s*--process-id(?:[=\s]|$)""")
    private val NCU_ATTACH_MODE = Regex("""(?m)^\s*attach\s*$""")
}
