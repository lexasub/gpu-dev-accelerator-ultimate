/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.quality

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Keeps the legacy copyright header from spreading.
 *
 * Legacy files keep their original attribution (it must not be rewritten), but every new file
 * uses the `Alex (github.com/lexasub)` header. The checked-in allowlist is the exact set of
 * legacy files; it fails in both directions so a stale entry cannot silently linger either.
 */
class CopyrightHeaderTest {

    // Split so this guard's own source does not match the scan it performs.
    private val legacyMarker = "Jakub " + "Jir" + "\u00e1k"
    private val allowlistPath = "src/test/resources/legacy-copyright-files.txt"

    @Test
    fun `legacy copyright header appears only in allowlisted files`() {
        val root = File(".").canonicalFile
        val allowlistFile = File(root, allowlistPath)
        assertTrue(allowlistFile.isFile, "missing allowlist: $allowlistPath")

        val allowlist = allowlistFile.readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .toSet()

        val kotlinFiles = File(root, "src").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath }
            .filter { it.contains("/kotlin/") }
            .filterNot { it.split('/').contains("build") }
            .toList()

        assertTrue(kotlinFiles.isNotEmpty(), "no Kotlin sources found under src/**/kotlin")

        val unlisted = kotlinFiles
            .filter { File(root, it).readText().contains(legacyMarker) }
            .filterNot { it in allowlist }
            .sorted()

        assertTrue(
            unlisted.isEmpty(),
            "these files use the legacy '$legacyMarker' header but are not in $allowlistPath; " +
                "new files must use the 'Alex (github.com/lexasub)' header:\n" +
                unlisted.joinToString("\n")
        )

        val current = kotlinFiles.toSet()
        val missing = allowlist.filterNot { it in current }.sorted()
        assertTrue(
            missing.isEmpty(),
            "$allowlistPath lists files that no longer exist:\n" + missing.joinToString("\n")
        )

        val stale = allowlist.filter { entry ->
            val file = File(root, entry)
            !file.isFile || !file.readText().contains(legacyMarker)
        }.sorted()
        assertTrue(
            stale.isEmpty(),
            "$allowlistPath lists files that no longer contain '$legacyMarker':\n" +
                stale.joinToString("\n")
        )
    }
}
