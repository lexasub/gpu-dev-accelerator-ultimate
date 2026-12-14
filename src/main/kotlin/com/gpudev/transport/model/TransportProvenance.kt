/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

import java.util.Locale

/** Dominant transfer phase as derived from [TransportBudget.slices]. */
data class DominantPhase(val name: String, val ms: Long, val percent: Double)

/**
 * Pure provenance snapshot of a [TransportReport], ready for future UI consumers.
 *
 * The report schema has no structured field for unattributed credits or tokens (counters only
 * carry line/request totals and arbitrary pattern counts), so those two fields are derived from
 * free-form warnings: `true` when a warning reports the metric as unattributed, `null` when the
 * report carries no evidence either way. They are never `false`, because a silent report does not
 * prove that nothing was unattributed.
 */
data class ProvenanceSummary(
    val source: String,
    val timestamp: String,
    val requestCount: Int,
    val warningCount: Int,
    val unattributedCredits: Boolean?,
    val unattributedTokens: Boolean?,
    val dominantPhase: DominantPhase?
)

/** Pure summary and compact single-line rendering of transport report provenance. */
object TransportProvenance {
    private const val SOURCE_NOT_REPORTED = "source not reported"
    private const val DASH = "—"

    private val unattributedWord = Regex("\\bunattributed\\b")
    private val negatedUnattributed = Regex("\\b(?:no|not|without|zero|none|0)\\s+unattributed\\b")
    private val creditsWord = Regex("\\bcredits?\\b")
    private val tokensWord = Regex("\\btokens?\\b")
    private val clauseSplit = Regex("[;,.\\n]+")

    /** Builds the provenance snapshot without touching the Swing layer or inventing values. */
    fun summary(report: TransportReport): ProvenanceSummary {
        val slices = TransportBudget.slices(report.phases)
        val dominant = slices.maxByOrNull { it.percent }
        val warnings = report.warnings
        return ProvenanceSummary(
            source = sourceLabel(report.source),
            timestamp = timestampLabel(report.evidence.timestamp),
            requestCount = report.requests.size,
            warningCount = warnings.size,
            unattributedCredits = if (warningsMention(warnings, creditsWord)) true else null,
            unattributedTokens = if (warningsMention(warnings, tokensWord)) true else null,
            dominantPhase = dominant?.let { DominantPhase(it.name, it.ms, it.percent) }
        )
    }

    /** Compact single line; unknown parts render as an em dash rather than a fake zero. */
    fun line(summary: ProvenanceSummary): String {
        val unattributed = when {
            summary.unattributedCredits == true && summary.unattributedTokens == true -> "credits, tokens"
            summary.unattributedCredits == true -> "credits"
            summary.unattributedTokens == true -> "tokens"
            else -> DASH
        }
        val dominant = summary.dominantPhase?.let { phase ->
            "${phase.name} ${phase.ms} ms (${percentText(phase.percent)}%)"
        } ?: DASH
        return listOf(
            "source: ${summary.source}",
            "timestamps: ${summary.timestamp}",
            "requests: ${summary.requestCount}",
            "warnings: ${summary.warningCount}",
            "unattributed: $unattributed",
            "dominant: $dominant"
        ).joinToString(" · ")
    }

    private fun sourceLabel(source: String?): String =
        source?.takeIf { it.isNotBlank() } ?: SOURCE_NOT_REPORTED

    private fun timestampLabel(mode: TimestampMode): String = when (mode) {
        TimestampMode.NONE -> "none"
        TimestampMode.ISO -> "ISO 8601"
        TimestampMode.MONOTONIC -> "monotonic"
        TimestampMode.EPOCH_MS -> "epoch ms"
    }

    private fun warningsMention(warnings: List<String>, metric: Regex): Boolean =
        warnings.any { warning ->
            warning.lowercase(Locale.ROOT).split(clauseSplit).any { clause ->
                val cleaned = negatedUnattributed.replace(clause, " ")
                unattributedWord.containsMatchIn(cleaned) && metric.containsMatchIn(cleaned)
            }
        }

    private fun percentText(percent: Double): String {
        val safe = if (percent.isNaN()) 0.0 else percent.coerceIn(0.0, 100.0)
        return String.format(Locale.ROOT, "%.1f", safe)
    }
}
