/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.quality

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps `com.gpudev.hostkit` a reusable component library rather than a second copy of the domain.
 *
 * The package exists so another toolchain (a language, a framework, a different remote backend) can
 * host commands, debugs and profiler sessions without depending on CUDA, Vulkan or the plugin's
 * settings model. That only holds while the dependency arrow stays one-way, which is what these
 * guards check:
 *
 *  - `hostkit` never imports the application's domain packages, and never names a domain type even
 *    in KDoc or a fully qualified reference;
 *  - Swing/IDE-UI types stay in `hostkit.ui`, so the process/transport code stays headless-testable;
 *  - no subpackage grows into a catch-all: names such as `core`/`common`/`util` are rejected, every
 *    capability keeps a small file and public-API budget, and every subpackage is named in
 *    `hostkit/AGENTS.md` so a new capability has to explain itself there first.
 */
class HostkitBoundaryTest {

    private val root = File("src/main/kotlin/com/gpudev/hostkit")

    private val files: List<File> by lazy {
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.toList()
    }

    @Test
    fun `hostkit does not import the application domain`() {
        val offenders = files.flatMap { file ->
            importsOf(file).filter { imported -> isDomainImport(imported) }
                .map { "${file.relativeTo(root)}: $it" }
        }

        assertTrue(
            offenders.isEmpty(),
            "hostkit must stay independent of the application domain; move the dependency behind a " +
                "hostkit contract instead:\n" + offenders.joinToString("\n")
        )
    }

    @Test
    fun `swing and ide ui types stay in the ui subpackage`() {
        val uiPackages = setOf("javax.swing", "com.intellij.ui", "com.intellij.openapi.ui")
        val offenders = files
            .filter { it.parentFile.name != "ui" }
            .flatMap { file ->
                importsOf(file).filter { imported -> uiPackages.any { imported.startsWith(it) } }
                    .map { "${file.relativeTo(root)}: $it" }
            }

        assertTrue(
            offenders.isEmpty(),
            "only hostkit.ui may depend on Swing/IDE UI types; keep transports, path mapping and " +
                "launch planning headless:\n" + offenders.joinToString("\n")
        )
    }

    @Test
    fun `every subpackage is documented in the package guide`() {
        val guide = root.resolve("AGENTS.md")
        assertTrue(guide.isFile, "hostkit must keep its own AGENTS.md next to the code")

        val text = guide.readText()
        val undocumented = files
            .mapNotNull { file -> file.parentFile.name.takeIf { it != "hostkit" } }
            .toSortedSet()
            .filterNot { name -> text.contains("`$name`") }

        assertTrue(
            undocumented.isEmpty(),
            "a new hostkit subpackage is a new capability; document it in ${guide.path} so the " +
                "next agent knows what may move there: $undocumented"
        )
    }

    @Test
    fun `no subpackage becomes a catch-all`() {
        val bannedNames = setOf("core", "common", "util", "utils", "misc", "shared", "base", "model")
        val subpackages = files.mapNotNull { it.parentFile.name.takeIf { name -> name != "hostkit" } }.toSet()

        val banned = subpackages.filter { it.lowercase() in bannedNames }
        assertTrue(
            banned.isEmpty(),
            "capability packages must be named after what they do, not after their size: $banned"
        )
    }

    @Test
    fun `each subpackage keeps a small file and public api budget`() {
        val maxFiles = 20
        val maxPublicDeclarations = 10
        val violations = mutableListOf<String>()

        files.groupBy { it.parentFile }.forEach { (directory, packageFiles) ->
            val name = directory.name
            if (packageFiles.size > maxFiles) {
                violations += "$name has ${packageFiles.size} files (max $maxFiles); split it"
            }
            val publicDeclarations = packageFiles.flatMap { file ->
                file.readLines().filter { PUBLIC_DECLARATION.containsMatchIn(it) }
            }
            if (publicDeclarations.size > maxPublicDeclarations) {
                violations += "$name exposes ${publicDeclarations.size} public declarations " +
                    "(max $maxPublicDeclarations); narrow the surface"
            }
        }

        assertTrue(violations.isEmpty(), violations.joinToString("\n"))
    }

    @Test
    fun `no code or doc link points back into the domain`() {
        val offenders = files.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> DOMAIN_REFERENCE.containsMatchIn(line) }
                .map { (index, line) -> "${file.relativeTo(root)}:${index + 1}: ${line.trim()}" }
        }

        assertTrue(
            offenders.isEmpty(),
            "hostkit must not name application types, not even in KDoc; pass the fact in through a " +
                "contract instead:\n" + offenders.joinToString("\n")
        )
    }

    private fun importsOf(file: File): List<String> =
        file.readLines()
            .filter { it.startsWith("import ") }
            .map { it.removePrefix("import ").trim() }

    /** Any `com.gpudev.*` import that is not `com.gpudev.hostkit.*` points back into the domain. */
    private fun isDomainImport(imported: String): Boolean =
        imported.startsWith("com.gpudev.") && !imported.startsWith("com.gpudev.hostkit.")

    private companion object {
        /** Any `com.gpudev.*` reference that is not `com.gpudev.hostkit.*`. */
        val DOMAIN_REFERENCE = Regex("com\\.gpudev\\.(?!hostkit[.`\\s]|hostkit\\b)")

        /** Top-level declarations that are visible outside `hostkit`; `internal`/`private` are not. */
        val PUBLIC_DECLARATION = Regex(
            "^(?!internal |private )(class|data class|object|interface|sealed class|sealed interface|" +
                "enum class|fun|typealias|val|var) "
        )
    }
}
