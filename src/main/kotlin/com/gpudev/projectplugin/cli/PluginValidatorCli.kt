/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.cli

import com.gpudev.projectplugin.model.Severity
import com.gpudev.projectplugin.model.ValidationIssue
import com.gpudev.projectplugin.validate.PluginValidator
import com.gpudev.projectplugin.validate.ValidationReport
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Command-line form of [PluginValidator], usable from CI and by an agent:
 * `plugin-validator <pluginDir> [--quiet]`.
 *
 * The whole contract is [run] returning an exit code and writing to an [Appendable]. It never exits
 * the process, never throws for bad input and never prints to a console, so both a build script and
 * a unit test observe exactly the text a user would see. [main] is the thin process shell around it.
 */
object PluginValidatorCli {
    /** The plugin validated: no errors. */
    const val EXIT_OK: Int = 0

    /** The plugin was validated and failed; its issues are on the output. */
    const val EXIT_INVALID: Int = 1

    /** The command line itself was wrong, so nothing was validated. */
    const val EXIT_USAGE: Int = 2

    private const val QUIET_FLAG: String = "--quiet"
    private const val USAGE: String = "usage: plugin-validator <pluginDir> [--quiet]"

    /**
     * Validates the one plugin directory named on [args] and writes the report to [out].
     *
     * @return [EXIT_OK] when the report has no errors, [EXIT_INVALID] otherwise, [EXIT_USAGE] when
     *     [args] does not name exactly one directory.
     */
    fun run(args: List<String>, out: Appendable): Int {
        val invocation = parse(args)
        if (invocation == null) {
            out.appendLine(USAGE)
            return EXIT_USAGE
        }
        val report = validate(invocation.directory)
        writeReport(report, invocation.quiet, out)
        return if (report.isValid) EXIT_OK else EXIT_INVALID
    }

    /** One accepted command line, or `null` when [args] is not one. */
    private data class Invocation(val directory: String, val quiet: Boolean)

    private fun parse(args: List<String>): Invocation? {
        val positional = args.filterNot { it == QUIET_FLAG }
        if (positional.size != 1) {
            return null
        }
        val directory = positional.single()
        if (directory.startsWith("-")) {
            return null
        }
        return Invocation(directory, QUIET_FLAG in args)
    }

    private fun validate(directory: String): ValidationReport {
        val path = existingDirectory(directory)
            ?: return singleError(directory, "plugin directory does not exist")
        return try {
            PluginValidator().validate(path)
        } catch (failure: RuntimeException) {
            singleError(directory, "validation failed: ${failure.message ?: failure.javaClass.simpleName}")
        }
    }

    private fun existingDirectory(raw: String): Path? = try {
        Path.of(raw).takeIf { Files.isDirectory(it) }
    } catch (_: InvalidPathException) {
        null
    }

    private fun singleError(path: String, message: String): ValidationReport =
        ValidationReport(listOf(ValidationIssue(Severity.ERROR, path, message)))

    private fun writeReport(report: ValidationReport, quiet: Boolean, out: Appendable) {
        for (issue in report.issues) {
            if (!quiet || issue.severity == Severity.ERROR) {
                out.appendLine(issue.toString())
            }
        }
        out.appendLine(summary(report))
    }

    private fun summary(report: ValidationReport): String =
        if (report.isValid) {
            "ok: ${report.issues.size} issue(s)"
        } else {
            "failed: ${report.errors.size} error(s), ${report.warnings.size} warning(s)"
        }
}

/**
 * Process entry point: prints the report, then exits with its code.
 *
 * Exiting lives here and nowhere else, so [PluginValidatorCli.run] stays callable from a test or a
 * build step without taking the JVM down with it.
 */
fun main(args: Array<String>) {
    val buffer = StringBuilder()
    val exitCode = PluginValidatorCli.run(args.toList(), buffer)
    print(buffer)
    System.out.flush()
    exitProcess(exitCode)
}
