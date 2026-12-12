package com.gpudev.accelerator.profiling

/**
 * One export row: kernel, metric, value, unit and the mapped source/SASS/PTX lines.
 * Free of IDE types so rendering can be unit-tested without a platform fixture.
 */
data class ProfilerAnnotationRow(
    val kernel: String?,
    val metric: String,
    val value: Double,
    val unit: String,
    val sourceLine: Int?,
    val sassLines: List<Int>,
    val ptxLines: List<Int>
)

/**
 * Renders mapped profiler annotations as CSV or Markdown.
 *
 * Column order is fixed ([columns]). Row order follows the input list, so the
 * same annotations always produce byte-identical output. CSV uses RFC 4180
 * quoting (comma, quote and newline fields are quoted, quotes are doubled) and
 * LF line endings with a trailing newline. Markdown escapes pipes and folds
 * newlines into `<br>` so malformed kernel names cannot break the table.
 */
object ProfilerAnnotationExport {
    val columns: List<String> = listOf("Kernel", "Metric", "Value", "Unit", "Source line", "SASS lines", "PTX lines")

    fun rows(metrics: List<MappedProfilerMetric>): List<ProfilerAnnotationRow> = metrics.map { mapped ->
        ProfilerAnnotationRow(
            kernel = mapped.metric.kernelName,
            metric = mapped.metric.metricName,
            value = mapped.metric.value,
            unit = mapped.metric.unit,
            sourceLine = mapped.sourceLine,
            sassLines = mapped.sassOutputLines,
            ptxLines = mapped.ptxOutputLines
        )
    }

    fun toCsv(rows: List<ProfilerAnnotationRow>): String = buildString {
        appendLine(columns.joinToString(",") { csvField(it) })
        rows.forEach { row ->
            appendLine(
                listOf(
                    row.kernel.orEmpty(),
                    row.metric,
                    formatValue(row.value),
                    row.unit,
                    row.sourceLine?.toString().orEmpty(),
                    row.sassLines.joinToString(" "),
                    row.ptxLines.joinToString(" ")
                ).joinToString(",") { csvField(it) }
            )
        }
    }

    fun toMarkdown(rows: List<ProfilerAnnotationRow>): String = buildString {
        appendLine(markdownRow(columns))
        appendLine(columns.joinToString(" | ", prefix = "| ", postfix = " |") { "---" })
        rows.forEach { row ->
            appendLine(
                markdownRow(
                    listOf(
                        row.kernel.orEmpty(),
                        row.metric,
                        formatValue(row.value),
                        row.unit,
                        row.sourceLine?.toString().orEmpty(),
                        row.sassLines.joinToString(", "),
                        row.ptxLines.joinToString(", ")
                    )
                )
            )
        }
    }

    private fun markdownRow(cells: List<String>): String =
        cells.joinToString(" | ", prefix = "| ", postfix = " |") { mdField(it) }

    private fun formatValue(value: Double): String = value.toString()

    private fun csvField(value: String): String {
        val needsQuotes = value.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuotes) "\"${value.replace("\"", "\"\"")}\"" else value
    }

    private fun mdField(value: String): String =
        value.replace("\\", "\\\\").replace("|", "\\|").replace("\r\n", "<br>").replace("\n", "<br>").replace("\r", "<br>")
}
