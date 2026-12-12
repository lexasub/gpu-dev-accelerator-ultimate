/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
@file:Suppress(
    "ReturnCount",
    "LoopWithTooManyJumpStatements",
    "CyclomaticComplexMethod",
    "NestedBlockDepth",
    "TooManyFunctions",
    "ComplexCondition"
)

package com.gpudev.gpu.analysis

import kotlin.collections.iterator

/**
 * Text-level facts about CUDA kernel launches (`kernel<<<grid, block, shmem, stream>>>`) and
 * `__global__` kernel declarations. Everything here is deterministic and PSI-free so the
 * inspections and the inlay provider share one parser and one set of limits.
 *
 * Deliberately conservative: an expression is only evaluated when it resolves to an integer
 * from literals, simple arithmetic, `dim3(...)`, `#define` or `constexpr`/`const` declarations
 * in the same file. Anything else stays `null` ("unknown"), which callers must treat as "do not
 * report / do not show a number" rather than guessing.
 *
 * Comments and string/character literals are masked out first, so examples pasted into a
 * comment never produce findings.
 */
object CudaLaunchFacts {

    /** One `<<<grid, block[, shmem[, stream]]>>>` launch configuration. */
    data class Launch(
        val kernelName: String?,
        /** Kernel block size in threads when [blockExprRange] evaluates to a constant. */
        val blockThreads: Int?,
        /** Absolute range of the block argument inside the file text, trimmed. */
        val blockExprRange: IntRange?,
        /** Dynamic shared-memory argument in bytes, `null` when present but not evaluable. */
        val dynamicSharedBytes: Long?,
        val hasDynamicArgument: Boolean,
        /** Offset just after the closing `>>>`. */
        val launchEnd: Int
    )

    /** One `__global__` kernel definition. */
    data class Kernel(
        val name: String,
        /** Offset of the `__global__` token. */
        val signatureStart: Int,
        /** Offset of the opening `{`. */
        val bodyStart: Int,
        /** Offset of the matching `}` (inclusive). */
        val bodyEnd: Int
    )

    /**
     * Static `__shared__` usage of one kernel. [complete] is false when at least one declaration
     * could not be sized (unknown element type, non-constant array bound); callers must then
     * avoid reporting it or computing occupancy from it.
     */
    data class SharedMemoryUsage(
        val bytes: Long,
        val complete: Boolean,
        val firstDeclarationOffset: Int?
    )

    /**
     * Constant-evaluated `__launch_bounds__(maxThreadsPerBlock[, minBlocksPerSm])` of one kernel.
     * [minBlocksPerSm] is `null` for the one-argument form; [range] is the absolute range of the
     * `__launch_bounds__` token, so findings can point at the declaration.
     */
    data class LaunchBounds(
        val maxThreadsPerBlock: Int,
        val minBlocksPerSm: Int?,
        val range: IntRange
    )

    /** A parsed CUDA file: launches, kernels, and the constant table they resolve against. */
    class Parsed internal constructor(
        val text: String,
        internal val mask: BooleanArray,
        val constants: Map<String, Long>,
        val launches: List<Launch>,
        val kernels: List<Kernel>
    ) {
        fun findKernel(name: String?): Kernel? =
            name?.let { kernelName -> kernels.firstOrNull { it.name == kernelName } }

        /** Static shared memory declared at the top level of [kernel]'s body. */
        fun sharedMemory(kernel: Kernel): SharedMemoryUsage {
            var bytes = 0L
            var complete = true
            var firstOffset: Int? = null
            var depth = 0
            var i = kernel.bodyStart
            while (i <= kernel.bodyEnd) {
                if (!mask[i]) {
                    i++
                    continue
                }
                when {
                    text[i] == '{' -> {
                        depth++
                        i++
                    }
                    text[i] == '}' -> {
                        depth--
                        i++
                    }
                    depth == 1 && text.startsWith(SHARED_KEYWORD, i) && isWordStart(i) -> {
                        val end = statementEnd(i + SHARED_KEYWORD.length, kernel.bodyEnd)
                        val prefixStart = maxOf(
                            text.lastIndexOf(';', i),
                            text.lastIndexOf('{', i),
                            text.lastIndexOf('}', i)
                        ) + 1
                        val isExtern = EXTERN.containsMatchIn(text.substring(prefixStart, i)) ||
                            EXTERN.containsMatchIn(text.substring(i + SHARED_KEYWORD.length, end))
                        if (!isExtern) {
                            firstOffset = firstOffset ?: i
                            val usage = sharedStatementBytes(text.substring(i + SHARED_KEYWORD.length, end))
                            when {
                                usage == null -> Unit
                                usage < 0 -> complete = false
                                else -> bytes += usage
                            }
                        }
                        i = end + 1
                    }
                    else -> i++
                }
            }
            return SharedMemoryUsage(bytes, complete, firstOffset)
        }

        /**
         * Constant `__launch_bounds__` of [kernelName], or `null` when the kernel has none or the
         * arguments do not resolve to integers. The one-argument form yields a `null`
         * [LaunchBounds.minBlocksPerSm]; a third (cluster) argument is ignored.
         */
        @Suppress("ReturnCount")
        fun launchBounds(kernelName: String?): LaunchBounds? {
            val kernel = findKernel(kernelName) ?: return null
            val signature = text.substring(kernel.signatureStart, kernel.bodyStart)
            val bounds = LAUNCH_BOUNDS.find(signature) ?: return null
            val args = splitTopLevel(bounds.groupValues[1]).map { it.trim() }
            val maxThreads = args.getOrNull(0)
                ?.takeIf { it.isNotEmpty() }
                ?.let { evaluate(it, constants) }
                ?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
                ?: return null
            val minBlocks = args.getOrNull(1)
                ?.takeIf { it.isNotEmpty() }
                ?.let { evaluate(it, constants) }
                ?.takeIf { it in 1..Int.MAX_VALUE.toLong() }
            val start = kernel.signatureStart + bounds.range.first
            return LaunchBounds(
                maxThreadsPerBlock = maxThreads.toInt(),
                minBlocksPerSm = minBlocks?.toInt(),
                range = start until start + LAUNCH_BOUNDS_KEYWORD.length
            )
        }

        /**
         * Registers per thread implied by `__launch_bounds__(maxThreadsPerBlock, minBlocksPerSm)`.
         * The compiler keeps the kernel within this budget (spilling if needed), so it is a real
         * register allocation bound rather than a guess. `null` when the kernel has no
         * two-argument launch bounds.
         */
        @Suppress("ReturnCount")
        fun registerBudget(kernelName: String?, device: OccupancyCalculator.DeviceSpec): Int? {
            val bounds = launchBounds(kernelName) ?: return null
            val minBlocks = bounds.minBlocksPerSm ?: return null
            val registers = device.registersPerSm / (bounds.maxThreadsPerBlock * minBlocks)
            return registers.takeIf { it in 1..255 }
        }

        /** Bytes of one `__shared__` declaration; `null` for extern/dynamic, negative when unknown. */
        @Suppress("ReturnCount")
        private fun sharedStatementBytes(statement: String): Long? {
            val trimmed = statement.trim()
            if (trimmed.isEmpty()) return 0
            if (EXTERN.containsMatchIn(trimmed)) return null
            val declarators = splitTopLevel(trimmed)
            val first = declarators.firstOrNull()?.trim() ?: return -1
            val beforeInit = first.substringBefore('=')
            val match = DECLARATOR.find(beforeInit) ?: return -1
            val elementSize = elementSizeOf(beforeInit.substring(0, match.range.first)) ?: return -1
            var total = 0L
            for (declarator in declarators) {
                val declaration = declarator.trim().substringBefore('=')
                val declaratorMatch = DECLARATOR.find(declaration) ?: return -1
                var count = 1L
                for (bracket in ARRAY_BOUND.findAll(declaratorMatch.groupValues[2])) {
                    val bound = bracket.groupValues[1].trim()
                    if (bound.isEmpty()) return -1
                    val value = evaluate(bound, constants) ?: return -1
                    if (value <= 0 || value > Int.MAX_VALUE) return -1
                    count *= value
                }
                total += count * elementSize
            }
            return total
        }

        private fun statementEnd(from: Int, limit: Int): Int {
            var depth = 0
            var i = from
            while (i < limit) {
                if (mask[i]) {
                    when (text[i]) {
                        '(', '[', '{' -> depth++
                        ')', ']', '}' -> if (depth > 0) depth--
                        ';' -> if (depth == 0) return i
                    }
                }
                i++
            }
            return limit
        }

        private fun isWordStart(index: Int): Boolean {
            if (index == 0) return true
            val previous = text[index - 1]
            return !(previous.isLetterOrDigit() || previous == '_')
        }
    }

    private const val LAUNCH_BOUNDS_KEYWORD = "__launch_bounds__"
    private val LAUNCH_BOUNDS = Regex("""__launch_bounds__\s*\(([^)]*)\)""")
    private val EXTERN = Regex("""\bextern\b""")
    private val DEFINE = Regex("""(?m)^[ \t]*#[ \t]*define[ \t]+([A-Za-z_]\w*)[ \t]+([^\n\\]+)$""")
    private val CONST = Regex(
        """\b(?:constexpr|const)\s+(?:unsigned\s+|signed\s+)?""" +
            """(?:int|long|short|size_t|std::size_t|auto|unsigned|uint\d*_t|int\d*_t)\s+""" +
            """([A-Za-z_]\w*)\s*=\s*([^;,]+)"""
    )
    private const val SHARED_KEYWORD = "__shared__"
    private val ARRAY_BOUND = Regex("""\[([^\]]*)\]""")
    private val DECLARATOR = Regex("""([A-Za-z_]\w*)\s*((?:\[[^\]]*\])*)\s*$""")
    private val TYPE_NOISE = Regex("""\b(const|volatile|static|__restrict__|struct|class|register)\b""")
    private val SIGN_QUALIFIER = Regex("""\b(?:unsigned|signed)\b""")
    private val VECTOR_SUFFIX = Regex("""^(.*?)([234])$""")
    private val DIM3 = Regex("""^dim3\s*\((.*)\)$""", RegexOption.DOT_MATCHES_ALL)
    private val TRAILING_NAME = Regex("""([A-Za-z_]\w*)\s*$""")

    fun parse(text: String): Parsed {
        val mask = codeMask(text)
        val constants = intConstants(text, mask)
        return Parsed(text, mask, constants, parseLaunches(text, mask, constants), parseKernels(text, mask))
    }

    /** Integer constants declared in the file (`#define`, `constexpr`, `const`). */
    fun intConstants(text: String): Map<String, Long> = intConstants(text, codeMask(text))

    /**
     * Evaluates a constant integer expression: literals (decimal/hex, `u`/`l` suffixes),
     * identifiers from [constants], parentheses, `+ - * / %`, and `<< >>`. Returns `null` when
     * the expression cannot be fully resolved.
     */
    fun evaluate(expression: String, constants: Map<String, Long>): Long? {
        val tokens = tokenize(expression) ?: return null
        if (tokens.isEmpty()) return null
        return ExpressionParser(tokens, constants).parse()
    }

    /** Block size in threads for a block argument (`256`, `dim3(16, 16)`, `BLOCK`…). */
    @Suppress("ReturnCount")
    fun blockThreads(expression: String, constants: Map<String, Long>): Int? {
        val trimmed = expression.trim()
        val dim3 = DIM3.find(trimmed)
        val values: List<Long> = if (dim3 != null) {
            val args = splitTopLevel(dim3.groupValues[1]).map { it.trim() }
            if (args.isEmpty() || args.size > 3) return null
            args.map { evaluate(it, constants) ?: return null }
        } else {
            listOf(evaluate(trimmed, constants) ?: return null)
        }
        var total = 1L
        for (value in values) {
            if (value < 0) return null
            total *= value
            if (total > Int.MAX_VALUE) return null
        }
        return total.toInt()
    }

    private fun intConstants(text: String, mask: BooleanArray): Map<String, Long> {
        val raw = LinkedHashMap<String, String>()
        for (match in DEFINE.findAll(text)) {
            if (!isCodeAt(mask, match.range.first)) continue
            raw.putIfAbsent(match.groupValues[1], match.groupValues[2].substringBefore("//").trim())
        }
        for (match in CONST.findAll(text)) {
            if (!isCodeAt(mask, match.range.first)) continue
            raw.putIfAbsent(match.groupValues[1], match.groupValues[2].trim())
        }
        val resolved = LinkedHashMap<String, Long>()
        repeat(raw.size.coerceAtMost(8)) {
            for ((name, expression) in raw) {
                if (name in resolved) continue
                evaluate(expression, resolved)?.let { resolved[name] = it }
            }
        }
        return resolved
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun parseLaunches(text: String, mask: BooleanArray, constants: Map<String, Long>): List<Launch> {
        val launches = mutableListOf<Launch>()
        var from = 0
        while (true) {
            val open = indexOfMasked(text, "<<<", from, mask) ?: break
            val close = indexOfMasked(text, ">>>", open + 3, mask) ?: break
            from = close + 3
            val configStart = open + 3
            val ranges = splitTopLevelRanges(text, configStart, close)
            val blockRange = ranges.getOrNull(1)?.takeIf { it.first <= it.last }
            val blockExpr = blockRange?.let { text.substring(it.first, it.last + 1).trim() }
            val dynamicRange = ranges.getOrNull(2)?.takeIf { it.first <= it.last }
            launches.add(
                Launch(
                    kernelName = kernelNameBefore(text, open),
                    blockThreads = blockExpr?.let { blockThreads(it, constants) },
                    blockExprRange = blockRange,
                    dynamicSharedBytes = dynamicRange?.let {
                        evaluate(text.substring(it.first, it.last + 1).trim(), constants)
                    },
                    hasDynamicArgument = dynamicRange != null,
                    launchEnd = close + 3
                )
            )
        }
        return launches
    }

    private fun kernelNameBefore(text: String, launchStart: Int): String? {
        val window = text.substring(maxOf(0, launchStart - 200), launchStart).trimEnd()
        return Regex("""([A-Za-z_]\w*)\s*(?:<[^<>]*>)?\s*$""").find(window)?.groupValues?.get(1)
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun parseKernels(text: String, mask: BooleanArray): List<Kernel> {
        val kernels = mutableListOf<Kernel>()
        var from = 0
        while (true) {
            val global = indexOfMasked(text, "__global__", from, mask) ?: break
            val bodyStart = indexOfMasked(text, "{", global, mask) ?: break
            val bodyEnd = matchingBrace(text, mask, bodyStart) ?: break
            from = bodyStart
            val signature = text.substring(global, bodyStart)
            val paramsClose = signature.lastIndexOf(')')
            if (paramsClose < 0) continue
            val paramsOpen = signature.lastIndexOf('(', paramsClose)
            if (paramsOpen < 0) continue
            val name = TRAILING_NAME.find(signature.substring(0, paramsOpen))?.groupValues?.get(1) ?: continue
            kernels.add(Kernel(name, global, bodyStart, bodyEnd))
        }
        return kernels
    }

    private fun matchingBrace(text: String, mask: BooleanArray, open: Int): Int? {
        var depth = 0
        var i = open
        while (i < text.length) {
            if (mask[i]) {
                when (text[i]) {
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return null
    }

    /** Splits [text]`[from, to)` on top-level commas, returning inclusive ranges. */
    private fun splitTopLevelRanges(text: String, from: Int, to: Int): List<IntRange> {
        val ranges = mutableListOf<IntRange>()
        var depth = 0
        var start = from
        var i = from
        while (i < to) {
            when (text[i]) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    ranges.add(trimmedRange(text, start, i - 1))
                    start = i + 1
                }
            }
            i++
        }
        ranges.add(trimmedRange(text, start, to - 1))
        return ranges
    }

    private fun trimmedRange(text: String, start: Int, end: Int): IntRange {
        var first = start
        var last = end
        while (first <= last && text[first].isWhitespace()) first++
        while (last >= first && text[last].isWhitespace()) last--
        return first..last
    }

    private fun splitTopLevel(value: String): List<String> {
        val parts = mutableListOf<String>()
        var depth = 0
        var start = 0
        value.forEachIndexed { index, c ->
            when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> if (depth > 0) depth--
                ',' -> if (depth == 0) {
                    parts.add(value.substring(start, index))
                    start = index + 1
                }
            }
        }
        parts.add(value.substring(start))
        return parts
    }

    private fun indexOfMasked(text: String, needle: String, from: Int, mask: BooleanArray): Int? {
        var i = from
        while (i <= text.length - needle.length) {
            if (mask[i] && text.startsWith(needle, i)) return i
            i++
        }
        return null
    }

    private fun isCodeAt(mask: BooleanArray, index: Int): Boolean = index in mask.indices && mask[index]

    private fun elementSizeOf(typePrefix: String): Long? {
        val cleaned = typePrefix
            .replace(TYPE_NOISE, " ")
            .replace(SIGN_QUALIFIER, " ")
            .lowercase()
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (cleaned.isEmpty()) return null
        val vector = VECTOR_SUFFIX.find(cleaned)
        if (vector != null) {
            val base = scalarSize(vector.groupValues[1].trim())
            if (base != null) return base * vector.groupValues[2].toLong()
        }
        return scalarSize(cleaned)
    }

    private fun scalarSize(name: String): Long? = when (name) {
        "char", "int8_t", "uint8_t", "bool" -> 1
        "short", "ushort", "int16_t", "uint16_t", "half", "__half" -> 2
        "int", "uint", "float", "int32_t", "uint32_t" -> 4
        "long", "long long", "ulong", "double", "int64_t", "uint64_t",
        "size_t", "std::size_t", "uintptr_t" -> 8
        else -> null
    }

    /** True for every character that is real code (not inside a comment or string literal). */
    internal fun codeMask(text: String): BooleanArray {
        val mask = BooleanArray(text.length) { true }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    while (i < text.length && text[i] != '\n') {
                        mask[i] = false
                        i++
                    }
                }
                c == '/' && i + 1 < text.length && text[i + 1] == '*' -> {
                    mask[i] = false
                    mask[i + 1] = false
                    i += 2
                    while (i < text.length) {
                        mask[i] = false
                        if (text[i] == '*' && i + 1 < text.length && text[i + 1] == '/') {
                            mask[i + 1] = false
                            i += 2
                            break
                        }
                        i++
                    }
                }
                c == '"' || c == '\'' -> {
                    val quote = c
                    mask[i] = false
                    i++
                    while (i < text.length) {
                        if (text[i] == '\\' && i + 1 < text.length) {
                            mask[i] = false
                            mask[i + 1] = false
                            i += 2
                            continue
                        }
                        val character = text[i]
                        mask[i] = false
                        i++
                        if (character == quote) break
                    }
                }
                else -> i++
            }
        }
        return mask
    }

    private sealed interface Token {
        data class Number(val value: Long) : Token
        data class Identifier(val name: String) : Token
        data class Operator(val text: String) : Token
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private fun tokenize(expression: String): List<Token>? {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < expression.length) {
            val c = expression[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() -> {
                    if (c == '0' && i + 1 < expression.length &&
                        (expression[i + 1] == 'x' || expression[i + 1] == 'X')
                    ) {
                        val start = i + 2
                        i = start
                        while (i < expression.length && isHexDigit(expression[i])) i++
                        if (i == start) return null
                        tokens.add(Token.Number(expression.substring(start, i).toLongOrNull(16) ?: return null))
                    } else {
                        val start = i
                        while (i < expression.length && expression[i].isDigit()) i++
                        tokens.add(Token.Number(expression.substring(start, i).toLongOrNull() ?: return null))
                    }
                    while (i < expression.length && expression[i] in "uUlL") i++
                }
                c.isLetter() || c == '_' -> {
                    val start = i
                    while (i < expression.length && (expression[i].isLetterOrDigit() || expression[i] == '_')) i++
                    tokens.add(Token.Identifier(expression.substring(start, i)))
                }
                else -> {
                    val pair = expression.substring(i, minOf(i + 2, expression.length))
                    val operator = if (pair == "<<" || pair == ">>") pair else c.toString()
                    if (operator !in OPERATORS) return null
                    tokens.add(Token.Operator(operator))
                    i += operator.length
                }
            }
        }
        return tokens
    }

    private fun isHexDigit(c: Char): Boolean =
        c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    private val OPERATORS = setOf("+", "-", "*", "/", "%", "(", ")", "<<", ">>")

    private class ExpressionParser(
        private val tokens: List<Token>,
        private val constants: Map<String, Long>
    ) {
        private var position = 0

        fun parse(): Long? {
            val value = shift() ?: return null
            return if (position == tokens.size) value else null
        }

        private fun shift(): Long? {
            var value = additive() ?: return null
            while (true) {
                val operator = peekOperator() ?: return value
                if (operator != "<<" && operator != ">>") return value
                position++
                val right = additive() ?: return null
                if (right !in 0..63) return null
                value = if (operator == "<<") value shl right.toInt() else value shr right.toInt()
            }
        }

        private fun additive(): Long? {
            var value = multiplicative() ?: return null
            while (true) {
                val operator = peekOperator() ?: return value
                if (operator != "+" && operator != "-") return value
                position++
                val right = multiplicative() ?: return null
                value = if (operator == "+") value + right else value - right
            }
        }

        private fun multiplicative(): Long? {
            var value = unary() ?: return null
            while (true) {
                val operator = peekOperator() ?: return value
                if (operator != "*" && operator != "/" && operator != "%") return value
                position++
                val right = unary() ?: return null
                if ((operator == "/" || operator == "%") && right == 0L) return null
                value = when (operator) {
                    "*" -> value * right
                    "/" -> value / right
                    else -> value % right
                }
            }
        }

        private fun unary(): Long? {
            val token = tokens.getOrNull(position)
            return when {
                token is Token.Operator && token.text == "-" -> {
                    position++
                    unary()?.let { -it }
                }
                token is Token.Operator && token.text == "+" -> {
                    position++
                    unary()
                }
                token is Token.Operator && token.text == "(" -> {
                    position++
                    val value = shift() ?: return null
                    val close = tokens.getOrNull(position)
                    if (close !is Token.Operator || close.text != ")") return null
                    position++
                    value
                }
                token is Token.Number -> {
                    position++
                    token.value
                }
                token is Token.Identifier -> {
                    position++
                    constants[token.name]
                }
                else -> null
            }
        }

        private fun peekOperator(): String? =
            (tokens.getOrNull(position) as? Token.Operator)?.text
    }
}
