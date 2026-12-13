/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.session

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

/** One `Profile from the IDE` output directory: `<timestamp>-<ncu|nsys>[-<n>]`. */
data class ProfilerRunDirectory(
    val directory: Path,
    val tool: ProfilerSessionTool,
    val timestamp: LocalDateTime,
    val sizeBytes: Long,
    val fileCount: Int,
    /**
     * Non-null when the directory cannot be deleted safely (a symlink was found inside, a file
     * could not be read, …). The run is still listed so the user sees why it is locked, but the
     * checkbox is disabled and [ProfilerRunCleanup.delete] refuses it.
     */
    val unsafeReason: String? = null
) {
    val name: String get() = directory.fileName.toString()
}

/** Result of listing the profiler root; [message] explains a missing or unreadable root. */
data class ProfilerRunScan(
    val root: Path,
    val runs: List<ProfilerRunDirectory>,
    val message: String? = null
)

/** Why one selected directory was not deleted. */
data class ProfilerCleanupFailure(val path: Path, val reason: String)

/**
 * What a cleanup attempt did. [deleted] is empty when the pre-flight check rejected the selection,
 * so a rejected or failed request never removes a partial set of directories.
 */
data class ProfilerCleanupOutcome(
    val deleted: List<ProfilerRunDirectory> = emptyList(),
    val reclaimedBytes: Long = 0L,
    val failure: ProfilerCleanupFailure? = null
)

/**
 * Scans and explicitly deletes `Profile from the IDE` run directories below
 * `<project>/.gpudev/profiler/`.
 *
 * The logic is Swing-free and profile-independent so it can be unit-tested against temporary
 * directories. Safety is enforced in layers: the root must be a real directory (never a symlink),
 * only direct children whose name matches the layout pattern are considered, symlinks are never
 * followed or deleted through, and every deletion is re-validated against the root immediately
 * before the tree is walked. A failure stops the batch so the remaining runs stay intact.
 */
object ProfilerRunCleanup {

    private val RUN_NAME = Regex("""^(\d{8}-\d{6})-(ncu|nsys)(?:-(\d+))?$""")

    private val TIMESTAMP_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("uuuuMMdd-HHmmss").withResolverStyle(ResolverStyle.STRICT)

    /** `<project>/.gpudev/profiler`, the only directory this feature writes to or deletes from. */
    fun profilerRoot(projectRoot: Path): Path =
        projectRoot.toAbsolutePath().normalize().resolve(ProfilerSessionLayout.RELATIVE_ROOT)

    /** Parses a run directory name; `null` for anything the layout did not produce. */
    fun parseName(name: String): Pair<ProfilerSessionTool, LocalDateTime>? {
        val match = RUN_NAME.matchEntire(name) ?: return null
        val tool = ProfilerSessionTool.entries.firstOrNull { it.id == match.groupValues[2] } ?: return null
        val timestamp = try {
            LocalDateTime.parse(match.groupValues[1], TIMESTAMP_FORMAT)
        } catch (e: DateTimeParseException) {
            return null
        }
        return tool to timestamp
    }

    /**
     * Lists the run directories, newest first. A missing root is not an error: it only means no
     * profiling run has written into this project yet.
     */
    fun scan(profilerRoot: Path): ProfilerRunScan {
        val root = profilerRoot.toAbsolutePath().normalize()
        val rootMessage = unsafePathComponent(root)?.let { "Refusing to scan $root: $it" }
            ?: when {
                !Files.exists(root, LinkOption.NOFOLLOW_LINKS) ->
                    "No profiling runs yet: $root does not exist."
                Files.isSymbolicLink(root) -> "Refusing to scan $root: it is a symbolic link."
                !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) -> "$root is not a directory."
                else -> null
            }
        if (rootMessage != null) {
            return ProfilerRunScan(root, emptyList(), rootMessage)
        }
        val entries = try {
            Files.newDirectoryStream(root).use { stream -> stream.toList() }
        } catch (e: IOException) {
            return ProfilerRunScan(root, emptyList(), unreadable(root, e))
        }
        val notes = mutableListOf<String>()
        val runs = entries.mapNotNull { entry -> runAt(entry, notes) }
            .sortedWith(
                compareByDescending<ProfilerRunDirectory> { it.timestamp }
                    .thenByDescending { it.name }
            )
        return ProfilerRunScan(root, runs, notes.takeIf { it.isNotEmpty() }?.joinToString(" "))
    }

    private fun runAt(entry: Path, notes: MutableList<String>): ProfilerRunDirectory? {
        val name = entry.fileName.toString()
        val parsed = parseName(name) ?: return null
        val unsafeComponent = unsafePathComponent(entry)
        if (unsafeComponent != null) {
            notes += "Skipped $name: $unsafeComponent"
            return null
        }
        if (Files.isSymbolicLink(entry)) {
            notes += "Skipped $name: symbolic links are never followed."
            return null
        }
        if (!Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
            notes += "Skipped $name: not a directory."
            return null
        }
        val measured = measure(entry)
        if (measured.unsafeReason != null) notes += "$name: ${measured.unsafeReason}"
        return ProfilerRunDirectory(
            directory = entry,
            tool = parsed.first,
            timestamp = parsed.second,
            sizeBytes = measured.sizeBytes,
            fileCount = measured.fileCount,
            unsafeReason = measured.unsafeReason
        )
    }

    private class Measurement(val sizeBytes: Long, val fileCount: Int, val unsafeReason: String?)

    /** Totals regular files without following links; a link or a read failure locks the run. */
    private fun measure(run: Path): Measurement {
        var bytes = 0L
        var files = 0
        var unsafe: String? = null
        try {
            Files.walkFileTree(run, emptySet(), Int.MAX_VALUE, object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    when {
                        attrs.isSymbolicLink -> unsafe = "contains a symbolic link and is not removed automatically"
                        attrs.isRegularFile -> {
                            bytes += attrs.size()
                            files++
                        }
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                    unsafe = "could not read ${file.fileName}: ${exc.localizedMessage ?: exc.javaClass.simpleName}"
                    return FileVisitResult.CONTINUE
                }
            })
        } catch (e: IOException) {
            unsafe = "could not be read: ${e.localizedMessage ?: e.javaClass.simpleName}"
        }
        return Measurement(bytes, files, unsafe)
    }

    /**
     * Deletes exactly the selected runs. The whole selection is validated before the first
     * directory is touched; if the pre-flight check fails, nothing is deleted. Deletion then runs
     * in order and stops at the first failure, leaving the not-yet-deleted runs intact.
     *
     * [protectedDirectories] lets callers pin run directories that are currently imported or in
     * use by an active profiling run.
     */
    fun delete(
        profilerRoot: Path,
        selected: List<ProfilerRunDirectory>,
        protectedDirectories: Set<Path> = emptySet()
    ): ProfilerCleanupOutcome {
        val root = profilerRoot.toAbsolutePath().normalize()
        val protectedNormalized = protectedDirectories.map { it.toAbsolutePath().normalize() }.toSet()
        val preflightFailure = if (selected.isEmpty()) {
            ProfilerCleanupFailure(root, "No profiling runs were selected.")
        } else {
            selected.firstNotNullOfOrNull { run ->
                rejection(root, run, protectedNormalized)?.let { reason ->
                    ProfilerCleanupFailure(run.directory, reason)
                }
            }
        }
        if (preflightFailure != null) {
            return ProfilerCleanupOutcome(failure = preflightFailure)
        }

        val deleted = mutableListOf<ProfilerRunDirectory>()
        var reclaimed = 0L
        var failure: ProfilerCleanupFailure? = null
        for (run in selected) {
            failure = deleteOne(root, run, protectedNormalized)
            if (failure != null) break
            deleted += run
            reclaimed += run.sizeBytes
        }
        return ProfilerCleanupOutcome(deleted, reclaimed, failure)
    }

    /**
     * Deletes one run, or explains why it was kept. Returning the reason instead of throwing keeps
     * the caller's loop with one exit: the deletion stops at the first run that must not go.
     */
    private fun deleteOne(
        root: Path,
        run: ProfilerRunDirectory,
        protectedDirectories: Set<Path>
    ): ProfilerCleanupFailure? {
        return try {
            val reason = rejection(root, run, protectedDirectories)
            if (reason != null) {
                ProfilerCleanupFailure(run.directory, reason)
            } else {
                deleteTree(run.directory)
                null
            }
        } catch (e: IOException) {
            ProfilerCleanupFailure(
                run.directory,
                "Could not delete it: ${e.localizedMessage ?: e.javaClass.simpleName}. " +
                    "The remaining selected runs were left intact."
            )
        } catch (e: SecurityException) {
            ProfilerCleanupFailure(
                run.directory,
                "Permission denied: ${e.localizedMessage ?: "the filesystem refused the delete"}. " +
                    "The remaining selected runs were left intact."
            )
        }
    }

    /** Re-checks everything at deletion time; a stale scan must not delete a replaced path. */
    private fun rejection(root: Path, run: ProfilerRunDirectory, protectedDirectories: Set<Path>): String? {
        val directory = run.directory.toAbsolutePath().normalize()
        val checks: List<() -> String?> = listOf(
            {
                unsafePathComponent(root)?.let {
                    "$root is unsafe: $it; refusing to delete it."
                }
            },
            {
                unsafePathComponent(directory)?.let {
                    "$directory is unsafe: $it; refusing to delete it."
                }
            },
            {
                if (directory.parent != root) {
                    "$directory is outside the profiler root $root; refusing to delete it."
                } else {
                    null
                }
            },
            {
                if (parseName(run.name) == null) {
                    "${run.name} does not match the <timestamp>-<ncu|nsys> run name pattern; refusing to delete it."
                } else {
                    null
                }
            },
            { run.unsafeReason?.let { "${run.name} $it; delete it manually after inspecting it." } },
            {
                if (directory in protectedDirectories) {
                    "${run.name} is currently in use by the IDE; remove the imported report first."
                } else {
                    null
                }
            },
            {
                if (Files.isSymbolicLink(directory)) {
                    "${run.name} is a symbolic link; refusing to delete it."
                } else {
                    null
                }
            },
            {
                if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
                    "${run.name} is no longer a directory; refresh the list and try again."
                } else {
                    null
                }
            }
        )
        return checks.firstNotNullOfOrNull { it() }
    }

    /** Deletes one run tree without following links; a link is removed, never traversed. */
    private fun deleteTree(directory: Path) {
        Files.walkFileTree(directory, emptySet(), Int.MAX_VALUE, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = throw exc

            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private fun unreadable(root: Path, error: IOException): String =
        "Could not read $root: ${error.localizedMessage ?: error.javaClass.simpleName}. " +
            "Check that the directory is readable, then try again."

    private fun unsafePathComponent(path: Path): String? {
        val absolute = path.toAbsolutePath().normalize()
        var current = absolute.root
        if (current != null) {
            if (Files.isSymbolicLink(current) ||
                (Files.exists(current, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS))
            ) {
                return "$current is symbolic link or is not a directory"
            }
        }
        for (part in absolute) {
            current = if (current == null) part else current.resolve(part)
            if (Files.isSymbolicLink(current)) {
                return "$current is a symbolic link"
            }
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS) &&
                !Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)
            ) {
                return "$current is not a directory"
            }
        }
        return null
    }

    /** `812 KiB` style size for dialogs and notifications, using binary units. */
    fun humanReadableSize(bytes: Long): String {
        val units = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB")
        var value = bytes.toDouble()
        var index = 0
        while (value >= UNIT && index < units.lastIndex) {
            value /= UNIT
            index++
        }
        return if (index == 0) {
            "$bytes B"
        } else {
            String.format(Locale.ROOT, "%.1f %s", value, units[index])
        }
    }

    private const val UNIT = 1024
}
