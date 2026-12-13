/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime

class ProfilerRunCleanupTest {

    @TempDir
    lateinit var temp: Path

    private val profilerRoot: Path get() = ProfilerRunCleanup.profilerRoot(temp)

    // ---- name parsing -------------------------------------------------------------------

    @Test
    fun `run names parse the tool and second-resolution timestamp`() {
        val (tool, timestamp) = ProfilerRunCleanup.parseName("20261213-101500-ncu")!!
        assertEquals(ProfilerSessionTool.NCU, tool)
        assertEquals(LocalDateTime.of(2026, 12, 13, 10, 15, 0), timestamp)

        val (nsys, nsysTime) = ProfilerRunCleanup.parseName("20261214-090000-nsys")!!
        assertEquals(ProfilerSessionTool.NSYS, nsys)
        assertEquals(LocalDateTime.of(2026, 12, 14, 9, 0, 0), nsysTime)
    }

    @Test
    fun `a same-second suffix keeps the parsed tool and timestamp`() {
        val (tool, timestamp) = ProfilerRunCleanup.parseName("20261213-101500-nsys-3")!!
        assertEquals(ProfilerSessionTool.NSYS, tool)
        assertEquals(LocalDateTime.of(2026, 12, 13, 10, 15, 0), timestamp)
    }

    @Test
    fun `names outside the layout are rejected`() {
        val invalid = listOf(
            "profiler",
            "20261213-101500",
            "20261213-101500-foo",
            "20261213-101500-ncu-",
            "20261213-101500-ncu-x",
            "2026-12-13-ncu",
            "20261340-101500-ncu",
            "20261213-250000-ncu",
            "../20261213-101500-ncu"
        )
        invalid.forEach { name ->
            assertNull(ProfilerRunCleanup.parseName(name), "expected '$name' to be rejected")
        }
    }

    // ---- scanning -----------------------------------------------------------------------

    @Test
    fun `scan totals size and files and sorts newest first`() {
        run("20261213-101500-ncu") { dir ->
            Files.writeString(dir.resolve("profile.ncu-rep"), "abcde")
            Files.createDirectories(dir.resolve("nested"))
            Files.writeString(dir.resolve("nested/extra.txt"), "xy")
        }
        run("20261214-090000-nsys") { dir ->
            Files.writeString(dir.resolve("profile.nsys-rep"), "1234567890")
        }
        run("20261213-101500-ncu-2") { dir ->
            Files.writeString(dir.resolve("profile.ncu-rep"), "1")
        }

        val scan = ProfilerRunCleanup.scan(profilerRoot)

        assertNull(scan.message)
        assertEquals(
            listOf("20261214-090000-nsys", "20261213-101500-ncu-2", "20261213-101500-ncu"),
            scan.runs.map { it.name }
        )
        val oldest = scan.runs.last()
        assertEquals(7L, oldest.sizeBytes)
        assertEquals(2, oldest.fileCount)
        assertEquals(ProfilerSessionTool.NCU, oldest.tool)
        assertEquals(LocalDateTime.of(2026, 12, 13, 10, 15, 0), oldest.timestamp)
        assertNull(oldest.unsafeReason)
    }

    @Test
    fun `scan ignores entries that are not run directories`() {
        Files.createDirectories(profilerRoot)
        Files.writeString(profilerRoot.resolve("notes.txt"), "keep me")
        Files.createDirectories(profilerRoot.resolve("20261213-101500-foo"))
        run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "x") }

        val scan = ProfilerRunCleanup.scan(profilerRoot)

        assertEquals(listOf("20261213-101500-ncu"), scan.runs.map { it.name })
        assertTrue(Files.exists(profilerRoot.resolve("notes.txt")))
    }

    @Test
    fun `a missing profiler root is reported without throwing`() {
        val scan = ProfilerRunCleanup.scan(profilerRoot)

        assertTrue(scan.runs.isEmpty())
        assertNotNull(scan.message)
        assertTrue(scan.message!!.contains("does not exist"))
    }

    // ---- symlink refusal ----------------------------------------------------------------

    @Test
    fun `scan never follows a symlinked run directory`() {
        val outside = temp.resolve("outside-run")
        Files.createDirectories(outside)
        Files.writeString(outside.resolve("profile.ncu-rep"), "data")
        Files.createDirectories(profilerRoot)
        Files.createSymbolicLink(profilerRoot.resolve("20261213-101500-ncu"), outside)

        val scan = ProfilerRunCleanup.scan(profilerRoot)

        assertTrue(scan.runs.isEmpty())
        assertTrue(scan.message!!.contains("symbolic link"))
        assertTrue(Files.exists(outside.resolve("profile.ncu-rep")))
    }

    @Test
    fun `scan refuses a symlinked profiler root`() {
        val outside = temp.resolve("linked-root")
        Files.createDirectories(outside.resolve("20261213-101500-ncu"))
        Files.createDirectories(profilerRoot.parent)
        Files.createSymbolicLink(profilerRoot, outside)

        val scan = ProfilerRunCleanup.scan(profilerRoot)

        assertTrue(scan.runs.isEmpty())
        assertTrue(scan.message!!.contains("symbolic link"))
    }

    @Test
    fun `scan refuses a symlinked ancestor of the profiler root`() {
        val outside = temp.resolve("outside-project")
        val project = temp.resolve("project")
        Files.createDirectories(outside.resolve(".gpudev/profiler"))
        Files.createDirectories(project.parent)
        Files.createSymbolicLink(project, outside)
        val linkedRoot = project.resolve(".gpudev/profiler")

        val scan = ProfilerRunCleanup.scan(linkedRoot)

        assertTrue(scan.runs.isEmpty())
        assertTrue(scan.message!!.contains("symbolic link"))
    }

    @Test
    fun `a run containing a symlink is listed but refused for deletion`() {
        val outside = temp.resolve("secret.txt")
        Files.writeString(outside, "do not touch")
        val run = run("20261213-101500-ncu") { dir ->
            Files.writeString(dir.resolve("profile.ncu-rep"), "ok")
            Files.createSymbolicLink(dir.resolve("link.txt"), outside)
        }

        val scan = ProfilerRunCleanup.scan(profilerRoot)
        val listed = scan.runs.single()

        assertNotNull(listed.unsafeReason)
        assertTrue(listed.unsafeReason!!.contains("symbolic link"))

        val outcome = ProfilerRunCleanup.delete(profilerRoot, scan.runs)

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertNotNull(outcome.failure)
        assertEquals(run, outcome.failure!!.path.toAbsolutePath().normalize())
        assertTrue(Files.exists(run.resolve("profile.ncu-rep")))
        assertTrue(Files.exists(outside))
    }

    // ---- deletion -----------------------------------------------------------------------

    @Test
    fun `delete removes only the selected runs`() {
        val first = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("a"), "1234") }
        val second = run("20261214-090000-nsys") { dir -> Files.writeString(dir.resolve("b"), "12") }
        val kept = run("20261215-090000-ncu") { dir -> Files.writeString(dir.resolve("c"), "1") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)
        val selected = scan.runs.filter { it.directory == first || it.directory == second }

        val outcome = ProfilerRunCleanup.delete(profilerRoot, selected)

        assertNull(outcome.failure)
        assertEquals(2, outcome.deleted.size)
        assertEquals(6L, outcome.reclaimedBytes)
        assertFalse(Files.exists(first))
        assertFalse(Files.exists(second))
        assertTrue(Files.exists(kept.resolve("c")))
        assertTrue(Files.exists(profilerRoot))
    }

    @Test
    fun `delete refuses a directory outside the profiler root`() {
        Files.createDirectories(profilerRoot)
        val outside = temp.resolve("elsewhere/20261213-101500-ncu")
        Files.createDirectories(outside)
        Files.writeString(outside.resolve("profile.ncu-rep"), "keep")
        val forged = ProfilerRunDirectory(
            directory = outside,
            tool = ProfilerSessionTool.NCU,
            timestamp = LocalDateTime.of(2026, 12, 13, 10, 15, 0),
            sizeBytes = 4,
            fileCount = 1
        )

        val outcome = ProfilerRunCleanup.delete(profilerRoot, listOf(forged))

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertTrue(outcome.failure!!.reason.contains("outside the profiler root"))
        assertTrue(Files.exists(outside.resolve("profile.ncu-rep")))
    }

    @Test
    fun `delete refuses a selected directory that does not match the run pattern`() {
        Files.createDirectories(profilerRoot)
        val notARun = profilerRoot.resolve("renamed")
        Files.createDirectories(notARun)
        Files.writeString(notARun.resolve("r"), "x")
        val forged = ProfilerRunDirectory(
            directory = notARun,
            tool = ProfilerSessionTool.NCU,
            timestamp = LocalDateTime.of(2026, 12, 13, 10, 15, 0),
            sizeBytes = 1,
            fileCount = 1
        )

        val outcome = ProfilerRunCleanup.delete(profilerRoot, listOf(forged))

        assertTrue(outcome.deleted.isEmpty())
        assertTrue(outcome.failure!!.reason.contains("does not match"))
        assertTrue(Files.exists(notARun.resolve("r")))
    }

    @Test
    fun `delete refuses a protected run directory`() {
        val run = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "x") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, scan.runs, protectedDirectories = setOf(run))

        assertTrue(outcome.deleted.isEmpty())
        assertTrue(outcome.failure!!.reason.contains("currently in use"))
        assertTrue(Files.exists(run.resolve("r")))
    }

    @Test
    fun `delete refuses an empty selection`() {
        Files.createDirectories(profilerRoot)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, emptyList())

        assertNotNull(outcome.failure)
        assertTrue(outcome.failure!!.reason.contains("No profiling runs were selected"))
    }

    @Test
    fun `an emptied selection reports the normalized root and touches nothing`() {
        val kept = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "x") }
        val unnormalizedRoot = profilerRoot.resolve("nested").resolve("..")

        val outcome = ProfilerRunCleanup.delete(unnormalizedRoot, emptyList())

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertNotNull(outcome.failure)
        assertEquals(profilerRoot, outcome.failure!!.path)
        assertTrue(outcome.failure!!.reason.contains("No profiling runs were selected"))
        assertTrue(Files.exists(kept.resolve("r")))
        assertEquals(listOf("20261213-101500-ncu"), ProfilerRunCleanup.scan(profilerRoot).runs.map { it.name })
    }

    @Test
    fun `an out-of-root run rejects the whole batch before anything is deleted`() {
        val inside = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "x") }
        val elsewhere = temp.resolve("other-project/.gpudev/profiler/20261214-101500-ncu")
        Files.createDirectories(elsewhere)
        Files.writeString(elsewhere.resolve("profile.ncu-rep"), "keep")
        val forged = ProfilerRunDirectory(
            directory = elsewhere,
            tool = ProfilerSessionTool.NCU,
            timestamp = LocalDateTime.of(2026, 12, 14, 10, 15, 0),
            sizeBytes = 4,
            fileCount = 1
        )
        val scan = ProfilerRunCleanup.scan(profilerRoot)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, scan.runs + forged)

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertEquals(elsewhere, outcome.failure!!.path.toAbsolutePath().normalize())
        assertTrue(outcome.failure!!.reason.contains("outside the profiler root"))
        assertTrue(Files.exists(inside.resolve("r")))
        assertTrue(Files.exists(elsewhere.resolve("profile.ncu-rep")))
    }

    @Test
    fun `a protected run is rejected even when its path is not normalized`() {
        val idle = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "1") }
        val inUse = run("20261214-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "2") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)
        val protectedPath = inUse.resolve("..").resolve(inUse.fileName)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, scan.runs, protectedDirectories = setOf(protectedPath))

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertEquals(inUse, outcome.failure!!.path.toAbsolutePath().normalize())
        assertTrue(outcome.failure!!.reason.contains("currently in use"))
        assertTrue(Files.exists(idle.resolve("r")))
        assertTrue(Files.exists(inUse.resolve("r")))
    }

    // ---- failure path -------------------------------------------------------------------

    @Test
    fun `a vanished run fails the pre-flight check and leaves every other run intact`() {
        val first = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "x") }
        val second = run("20261214-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "y") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)
        Files.delete(second.resolve("r"))
        Files.delete(second)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, scan.runs)

        assertEquals(0L, outcome.reclaimedBytes)
        assertTrue(outcome.deleted.isEmpty())
        assertTrue(outcome.failure!!.reason.contains("no longer a directory"))
        assertEquals(second, outcome.failure!!.path.toAbsolutePath().normalize())
        assertTrue(Files.exists(first.resolve("r")))
    }

    @Test
    fun `a mid-batch failure reports the path and the work already done`() {
        val first = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "1234") }
        val second = run("20261214-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "12") }
        val kept = run("20261215-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "1") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)
        val selected = listOf(scan.runs.first { it.directory == first }, scan.runs.first { it.directory == second })
        // Selecting the same directory twice simulates a path that disappears while the batch runs.
        val duplicated = selected + selected.last()

        val outcome = ProfilerRunCleanup.delete(profilerRoot, duplicated)

        assertEquals(2, outcome.deleted.size)
        assertEquals(6L, outcome.reclaimedBytes)
        assertNotNull(outcome.failure)
        assertEquals(second, outcome.failure!!.path.toAbsolutePath().normalize())
        assertFalse(Files.exists(first))
        assertFalse(Files.exists(second))
        assertTrue(Files.exists(kept.resolve("r")))
    }

    @Test
    fun `deletion stops at the first rejected run and leaves the later runs on disk`() {
        val first = run("20261213-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "1234") }
        val second = run("20261214-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "12") }
        val later = run("20261215-101500-ncu") { dir -> Files.writeString(dir.resolve("r"), "1") }
        val scan = ProfilerRunCleanup.scan(profilerRoot)
        val firstRun = scan.runs.first { it.directory == first }
        val secondRun = scan.runs.first { it.directory == second }
        val laterRun = scan.runs.first { it.directory == later }
        // The repeated entry is gone once the batch reaches it again; that rejects it and stops the loop.
        val selected = listOf(firstRun, secondRun, secondRun, laterRun)

        val outcome = ProfilerRunCleanup.delete(profilerRoot, selected)

        assertEquals(2, outcome.deleted.size)
        assertEquals(6L, outcome.reclaimedBytes)
        assertEquals(second, outcome.failure!!.path.toAbsolutePath().normalize())
        assertTrue(outcome.failure!!.reason.contains("no longer a directory"))
        assertFalse(Files.exists(first))
        assertFalse(Files.exists(second))
        assertTrue(Files.exists(later.resolve("r")))
        assertTrue(Files.exists(profilerRoot))
    }

    // ---- formatting ---------------------------------------------------------------------

    @Test
    fun `sizes are rendered with binary units`() {
        assertEquals("0 B", ProfilerRunCleanup.humanReadableSize(0))
        assertEquals("1023 B", ProfilerRunCleanup.humanReadableSize(1023))
        assertEquals("2.0 KiB", ProfilerRunCleanup.humanReadableSize(2048))
        assertEquals("1.5 MiB", ProfilerRunCleanup.humanReadableSize((1024L * 1024L * 3L) / 2L))
        assertEquals("1.0 TiB", ProfilerRunCleanup.humanReadableSize(1024L * 1024L * 1024L * 1024L))
        assertEquals(
            "1.0 PiB",
            ProfilerRunCleanup.humanReadableSize(1024L * 1024L * 1024L * 1024L * 1024L)
        )
    }

    private fun run(name: String, fill: (Path) -> Unit): Path {
        val dir = profilerRoot.resolve(name)
        Files.createDirectories(dir)
        fill(dir)
        return dir
    }
}
