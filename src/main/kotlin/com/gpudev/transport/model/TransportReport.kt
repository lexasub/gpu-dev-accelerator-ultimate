/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.transport.model

/** Timestamp flavour declared by the report; [NONE] means the log carried no usable stamps. */
enum class TimestampMode { NONE, ISO, MONOTONIC, EPOCH_MS }

/**
 * One request parsed from the transport log.
 *
 * Optional numbers stay `null` when the document omits them, so the UI can render a placeholder
 * instead of a made-up zero. [retransmits] and [retransmittedChunks] are non-null because the
 * report expresses "no retransmit" as `0` and `[]`; the parser substitutes those only on absence.
 * [firstTokenMs] and [firstTokenLine] are optional non-negative measurements of when the first
 * token appeared and the log line it was observed on; either may be absent independently.
 *
 * The shape mirrors the report schema one-to-one, which is why it exceeds the parameter threshold.
 */
@Suppress("LongParameterList")
data class TransportRequest(
    val id: String,
    val kvBytes: Long?,
    val credits: Int?,
    val importedTokens: Int?,
    val retransmits: Int,
    val retransmittedChunks: List<Int>,
    val chunksTotal: Int?,
    val importMs: Long?,
    val logLine: Int?,
    val firstTokenMs: Long? = null,
    val firstTokenLine: Int? = null
)

/** Log-scanning totals; an absent counter is zero, exactly as the report contract defines. */
data class TransportCounters(
    val linesScanned: Long,
    val linesMatched: Long,
    val linesUnmatched: Long,
    val requests: Int,
    val patterns: Map<String, Int>
)

/** How timestamps were captured, plus the raw evidence patterns quoted from the log. */
data class TransportEvidence(
    val timestamp: TimestampMode,
    val patterns: Map<String, String>
)

/** One named phase of the transfer, measured in milliseconds. */
data class TransportPhase(val name: String, val ms: Long)

/**
 * Optional description of the KV transport itself, supplied by the report.
 *
 * [kind] is a free-form transport label such as `ram->vram`, `ssd->vram` or `vram->net->vram`.
 * It is never inferred by the IDE; without it the view stays transport-agnostic.
 */
data class TransportMeta(
    val kind: String?,
    val source: String? = null,
    val destination: String? = null
)

/** A complete parsed `transport-report` document. */
data class TransportReport(
    val schema: Int,
    val source: String?,
    val requests: List<TransportRequest>,
    val counters: TransportCounters,
    val phases: List<TransportPhase>,
    val evidence: TransportEvidence,
    val warnings: List<String>,
    val transport: TransportMeta? = null
)

/** Outcome of [TransportReportParser.parse]. */
sealed interface TransportParseResult {
    /** The document was understood. */
    data class Ok(val report: TransportReport) : TransportParseResult

    /** The document was rejected; [message] is short and safe to show to the user. */
    data class Failed(val message: String) : TransportParseResult
}
