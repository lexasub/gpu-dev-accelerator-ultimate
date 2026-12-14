/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.cli

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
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
 * `plugin-validator <pluginDir> [--quiet] [--json] [--strict] [--github]`.
 *
 * The whole contract is [run] returning an exit code and writing to an [Appendable]. It never exits
 * the process, never throws for bad input and never prints to a console, so both a build script and
 * a unit test observe exactly the text a user would see. [main] is the thin process shell around it.
 */
object PluginValidatorCli {
    /** The plugin validated: no errors, and no warnings when `--strict` is set. */
    const val EXIT_OK: Int = 0

    /** The plugin was validated and failed; its issues are on the output. */
    const val EXIT_INVALID: Int = 1

    /** The command line itself was wrong, so nothing was validated. */
    const val EXIT_USAGE: Int = 2

    /** Machine-readable identifier emitted in the `--json` report. */
    const val TOOL_NAME: String = "plugin-validator"

    /** Schema version of the `--json` report. */
    const val REPORT_VERSION: Int = 1

    private const val QUIET_FLAG: String = "--quiet"
    private const val JSON_FLAG: String = "--json"
    private const val GITHUB_FLAG: String = "--github"
    private const val STRICT_FLAG: String = "--strict"
    private const val HELP_FLAG: String = "--help"
    private const val SHORT_HELP_FLAG: String = "-h"
    private const val USAGE: String = "usage: plugin-validator <pluginDir> [--quiet]"

    private val HELP: String = """
        $USAGE
               plugin-validator --help

        Validate a plugin directory and print its issues.

        options:
          -h, --help   print this help and exit
          --quiet      hide warning lines in text output; print errors and the summary
          --json       print one machine-readable JSON report (warnings stay in its summary)
          --github     print GitHub Actions workflow annotations instead of text
          --strict     exit with code 1 when warnings are found

        example:
          plugin-validator ./my-plugin --strict

        Issue paths are plugin-relative (for example "plugin.json:id").

        exit codes:
          0  plugin is valid
          1  plugin is invalid, or warnings were found with --strict
          2  command line usage error
    """.trimIndent()

    /**
     * Validates the one plugin directory named on [args] and writes the report to [out].
     *
     * @return [EXIT_OK] when the report has no errors (and no warnings under `--strict`),
     *     [EXIT_INVALID] otherwise, [EXIT_USAGE] when [args] is not a valid command line.
     */
    fun run(args: List<String>, out: Appendable): Int {
        return when (val parsed = parse(args)) {
            Parsed.Help -> {
                out.appendLine(HELP)
                EXIT_OK
            }
            is Parsed.Usage -> {
                if (parsed.json) {
                    writeJson(null, parsed.directory, EXIT_USAGE, out, parsed.message)
                } else {
                    if (parsed.message != USAGE) {
                        out.appendLine(parsed.message)
                    }
                    out.appendLine(USAGE)
                }
                EXIT_USAGE
            }
            is Parsed.Valid -> {
                val invocation = parsed.invocation
                val report = validate(invocation.directory)
                val exitCode = exitCodeFor(report, invocation.strict)
                if (invocation.json) {
                    writeJson(report, invocation.directory, exitCode, out)
                } else if (invocation.github) {
                    writeGithub(report, invocation.quiet, out)
                } else {
                    writeReport(report, invocation.quiet, exitCode, out)
                }
                exitCode
            }
        }
    }

    /** One accepted command line. */
    private data class Invocation(
        val directory: String,
        val quiet: Boolean,
        val json: Boolean,
        val github: Boolean,
        val strict: Boolean
    )

    /** Result of parsing [args]. */
    private sealed class Parsed {
        object Help : Parsed()
        data class Valid(val invocation: Invocation) : Parsed()
        data class Usage(val directory: String, val json: Boolean, val message: String) : Parsed()
    }

    private class SplitArgs(
        val flags: Set<String>,
        val positional: List<String>,
        val unknown: String?
    )

    private fun splitArgs(args: List<String>): SplitArgs {
        val flags = mutableSetOf<String>()
        val positional = mutableListOf<String>()
        var unknown: String? = null
        for (arg in args) {
            when {
                arg == QUIET_FLAG || arg == JSON_FLAG || arg == GITHUB_FLAG || arg == STRICT_FLAG ||
                    arg == HELP_FLAG || arg == SHORT_HELP_FLAG -> flags.add(arg)
                arg.startsWith("-") -> if (unknown == null) unknown = arg
                else -> positional.add(arg)
            }
        }
        return SplitArgs(flags, positional, unknown)
    }

    private fun parse(args: List<String>): Parsed {
        val split = splitArgs(args)
        val flags = split.flags
        val positional = split.positional
        val unknownFlag = split.unknown
        val json = JSON_FLAG in flags
        val candidate = positional.singleOrNull().orEmpty()
        if (unknownFlag != null) {
            return Parsed.Usage(candidate, json, "unknown option: $unknownFlag")
        }
        if (HELP_FLAG in flags || SHORT_HELP_FLAG in flags) {
            return Parsed.Help
        }
        if (positional.size != 1) {
            return Parsed.Usage(candidate, json, USAGE)
        }
        return Parsed.Valid(
            Invocation(
                directory = positional.single(),
                quiet = QUIET_FLAG in flags,
                json = json,
                github = GITHUB_FLAG in flags,
                strict = STRICT_FLAG in flags
            )
        )
    }

    private fun exitCodeFor(report: ValidationReport, strict: Boolean): Int =
        if (!report.isValid || (strict && report.warnings.isNotEmpty())) {
            EXIT_INVALID
        } else {
            EXIT_OK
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

    private fun writeReport(report: ValidationReport, quiet: Boolean, exitCode: Int, out: Appendable) {
        for (issue in report.issues) {
            if (!quiet || issue.severity == Severity.ERROR) {
                out.appendLine(issue.toString())
            }
        }
        out.appendLine(summary(report, exitCode))
    }

    private fun summary(report: ValidationReport, exitCode: Int): String =
        if (exitCode == EXIT_OK) {
            "ok: ${report.issues.size} issue(s)"
        } else {
            "failed: ${report.errors.size} error(s), ${report.warnings.size} warning(s)"
        }

    private fun writeGithub(report: ValidationReport, quiet: Boolean, out: Appendable) {
        for (issue in report.issues) {
            if (quiet && issue.severity == Severity.WARNING) {
                continue
            }
            val level = if (issue.severity == Severity.ERROR) "error" else "warning"
            val file = issue.path.substringBefore(':')
            val location = if (file.endsWith(".json")) {
                val line = LINE_INDEX.find(issue.path)?.groupValues?.get(1)
                if (line != null) {
                    " file=${escapeGithub(file)},line=$line"
                } else {
                    " file=${escapeGithub(file)}"
                }
            } else {
                ""
            }
            out.appendLine("::$level$location::${escapeGithub(issue.message)}")
        }
    }

    private fun escapeGithub(value: String): String =
        value.replace("%", "%25")
            .replace("\r", "%0D")
            .replace("\n", "%0A")

    private val LINE_INDEX: Regex = Regex("""\[(\d+)]""")

    private fun writeJson(
        report: ValidationReport?,
        directory: String,
        exitCode: Int,
        out: Appendable,
        usageError: String? = null
    ) {
        val issues = JsonArray()
        var errors = 0
        var warnings = 0
        if (report != null) {
            for (issue in report.issues) {
                val entry = JsonObject()
                entry.addProperty("severity", issue.severity.name.lowercase())
                entry.addProperty("path", issue.path)
                entry.addProperty("message", issue.message)
                issues.add(entry)
                if (issue.severity == Severity.ERROR) {
                    errors++
                } else {
                    warnings++
                }
            }
        } else if (usageError != null) {
            val entry = JsonObject()
            entry.addProperty("severity", "error")
            entry.addProperty("path", "")
            entry.addProperty("message", usageError)
            issues.add(entry)
            errors = 1
        }

        val summary = JsonObject()
        summary.addProperty("errors", errors)
        summary.addProperty("warnings", warnings)
        summary.addProperty("issues", issues.size())

        val root = JsonObject()
        root.addProperty("tool", TOOL_NAME)
        root.addProperty("version", REPORT_VERSION)
        root.addProperty("directory", directory)
        root.addProperty("valid", exitCode == EXIT_OK)
        root.addProperty("exitCode", exitCode)
        root.add("summary", summary)
        root.add("issues", issues)

        out.appendLine(Gson().toJson(root))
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
