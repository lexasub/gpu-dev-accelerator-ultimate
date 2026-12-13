/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.ncu

import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.NcuDeltaVerdict
import com.gpudev.profiler.model.NcuMetricDelta
import com.gpudev.profiler.model.label
import java.util.Locale

/**
 * Swing-free projection of an A/B NCU comparison: the rows to show, the highlighted top changes,
 * the header text and the cell formatting.
 *
 * The panel owns only widgets and colours. Keeping the projection here means the "which rows, what
 * do they say" rules can be tested without an IDE, and an export or a second view reuses the same
 * text instead of re-deriving it.
 */
internal object NcuDeltaProjection {

    /** How many of the biggest regressions/improvements the table tints. */
    const val TOP_ROWS = 3

    const val PLACEHOLDER: String = "Import an NCU report, then compare it against a second run."
    const val EMPTY: String = "Both reports contain no kernel metrics to compare."

    /** Rows in display order: largest relative change first, one-sided rows last. */
    fun rows(result: NcuComparisonResult?): List<NcuMetricDelta> = result?.sortedByImpact.orEmpty()

    /** The first [TOP_ROWS] regressions of [rows], in their display order. */
    fun topRegressions(rows: List<NcuMetricDelta>): Set<NcuMetricDelta> =
        rows.filter { it.verdict == NcuDeltaVerdict.REGRESSION }.take(TOP_ROWS).toSet()

    /** The first [TOP_ROWS] improvements of [rows], in their display order. */
    fun topImprovements(rows: List<NcuMetricDelta>): Set<NcuMetricDelta> =
        rows.filter { it.verdict == NcuDeltaVerdict.IMPROVEMENT }.take(TOP_ROWS).toSet()

    /**
     * Header text: the substitute while nothing is imported, the "nothing to compare" note for an
     * empty result, and otherwise both report labels, the summary line and the worst regression.
     */
    fun summaryText(result: NcuComparisonResult?): String = when {
        result == null -> PLACEHOLDER
        result.deltas.isEmpty() -> EMPTY
        else -> buildSummary(result)
    }

    fun verdictLabel(verdict: NcuDeltaVerdict): String = verdict.label

    fun formatNumber(value: Double?): String =
        if (value == null || value.isNaN()) MISSING else String.format(Locale.ROOT, "%.4g", value)

    fun formatSigned(value: Double?): String =
        if (value == null || value.isNaN()) MISSING else String.format(Locale.ROOT, "%+.4g", value)

    fun formatPercentFromCell(value: Double?): String =
        if (value == null || value.isNaN()) MISSING else String.format(Locale.ROOT, "%+.1f%%", value)

    fun formatPercent(value: Double?): String =
        if (value == null) MISSING else String.format(Locale.ROOT, "%+.1f%%", value * 100)

    private const val MISSING = "—"

    private fun buildSummary(result: NcuComparisonResult): String = buildString {
        result.baselineLabel?.let { append("A: ").append(it).append(" · ") }
        result.candidateLabel?.let { append("B: ").append(it).append(" · ") }
        append(result.summaryLine())
        result.regressions.maxByOrNull(NcuMetricDelta::impact)?.let { worst ->
            append(" · worst: ").append(worst.key.kernelLabel).append(" / ").append(worst.key.metricName)
            append(' ').append(formatPercent(worst.relativeDelta))
        }
    }
}
