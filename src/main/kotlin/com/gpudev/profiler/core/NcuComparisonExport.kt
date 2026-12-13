package com.gpudev.profiler.core

import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.NcuDeltaVerdict
import com.gpudev.profiler.model.NcuMetricDelta
import com.gpudev.profiler.model.label
import java.util.Locale

/**
 * One exportable A/B row. Values are pre-rendered strings so the CSV and Markdown writers make
 * exactly the same formatting decisions and tests can assert them without parsing a file.
 *
 * A missing side (a metric that only one report contains) and a delta that cannot be computed
 * (zero baseline) are the empty string, not `0` and not a placeholder: a spreadsheet must not
 * mistake "unknown" for a measurement.
 */
data class NcuComparisonExportRow(
    val kernel: String,
    val metric: String,
    val baseline: String,
    val candidate: String,
    val delta: String,
    val deltaPercent: String,
    val verdict: String,
    val direction: String
)

/**
 * Renders an [NcuComparisonResult] as CSV or Markdown.
 *
 * Columns are [columns], always in that order, and rows follow [NcuComparisonResult.sortedByImpact]
 * so the biggest change is first and identical results export byte-identically. CSV is RFC 4180
 * (quotes doubled, comma/quote/newline fields quoted) and contains only the header plus data rows,
 * so any spreadsheet or `cut -d,` reads it without a comment convention. Markdown escapes table
 * pipes and adds a header (A/B labels) and a summary footer (counts per verdict, worst regression).
 */
object NcuComparisonExport {
    val columns: List<String> = listOf("Kernel", "Metric", "A", "B", "Delta", "Delta %", "Verdict", "Direction")

    fun rows(result: NcuComparisonResult): List<NcuComparisonExportRow> =
        result.sortedByImpact.map { delta ->
            NcuComparisonExportRow(
                kernel = delta.key.kernelLabel,
                metric = delta.key.metricName,
                baseline = formatValue(delta.baselineValue),
                candidate = formatValue(delta.candidateValue),
                delta = formatSigned(delta.absoluteDelta),
                deltaPercent = delta.relativeDelta?.let { formatPercent(it * PERCENT) }.orEmpty(),
                verdict = delta.verdict.label,
                direction = delta.direction.label
            )
        }

    fun toCsv(result: NcuComparisonResult): String = buildString {
        appendLine(columns.joinToString(",") { ExportText.csvField(it) })
        rows(result).forEach { row ->
            row.cells()
                .mapIndexed { index, value ->
                    // A, B, Delta and Delta % are numbers the exporter formatted; text columns keep
                    // the spreadsheet formula guard.
                    if (index in NUMERIC_COLUMNS) ExportText.csvNumber(value) else ExportText.csvField(value)
                }
                .joinTo(this, ",")
            appendLine()
        }
    }

    private fun NcuComparisonExportRow.cells(): List<String> = listOf(
        kernel, metric, baseline, candidate, delta, deltaPercent, verdict, direction
    )

    fun toMarkdown(result: NcuComparisonResult): String = buildString {
        appendLine("# NCU A/B comparison")
        appendLine()
        appendLine("- Baseline (A): ${result.baselineLabel?.takeIf(String::isNotBlank) ?: "(not recorded)"}")
        appendLine("- Candidate (B): ${result.candidateLabel?.takeIf(String::isNotBlank) ?: "(not recorded)"}")
        appendLine()
        appendLine(markdownRow(columns))
        appendLine(columns.joinToString(" | ", prefix = "| ", postfix = " |") { "---" })
        rows(result).forEach { row ->
            appendLine(
                markdownRow(
                    listOf(
                        row.kernel,
                        row.metric,
                        row.baseline,
                        row.candidate,
                        row.delta,
                        row.deltaPercent,
                        row.verdict,
                        row.direction
                    )
                )
            )
        }
        appendLine()
        appendLine("## Summary")
        appendLine()
        summaryLines(result).forEach { appendLine("- $it") }
    }

    /** Summary footer lines, in a fixed order, for Markdown and tests. */
    fun summaryLines(result: NcuComparisonResult): List<String> = listOf(
        "Rows: ${result.deltas.size}",
        "Improvements: ${result.improvements.size}",
        "Regressions: ${result.regressions.size}",
        "No change: ${result.deltas.count { it.verdict == NcuDeltaVerdict.UNCHANGED }}",
        "Change (unknown direction): ${result.deltas.count { it.verdict == NcuDeltaVerdict.UNKNOWN }}",
        "Only in A: ${result.onlyInBaseline.size}",
        "Only in B: ${result.onlyInCandidate.size}",
        "Worst regression: ${worstRegressionLine(result)}"
    )

    private fun worstRegressionLine(result: NcuComparisonResult): String =
        result.regressions.maxByOrNull(NcuMetricDelta::impact)?.let { worst ->
            buildString {
                append(worst.key.kernelLabel)
                append(" / ")
                append(worst.key.metricName)
                val percent = worst.relativeDelta?.let { formatPercent(it * PERCENT) }
                if (!percent.isNullOrEmpty()) append(" ($percent)")
            }
        } ?: "none"

    private fun markdownRow(cells: List<String>): String =
        cells.joinToString(" | ", prefix = "| ", postfix = " |") { ExportText.markdownField(it) }

    private fun formatValue(value: Double?): String =
        if (value == null || value.isNaN()) "" else value.toString()

    private fun formatSigned(value: Double?): String = when {
        value == null || value.isNaN() -> ""
        value > 0.0 -> "+$value"
        else -> value.toString()
    }

    private fun formatPercent(value: Double): String = String.format(Locale.ROOT, "%+.1f%%", value)

    private const val PERCENT = 100.0

    /** Positions of [columns] that hold numbers: A, B, Delta, Delta %. */
    private val NUMERIC_COLUMNS = 2..5
}
