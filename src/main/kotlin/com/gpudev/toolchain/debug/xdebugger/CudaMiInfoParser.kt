/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.xdebugger

/**
 * Pure parsers for the CUDA tables printed by cuda-gdb's `info cuda ...` commands.
 *
 * The formats are documented in the CUDA-GDB manual and are column oriented; every parser skips
 * headers, group headers, blank lines and malformed rows instead of throwing. That is deliberate:
 * a debugger session must keep working when a newer cuda-gdb adds a column.
 */
internal object CudaMiInfoParser {

    private const val DIM3 = """\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)\s*\)?"""
    private const val HEX = "0x[0-9a-fA-F]+"

    private val DEVICE_ROW = Regex("""^\s*(\*)?\s*(\d+)\s+(\S+)\s+(.+)$""")

    private val KERNEL_ROW = Regex(
        """^\s*(\*)?\s*(\d+)\s+(\d+|-)\s+(\d+)\s+(-?\d+)\s+(\S+)\s+($HEX)\s+""" +
            """$DIM3\s+$DIM3\s+(\S+)(?:\s+(.*))?$"""
    )

    private val BLOCK_RANGE_ROW = Regex(
        """^\s*(\*)?\s*$DIM3\s*$DIM3\s+(\d+)\s+(\S+)\s*$"""
    )

    private val BLOCK_ROW = Regex("""^\s*(\*)?\s*$DIM3\s+(\S+)\s+(\d+)\s+(\d+)\s*$""")

    // cuda-gdb 12.9 appends `First Active ThreadIdx` to every warp row; older releases stop at
    // the block index, so the trailing coordinate is optional.
    private val WARP_ROW = Regex(
        """^\s*(\*)?\s*(\d+)\s+($HEX)\s+($HEX)\s+($HEX)\s+(\d+|-)\s+$DIM3(?:\s+$DIM3)?\s*$"""
    )

    private val LANE_ROW = Regex(
        """^\s*(\*)?\s*(\d+)\s+(\S+)\s+($HEX|-)\s+\((\d+),(\d+),(\d+)\)\s*(.*)$"""
    )

    private val THREAD_ROW = Regex(
        """^\s*(\*)?\s*$DIM3\s*$DIM3\s+($HEX)\s+(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s+""" +
            """(\S*)\s+(\d*)\s*$"""
    )

    private val THREAD_RANGE_ROW = Regex(
        """^\s*(\*)?\s*$DIM3\s*$DIM3\s*$DIM3\s*$DIM3\s+(\d+)\s+($HEX)\s+(\S*)\s+(\d*)\s*$"""
    )

    private val KERNEL_GROUP = Regex("""^\s*Kernel\s+(-?\d+)\s*$""")

    private val DEVICE_SM_GROUP = Regex("""^\s*Device\s+(\d+)\s+SM\s+(\d+)\s*$""")

    private val DEVICE_SM_WARP_GROUP =
        Regex("""^\s*Device\s+(\d+)\s+SM\s+(\d+)\s+Warp\s+(\d+)\s*$""")

    fun parseDevices(text: String): List<CudaDeviceInfo> =
        text.lineSequence().mapNotNull(::parseDeviceLine).toList()

    fun parseKernels(text: String): List<CudaKernelInfo> =
        text.lineSequence().mapNotNull(::parseKernelLine).toList()

    fun parseBlocks(text: String): List<CudaBlockInfo> {
        val blocks = mutableListOf<CudaBlockInfo>()
        var kernel: Int? = null
        for (line in text.lineSequence()) {
            val header = KERNEL_GROUP.find(line)
            if (header != null) {
                kernel = header.groupValues[1].toIntOrNull()
            } else {
                parseBlockLine(line, kernel)?.let { blocks += it }
            }
        }
        return blocks
    }

    fun parseWarps(text: String): List<CudaWarpInfo> {
        val warps = mutableListOf<CudaWarpInfo>()
        var device = 0
        var sm = 0
        for (line in text.lineSequence()) {
            val header = DEVICE_SM_GROUP.find(line)
            if (header != null) {
                device = header.groupValues[1].toIntOrNull() ?: device
                sm = header.groupValues[2].toIntOrNull() ?: sm
            } else {
                parseWarpLine(line, device, sm)?.let { warps += it }
            }
        }
        return warps
    }

    fun parseLanes(text: String): List<CudaLaneInfo> {
        val lanes = mutableListOf<CudaLaneInfo>()
        var device = 0
        var sm = 0
        var warp = 0
        for (line in text.lineSequence()) {
            val header = DEVICE_SM_WARP_GROUP.find(line)
            if (header != null) {
                device = header.groupValues[1].toIntOrNull() ?: device
                sm = header.groupValues[2].toIntOrNull() ?: sm
                warp = header.groupValues[3].toIntOrNull() ?: warp
            } else {
                parseLaneLine(line, device, sm, warp)?.let { lanes += it }
            }
        }
        return lanes
    }

    fun parseThreads(text: String): List<CudaThreadInfo> {
        val threads = mutableListOf<CudaThreadInfo>()
        var kernel: Int? = null
        var device: Int? = null
        var sm: Int? = null
        for (line in text.lineSequence()) {
            val kernelHeader = KERNEL_GROUP.find(line)
            val deviceHeader = if (kernelHeader == null) DEVICE_SM_GROUP.find(line) else null
            when {
                kernelHeader != null -> kernel = kernelHeader.groupValues[1].toIntOrNull()
                deviceHeader != null -> {
                    device = deviceHeader.groupValues[1].toIntOrNull()
                    sm = deviceHeader.groupValues[2].toIntOrNull()
                }
                else -> parseThreadLine(line, kernel, device, sm)?.let { threads += it }
            }
        }
        return threads
    }

    private fun parseDeviceLine(raw: String): CudaDeviceInfo? {
        val match = DEVICE_ROW.find(raw)
        val tokens = match?.groupValues?.get(4)?.trim()?.split(Regex("""\s+""")) ?: emptyList()
        if (match == null || tokens.size < 8) return null
        val tail = tokens.takeLast(7)
        if (!tail[1].startsWith("sm_")) return null
        val index = match.groupValues[2].toIntOrNull()
        val smCount = tail[2].toIntOrNull()
        val warpsPerSm = tail[3].toIntOrNull()
        val lanesPerWarp = tail[4].toIntOrNull()
        if (index == null || smCount == null) return null
        if (warpsPerSm == null || lanesPerWarp == null) return null
        return CudaDeviceInfo(
            index = index,
            pciBusId = match.groupValues[3],
            name = tokens.dropLast(7).joinToString(" "),
            description = tail[0],
            smType = tail[1],
            smCount = smCount,
            warpsPerSm = warpsPerSm,
            lanesPerWarp = lanesPerWarp,
            focused = match.groupValues[1] == "*"
        )
    }

    private fun parseKernelLine(raw: String): CudaKernelInfo? {
        val match = KERNEL_ROW.find(raw) ?: return null
        val index = match.groupValues[2].toIntOrNull()
        val device = match.groupValues[4].toIntOrNull()
        val grid = match.groupValues[5].toIntOrNull()
        val gridDim = CudaDim3.fromGroups(match, 8)
        val blockDim = CudaDim3.fromGroups(match, 11)
        if (gridDim == null || blockDim == null) return null
        if (index == null || device == null) return null
        if (grid == null) return null
        val invocation = splitInvocation(match.groupValues[14], match.groupValues[15])
        return CudaKernelInfo(
            index = index,
            parent = match.groupValues[3].toIntOrNull(),
            device = device,
            grid = grid,
            status = match.groupValues[6],
            smMask = match.groupValues[7],
            gridDim = gridDim,
            blockDim = blockDim,
            name = invocation.first,
            args = invocation.second,
            focused = match.groupValues[1] == "*"
        )
    }

    /**
     * Splits the `Invocation` column into a kernel name and a readable argument list.
     *
     * cuda-gdb 12.9 prints `probeKernel(,args=[{name="out",value="0x7fffd1400000"},...])`, so the
     * name is everything before `(` and the MI-ish `args=` list is decoded into `out=0x...`.
     * Older releases print `vectorAdd parms=...` (name and args separated by a space), which the
     * second column already carries.
     */
    private fun splitInvocation(token: String, trailing: String): Pair<String, String> {
        val open = token.indexOf('(')
        if (open < 0) return token to trailing.trim()
        // When args contain spaces the regex splits the invocation across token/trailing; rejoin.
        val whole = if (!token.endsWith(")") && trailing.isNotEmpty()) "$token $trailing" else token
        val name = whole.substring(0, open)
        val inside = whole.substring(open + 1).removeSuffix(")")
        val raw = if (inside.isBlank()) trailing.trim() else inside
        return name to renderInvocationArguments(raw)
    }

    private fun renderInvocationArguments(raw: String): String {
        val text = raw.trim().removePrefix(",").trim()
        val listStart = text.indexOf("args=")
        if (listStart >= 0) {
            try {
                val value = CudaMiValueParser.parseValue(text.substring(listStart + "args=".length))
                if (value is CudaMiValue.Sequence) {
                    return value.values.joinToString(", ") { item ->
                        val fields = item as? CudaMiValue.Tuple
                        if (fields == null) {
                            (item as? CudaMiValue.Text)?.value.orEmpty()
                        } else {
                            "${fields.text("name") ?: "arg"}=${fields.text("value").orEmpty()}"
                        }
                    }
                }
            } catch (_: RuntimeException) {
                return text
            }
        }
        return text
    }

    private fun parseBlockLine(raw: String, kernel: Int?): CudaBlockInfo? {
        val range = BLOCK_RANGE_ROW.find(raw)
        if (range != null) {
            return CudaBlockInfo(
                blockIdx = CudaDim3.fromGroups(range, 2) ?: return null,
                kernel = kernel,
                toBlockIdx = CudaDim3.fromGroups(range, 5),
                count = range.groupValues[8].toIntOrNull(),
                state = range.groupValues[9],
                focused = range.groupValues[1] == "*"
            )
        }
        val single = BLOCK_ROW.find(raw) ?: return null
        return CudaBlockInfo(
            blockIdx = CudaDim3.fromGroups(single, 2) ?: return null,
            kernel = kernel,
            state = single.groupValues[5],
            device = single.groupValues[6].toIntOrNull(),
            sm = single.groupValues[7].toIntOrNull(),
            focused = single.groupValues[1] == "*"
        )
    }

    private fun parseWarpLine(raw: String, device: Int, sm: Int): CudaWarpInfo? {
        val match = WARP_ROW.find(raw) ?: return null
        return CudaWarpInfo(
            index = match.groupValues[2].toIntOrNull() ?: return null,
            device = device,
            sm = sm,
            activeLanesMask = match.groupValues[3],
            divergentLanesMask = match.groupValues[4],
            pc = match.groupValues[5],
            kernel = match.groupValues[6].toIntOrNull(),
            blockIdx = CudaDim3.fromGroups(match, 7),
            focused = match.groupValues[1] == "*"
        )
    }

    private fun parseLaneLine(raw: String, device: Int, sm: Int, warp: Int): CudaLaneInfo? {
        val match = LANE_ROW.find(raw) ?: return null
        return CudaLaneInfo(
            index = match.groupValues[2].toIntOrNull() ?: return null,
            device = device,
            sm = sm,
            warp = warp,
            state = match.groupValues[3],
            pc = match.groupValues[4],
            threadIdx = CudaDim3.fromGroups(match, 5) ?: return null,
            exception = match.groupValues[8].trim(),
            focused = match.groupValues[1] == "*"
        )
    }

    private fun parseThreadLine(
        raw: String,
        kernel: Int?,
        device: Int?,
        sm: Int?
    ): CudaThreadInfo? {
        val range = THREAD_RANGE_ROW.find(raw)
        if (range != null) {
            val blockIdx = CudaDim3.fromGroups(range, 2)
            val threadIdx = CudaDim3.fromGroups(range, 5)
            if (blockIdx == null || threadIdx == null) return null
            return CudaThreadInfo(
                kernel = kernel,
                blockIdx = blockIdx,
                threadIdx = threadIdx,
                device = device,
                sm = sm,
                pc = range.groupValues[15],
                fileName = range.groupValues[16],
                line = range.groupValues[17].toIntOrNull(),
                focused = range.groupValues[1] == "*"
            )
        }
        val single = THREAD_ROW.find(raw) ?: return null
        val blockIdx = CudaDim3.fromGroups(single, 2)
        val threadIdx = CudaDim3.fromGroups(single, 5)
        if (blockIdx == null || threadIdx == null) return null
        return CudaThreadInfo(
            kernel = kernel,
            blockIdx = blockIdx,
            threadIdx = threadIdx,
            device = single.groupValues[9].toIntOrNull(),
            sm = single.groupValues[10].toIntOrNull(),
            warp = single.groupValues[11].toIntOrNull(),
            lane = single.groupValues[12].toIntOrNull(),
            pc = single.groupValues[8],
            fileName = single.groupValues[13],
            line = single.groupValues[14].toIntOrNull(),
            focused = single.groupValues[1] == "*"
        )
    }

}
