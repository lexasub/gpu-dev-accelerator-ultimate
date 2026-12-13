/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.load

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Adversarial tests for the one function that decides whether a plugin may touch a path:
 * `PluginDirectory.resolve`. Every attack has to end in `null` and never in an exception, so a
 * hostile or merely broken `plugin.json` cannot read outside its own directory.
 *
 * Where the contract is silent this suite pins a behaviour down explicitly:
 * - `.` resolves to the root itself: it exists, is not absolute and does not escape.
 * - a symlink whose real target is still inside the root resolves normally, because containment
 *   is decided by the resolved target, not by the fact that a link is involved.
 */
class PluginDirectorySecurityTest {

    @Test
    fun `parent traversal and prefix lookalike directories never escape`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        // `plugin2` is a sibling whose name starts with the root's name. A string-prefix check
        // would accept `../plugin2/secret.txt`; a path-component check rejects it.
        val attacks = listOf("..", "../x", "a/../../x", "a/../b", "../plugin2/secret.txt")
        attacks.forEach { relative -> assertRejected(fixture.directory, relative) }
    }

    @Test
    fun `absolute paths are rejected on every platform`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        // The Windows forms are relative on Unix and absolute on Windows; both must yield null,
        // so the assertions hold on either kind of host.
        val attacks = listOf("/etc/passwd", "/", "C:\\Windows", "C:/Windows", "\\\\server\\share\\x")
        attacks.forEach { relative -> assertRejected(fixture.directory, relative) }
    }

    @Test
    fun `blank and whitespace-only input is rejected`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val attacks = listOf("", " ", "   ", "\t", "\n", " \t \r\n ")
        attacks.forEach { relative -> assertRejected(fixture.directory, relative) }
    }

    @Test
    fun `names with a NUL or an invalid character never throw`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        // NUL is invalid on every platform (InvalidPathException on Unix); U+0001 is invalid on
        // Windows only. Both must be reported as "no such path" rather than escaping as an error.
        val attacks = listOf("\u0000", "bad\u0000name.txt", "data/kernels.json\u0000", "data/kernels.json\u0001")
        attacks.forEach { relative -> assertRejected(fixture.directory, relative) }
    }

    @Test
    fun `a symlink pointing outside the root is rejected although its target exists`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val absoluteLink = fixture.root.resolve("escape.txt")
        assumeSymlink(absoluteLink, fixture.outside.resolve("secret.txt"), "filesystem refuses symbolic links")
        assertRejected(fixture.directory, "escape.txt")

        val relativeLink = fixture.root.resolve("escape-rel.txt")
        assumeSymlink(relativeLink, Path.of("..", "outside", "secret.txt"), "filesystem refuses relative symbolic links")
        assertRejected(fixture.directory, "escape-rel.txt")

        val danglingLink = fixture.root.resolve("dangling.txt")
        assumeSymlink(danglingLink, fixture.outside.resolve("missing.txt"), "filesystem refuses symbolic links")
        assertRejected(fixture.directory, "dangling.txt")
    }

    @Test
    fun `a symlinked directory pointing outside the root cannot be traversed`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val outsideBox = Files.createDirectories(fixture.outside.resolve("box"))
        Files.writeString(outsideBox.resolve("child.txt"), "outside child")
        assumeSymlink(fixture.root.resolve("linkdir"), outsideBox, "filesystem refuses symbolic links")

        // The link itself, the link with a trailing slash, and a real file behind the link.
        assertRejected(fixture.directory, "linkdir")
        assertRejected(fixture.directory, "linkdir/")
        assertRejected(fixture.directory, "linkdir/child.txt")
    }

    @Test
    fun `a symlink whose target stays inside the root resolves and reads through`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val link = fixture.root.resolve("alias.json")
        assumeSymlink(link, fixture.root.resolve("data/kernels.json"), "filesystem refuses symbolic links")

        val resolved = assertDoesNotThrow<Path?>(
            { fixture.directory.resolve("alias.json") },
            "resolve must not throw for a symlink that stays inside the root"
        )
        assertNotNull(resolved, "an in-root symlink must resolve")
        assertEquals(fixture.root.resolve("data/kernels.json").toRealPath(), resolved!!.toRealPath())
        assertEquals(fixture.kernelsText, fixture.directory.readText("alias.json"))
    }

    @Test
    fun `dot resolves to the root itself`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val resolved = assertDoesNotThrow<Path?>(
            { fixture.directory.resolve(".") },
            "resolve('.') must not throw"
        )
        // Chosen behaviour: '.' exists and does not escape the root, so it resolves to the root.
        // Callers still must not treat that directory as a plugin file.
        assertNotNull(resolved, "'.' must resolve to the root, not null")
        assertEquals(fixture.root.toRealPath(), resolved!!.toRealPath())
    }

    @Test
    fun `deep nested files, trailing slashes and redundant segments resolve inside the root`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        val deep = fixture.directory.resolve("nested/deep/dir/file.txt")
        assertEquals(fixture.deepText, fixture.directory.readText("nested/deep/dir/file.txt"))
        assertNotNull(deep, "a deep existing file must resolve")
        assertEquals(fixture.root.resolve("nested/deep/dir/file.txt").toRealPath(), deep!!.toRealPath())

        val directory = fixture.directory.resolve("nested//deep/./dir/")
        assertNotNull(directory, "a directory with a trailing slash must resolve")
        assertEquals(fixture.root.resolve("nested/deep/dir").toRealPath(), directory!!.toRealPath())

        val payload = fixture.directory.resolve("./data/./kernels.json")
        assertNotNull(payload, "redundant dot segments must be normalised")
        assertEquals(fixture.root.resolve("data/kernels.json").toRealPath(), payload!!.toRealPath())
        assertEquals(fixture.kernelsText, fixture.directory.readText("./data/./kernels.json"))
    }

    @Test
    fun `a case-only difference does not resolve on case sensitive filesystems`(@TempDir tempDir: Path) {
        val fixture = fixture(tempDir)
        Files.writeString(fixture.root.resolve("casetest.txt"), "case")
        assumeFalse(Files.exists(fixture.root.resolve("CASETEST.TXT")), "filesystem is case-insensitive")

        assertRejected(fixture.directory, "CASETEST.TXT")
        assertRejected(fixture.directory, "DATA/KERNELS.JSON")
    }

    @Test
    fun `readText returns null for missing and escaping paths and content for a normal file`(
        @TempDir tempDir: Path
    ) {
        val fixture = fixture(tempDir)
        assertEquals(fixture.kernelsText, fixture.directory.readText("data/kernels.json"))

        val missing = assertDoesNotThrow<String?>(
            { fixture.directory.readText("data/missing.json") },
            "readText must not throw for a missing file"
        )
        assertNull(missing, "readText must return null for a missing file")

        listOf("../outside/secret.txt", "../plugin2/secret.txt", "/etc/passwd", "").forEach { relative ->
            val escaped = assertDoesNotThrow<String?>(
                { fixture.directory.readText(relative) },
                "readText('$relative') must not throw"
            )
            assertNull(escaped, "readText('$relative') must return null, not outside content")
        }
    }

    private fun assertRejected(directory: PluginDirectory, relative: String) {
        val label = relative.replace("\u0000", "\\u0000").ifEmpty { "<blank>" }
        val resolved = assertDoesNotThrow<Path?>(
            { directory.resolve(relative) },
            "resolve('$label') must not throw"
        )
        assertNull(resolved, "resolve('$label') must be rejected but returned $resolved")
    }

    /**
     * Creates [link] -> [target], or skips [scenario] when the filesystem refuses to create the link
     * at all. The reason names the refusing exception, so a broken host shows up as a skip with a
     * diagnosis instead of a silently swallowed error that looks like a pass.
     */
    private fun assumeSymlink(link: Path, target: Path, scenario: String) {
        val refusal: String? = try {
            Files.createSymbolicLink(link, target)
            null
        } catch (e: UnsupportedOperationException) {
            // The JDK or the filesystem has no symbolic-link support at all.
            "unsupported operation: $e"
        } catch (e: IOException) {
            // e.g. EPERM from a sandbox denying symlink(2), or a read-only temporary directory.
            "I/O error: $e"
        } catch (e: SecurityException) {
            // e.g. a SecurityManager or host policy denying link creation.
            "security policy: $e"
        }
        assumeTrue(refusal == null, "$scenario: $refusal")
    }

    private fun fixture(tempDir: Path): Fixture {
        val kernelsText = """{ "sources": [] }"""
        val deepText = "deep file content"
        val root = Files.createDirectories(tempDir.resolve("plugin"))
        val outside = Files.createDirectories(tempDir.resolve("outside"))
        Files.createDirectories(root.resolve("a"))
        Files.createDirectories(root.resolve("data"))
        Files.createDirectories(root.resolve("nested/deep/dir"))
        Files.writeString(root.resolve("data/kernels.json"), kernelsText)
        Files.writeString(root.resolve("nested/deep/dir/file.txt"), deepText)
        Files.writeString(outside.resolve("secret.txt"), "outside secret")
        val sibling = Files.createDirectories(tempDir.resolve("plugin2"))
        Files.writeString(sibling.resolve("secret.txt"), "sibling secret")
        return Fixture(root, outside, kernelsText, deepText, PluginDirectory(root))
    }
}

/**
 * A plugin root plus a sibling directory outside it, both under one `@TempDir`, so an escape always
 * has a real, existing target and cleanup stays inside the JUnit-managed directory.
 */
private class Fixture(
    val root: Path,
    val outside: Path,
    val kernelsText: String,
    val deepText: String,
    val directory: PluginDirectory
)
