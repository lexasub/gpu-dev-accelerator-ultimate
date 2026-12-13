/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.profiler.ncu

import com.gpudev.profiler.model.MetricDirection
import com.gpudev.profiler.model.NcuComparisonResult
import com.gpudev.profiler.model.NcuDeltaVerdict
import com.gpudev.profiler.model.NcuMetricDelta
import com.gpudev.profiler.model.NcuMetricKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NcuDeltaProjectionTest {

    private fun delta(
        kernel: String? = "k",
        metric: String = "m",
        baseline: Double? = 100.0,
        candidate: Double? = 100.0,
        verdict: NcuDeltaVerdict = NcuDeltaVerdict.UNCHANGED
    ) = NcuMetricDelta(
        key = NcuMetricKey(kernel, metric),
        baselineValue = baseline,
        candidateValue = candidate,
        unit = "%",
        direction = MetricDirection.HIGHER_IS_BETTER,
        verdict = verdict
    )

    @Test
    fun `rows are empty without a result and sorted by impact otherwise`() {
        assertTrue(NcuDeltaProjection.rows(null).isEmpty())

        val small = delta(metric = "small", candidate = 110.0, verdict = NcuDeltaVerdict.IMPROVEMENT)
        val big = delta(metric = "big", candidate = 200.0, verdict = NcuDeltaVerdict.IMPROVEMENT)
        val oneSided = delta(
            metric = "only-a",
            candidate = null,
            verdict = NcuDeltaVerdict.ONLY_IN_BASELINE
        )
        val result = NcuComparisonResult(listOf(oneSided, small, big))

        assertEquals(listOf("big", "small", "only-a"), NcuDeltaProjection.rows(result).map { it.key.metricName })
    }

    @Test
    fun `only the three biggest regressions and improvements are highlighted`() {
        val regressions = (1..5).map {
            delta(metric = "r$it", baseline = 100.0, candidate = 100.0 + it, verdict = NcuDeltaVerdict.REGRESSION)
        }
        val improvements = (1..5).map {
            delta(metric = "i$it", baseline = 100.0, candidate = 100.0 - it, verdict = NcuDeltaVerdict.IMPROVEMENT)
        }
        val rows = NcuDeltaProjection.rows(NcuComparisonResult(regressions + improvements))

        val highlightedRegressions = NcuDeltaProjection.topRegressions(rows)
        val highlightedImprovements = NcuDeltaProjection.topImprovements(rows)

        assertEquals(3, highlightedRegressions.size)
        assertEquals(3, highlightedImprovements.size)
        assertEquals(setOf("r5", "r4", "r3"), highlightedRegressions.map { it.key.metricName }.toSet())
        assertEquals(setOf("i5", "i4", "i3"), highlightedImprovements.map { it.key.metricName }.toSet())
        assertTrue(highlightedRegressions.none { it.key.metricName.startsWith("i") })
    }

    @Test
    fun `the header explains the missing, empty and populated states`() {
        assertEquals(NcuDeltaProjection.PLACEHOLDER, NcuDeltaProjection.summaryText(null))
        assertEquals(
            NcuDeltaProjection.EMPTY,
            NcuDeltaProjection.summaryText(NcuComparisonResult(emptyList()))
        )

        val result = NcuComparisonResult(
            deltas = listOf(
                delta(kernel = "softmax", metric = "duration", baseline = 100.0, candidate = 150.0, verdict = NcuDeltaVerdict.REGRESSION)
            ),
            baselineLabel = "a.ncu-rep",
            candidateLabel = "b.ncu-rep"
        )

        val text = NcuDeltaProjection.summaryText(result)

        assertTrue(text.startsWith("A: a.ncu-rep · B: b.ncu-rep · 1 metric(s)"), text)
        assertTrue(text.contains("worst: softmax / duration +50.0%"), text)
    }

    @Test
    fun `a missing or non-numeric value renders as a dash`() {
        assertEquals("—", NcuDeltaProjection.formatNumber(null))
        assertEquals("—", NcuDeltaProjection.formatNumber(Double.NaN))
        assertEquals("—", NcuDeltaProjection.formatSigned(null))
        assertEquals("—", NcuDeltaProjection.formatPercentFromCell(Double.NaN))
        assertEquals("—", NcuDeltaProjection.formatPercent(null))
    }

    @Test
    fun `numbers keep four significant digits and signed formatting`() {
        assertEquals("1.235", NcuDeltaProjection.formatNumber(1.23456789))
        assertEquals("+0.5000", NcuDeltaProjection.formatSigned(0.5))
        assertEquals("-2.000", NcuDeltaProjection.formatSigned(-2.0))
        assertEquals("+12.3%", NcuDeltaProjection.formatPercentFromCell(12.34))
        assertEquals("+12.3%", NcuDeltaProjection.formatPercent(0.1234))
        assertEquals("-50.0%", NcuDeltaProjection.formatPercent(-0.5))
    }

    @Test
    fun `the verdict label is shared with the model vocabulary`() {
        assertEquals("Improvement", NcuDeltaProjection.verdictLabel(NcuDeltaVerdict.IMPROVEMENT))
        assertEquals("Only in B", NcuDeltaProjection.verdictLabel(NcuDeltaVerdict.ONLY_IN_CANDIDATE))
    }
}
