/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class PluginDirectoryHardeningTest {

    @Test
    fun `manifestPath returns null when plugin json is missing`(@TempDir tempDir: Path) {
        val directory = PluginDirectory(Files.createDirectories(tempDir.resolve("plugin")))

        assertNull(directory.manifestPath())
    }

    @Test
    fun `manifestPath returns null when plugin json is a symlink outside the root`(@TempDir tempDir: Path) {
        val root = Files.createDirectories(tempDir.resolve("plugin"))
        val outside = Files.writeString(tempDir.resolve("outside.json"), "{}")
        val link = root.resolve("plugin.json")
        assumeTrue(createSymlink(link, outside), "symbolic links are not supported here")

        val directory = PluginDirectory(root)

        assertNull(directory.manifestPath())
    }

    @Test
    fun `manifestPath returns canonical path when plugin json is a symlink inside the root`(@TempDir tempDir: Path) {
        val root = Files.createDirectories(tempDir.resolve("plugin"))
        val target = Files.writeString(root.resolve("real-plugin.json"), "{}")
        val link = root.resolve("plugin.json")
        assumeTrue(createSymlink(link, target), "symbolic links are not supported here")

        val directory = PluginDirectory(root)

        assertEquals(target.toRealPath(), directory.manifestPath())
    }

    @Test
    fun `manifestPath returns null for a dangling symlink`(@TempDir tempDir: Path) {
        val root = Files.createDirectories(tempDir.resolve("plugin"))
        val link = root.resolve("plugin.json")
        assumeTrue(createSymlink(link, root.resolve("missing.json")), "symbolic links are not supported here")

        val directory = PluginDirectory(root)

        assertNull(directory.manifestPath())
    }

    @Test
    fun `readText returns null for a file larger than the cap`(@TempDir tempDir: Path) {
        val file = tempDir.resolve("large.txt")
        Files.write(file, ByteArray(PluginDirectory.MAX_READ_BYTES.toInt() + 1) { 'a'.code.toByte() })

        val directory = PluginDirectory(tempDir)

        assertNull(directory.readText("large.txt"))
    }

    @Test
    fun `readText returns content for a file exactly at the cap`(@TempDir tempDir: Path) {
        val cap = PluginDirectory.MAX_READ_BYTES.toInt()
        val content = "a".repeat(cap)
        Files.writeString(tempDir.resolve("exact.txt"), content)

        val directory = PluginDirectory(tempDir)

        assertEquals(content, directory.readText("exact.txt"))
    }

    @Test
    fun `readText returns null when the target is a directory`(@TempDir tempDir: Path) {
        Files.createDirectories(tempDir.resolve("subdir"))

        val directory = PluginDirectory(tempDir)

        assertNull(directory.readText("subdir"))
    }

    @Test
    fun `resolve rejects a symlink outside the root and accepts an in-root symlink`(@TempDir tempDir: Path) {
        val root = Files.createDirectories(tempDir.resolve("plugin"))
        val outside = Files.writeString(tempDir.resolve("secret.txt"), "secret")
        val inRoot = Files.writeString(root.resolve("real.txt"), "inside")
        val escapingLink = root.resolve("escape.txt")
        val internalLink = root.resolve("alias.txt")
        assumeTrue(createSymlink(escapingLink, outside), "symbolic links are not supported here")
        assumeTrue(createSymlink(internalLink, inRoot), "symbolic links are not supported here")

        val directory = PluginDirectory(root)

        assertNull(directory.resolve("escape.txt"))
        assertEquals(inRoot.toRealPath(), directory.resolve("alias.txt"))
    }

    private fun createSymlink(link: Path, target: Path): Boolean =
        runCatching { Files.createSymbolicLink(link, target) }.isSuccess
}
