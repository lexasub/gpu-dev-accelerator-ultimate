package com.gpudev.profiler.import

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.gpudev.profiler.model.NcuReportModel
import com.gpudev.profiler.model.NsysEvent
import com.gpudev.profiler.model.NsysEventKind
import com.gpudev.profiler.model.NsysReportModel
import com.gpudev.profiler.model.NsysTrack
import com.gpudev.profiler.model.NsysMetadata
import com.gpudev.profiler.model.ReportDiagnostic
import com.gpudev.profiler.model.ReportMetric
import com.gpudev.profiler.core.NcuReportPage
import com.gpudev.profiler.core.ProfilerMetric
import com.gpudev.profiler.core.ProfilerReportExecutor
import com.gpudev.profiler.core.NsysReportExport
import com.gpudev.hostkit.remote.ToolResult
import com.gpudev.profiler.nsys.NsysTableCatalog
import com.gpudev.profiler.nsys.NsysTableCoverage
import com.gpudev.profiler.nsys.NsysTableMapping
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import java.io.File
import java.io.FileReader

internal data class ImportedNcuReport(
    val model: NcuReportModel,
    val sourceMappedMetrics: List<ProfilerMetric>,
    val diagnostics: List<ReportDiagnostic>
)

internal data class ImportedNsysReport(
    val model: NsysReportModel,
    val diagnostics: List<ReportDiagnostic>
)

internal interface ProfilerReportOperations {
    fun importNcuPage(page: NcuReportPage, sourcePath: String? = null): ToolResult
    fun exportNsysJsonLines(): NsysReportExport
}

internal object ProfilerReportImportService {
    fun importNcu(project: Project, report: VirtualFile, sourcePath: String): ImportedNcuReport =
        importNcu(report.name, sourcePath, operations(project, report))

    internal fun importNcu(
        reportName: String,
        sourcePath: String,
        operations: ProfilerReportOperations
    ): ImportedNcuReport {
        val raw = operations.importNcuPage(NcuReportPage.RAW)
        if (!raw.success) {
            return ImportedNcuReport(
                NcuReportModel(reportName, emptyList()),
                emptyList(),
                listOf(ReportDiagnostic("Could not read NCU report: ${raw.combined}"))
            )
        }
        val source = operations.importNcuPage(NcuReportPage.SASS_SOURCE, sourcePath)
        val parsed = NcuCsvParser.parse(raw.stdout)
        val sourceMetrics = if (source.success) NcuSourcePageParser.parse(source.stdout) else emptyList()
        val diagnostics = buildList {
            addAll(parsed.diagnostics)
            if (source.success && sourceMetrics.isEmpty()) {
                add(ReportDiagnostic("NCU report has no source-correlated SASS metrics."))
            } else if (!source.success) {
                add(ReportDiagnostic("NCU source page unavailable: ${source.combined}"))
            }
        }
        return ImportedNcuReport(NcuReportModel(reportName, parsed.metrics), sourceMetrics, diagnostics)
    }

    fun importNsys(project: Project, report: VirtualFile): ImportedNsysReport =
        importNsys(report.name, operations(project, report))

    internal fun importNsys(reportName: String, operations: ProfilerReportOperations): ImportedNsysReport {
        val exported = operations.exportNsysJsonLines()
        if (exported is NsysReportExport.Failure) {
            return ImportedNsysReport(
                NsysReportModel(reportName, emptyList(), emptyList(), 0L),
                listOf(ReportDiagnostic("Could not export NSYS report: ${exported.result.combined}"))
            )
        }
        exported as NsysReportExport.Success
        return exported.output.use { file ->
            val parsed = NsysJsonLinesParser.parse(file.file, reportName)
            ImportedNsysReport(parsed.model, parsed.diagnostics)
        }
    }

    private fun operations(project: Project, report: VirtualFile) = object : ProfilerReportOperations {
        override fun importNcuPage(page: NcuReportPage, sourcePath: String?) =
            ProfilerReportExecutor.importNcuPage(project, report, page, sourcePath)

        override fun exportNsysJsonLines() = ProfilerReportExecutor.exportNsysJsonLines(project, report)
    }
}

internal data class NcuCsvResult(val metrics: List<ReportMetric>, val diagnostics: List<ReportDiagnostic>)

internal object NcuCsvParser {
    fun parse(csv: String): NcuCsvResult {
        val rows = parseCsvRows(csv)
        if (rows.isEmpty()) return NcuCsvResult(emptyList(), listOf(ReportDiagnostic("NCU raw page was empty.")))
        val headerIndex = rows.indexOfFirst { row ->
            row.any { it.trim().equals("Metric Name", ignoreCase = true) } &&
                row.any { it.trim().equals("Metric Value", ignoreCase = true) }
        }
        if (headerIndex < 0) {
            val diagnostic = ReportDiagnostic("Unrecognized NCU CSV page: metric columns not found.")
            return NcuCsvResult(emptyList(), listOf(diagnostic))
        }
        val headers = rows[headerIndex].map(String::trim)
        fun index(name: String) = headers.indexOfFirst { it.equals(name, ignoreCase = true) }
        val metricIndex = index("Metric Name")
        val valueIndex = index("Metric Value")
        val unitIndex = index("Metric Unit")
        val kernelIndex = headers.indexOfFirst { it.contains("Kernel Name", ignoreCase = true) }
        val metrics = rows.drop(headerIndex + 1).mapNotNull { row ->
            val value = row.getOrNull(valueIndex)?.let(::parseMetricNumber) ?: return@mapNotNull null
            val name = row.getOrNull(metricIndex)?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            ReportMetric(
                kernelName = row.getOrNull(kernelIndex)?.takeIf(String::isNotBlank),
                name = name,
                value = value,
                unit = row.getOrNull(unitIndex)?.trim().orEmpty()
            )
        }
        val diagnostics = if (metrics.isEmpty()) {
            listOf(ReportDiagnostic("NCU CSV contained no numeric metric rows."))
        } else {
            emptyList()
        }
        return NcuCsvResult(metrics, diagnostics)
    }

    private fun parseMetricNumber(value: String): Double? = value.trim().replace(",", "").toDoubleOrNull()

    internal fun parseCsvRows(text: String): List<List<String>> = CsvRowsBuilder(text).build()

    /**
     * Streaming CSV scanner. Kept in its own class so the quoting state machine stays local; the
     * cell/row flush rules are unchanged from the original single-pass parser.
     */
    private class CsvRowsBuilder(private val text: String) {
        private val rows = mutableListOf<List<String>>()
        private val row = mutableListOf<String>()
        private val cell = StringBuilder()
        private var quoted = false
        private var index = 0

        fun build(): List<List<String>> {
            while (index < text.length) step()
            finishRow()
            return rows
        }

        private fun step() {
            val char = text[index]
            when {
                char == '"' && quoted && index + 1 < text.length && text[index + 1] == '"' -> {
                    cell.append('"')
                    index++
                }
                char == '"' -> quoted = !quoted
                char == ',' && !quoted -> endCell()
                char == '\n' || char == '\r' -> if (!quoted) endRow(char) else cell.append(char)
                else -> cell.append(char)
            }
            index++
        }

        private fun endRow(char: Char) {
            if (char == '\r' && index + 1 < text.length && text[index + 1] == '\n') index++
            endCell()
            flushRow()
        }

        private fun endCell() {
            row.add(cell.toString())
            cell.setLength(0)
        }

        private fun flushRow() {
            if (row.any(String::isNotBlank)) rows.add(row.toList())
            row.clear()
        }

        private fun finishRow() {
            if (cell.isEmpty() && row.isEmpty()) return
            row.add(cell.toString())
            flushRow()
        }
    }
}

internal object NcuSourcePageParser {
    private val SOURCE_LINE = Regex(
        "^\\s*(?:\\d+\\s+)?(.+?\\.(?:cu|cuh|h|hpp)):(\\d+)(?:\\s+.*)?$",
        RegexOption.IGNORE_CASE
    )
    private val METRIC_VALUE = Regex(
        "\\b([A-Za-z][A-Za-z0-9_:.]+)\\s+([-+]?[0-9][0-9,.]*(?:[eE][-+]?\\d+)?)\\s*(%|[A-Za-z][A-Za-z0-9/^]*)?\\s*$"
    )
    private val FUNCTION = Regex("^\\s*Function\\s+(.+?)\\s*$")

    fun parse(sourcePage: String): List<ProfilerMetric> {
        var kernelName: String? = null
        return sourcePage.lineSequence().mapNotNull { row ->
            FUNCTION.matchEntire(row)?.let { kernelName = it.groupValues[1] }
            val source = SOURCE_LINE.matchEntire(row) ?: return@mapNotNull null
            val sourceLine = source.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val metric = METRIC_VALUE.find(row) ?: return@mapNotNull null
            val value = metric.groupValues[2].replace(",", "").toDoubleOrNull() ?: return@mapNotNull null
            ProfilerMetric(
                kernelName = kernelName,
                metricName = metric.groupValues[1],
                value = value,
                unit = metric.groupValues[3],
                sourceFile = source.groupValues[1],
                sourceLine = sourceLine
            )
        }.toList()
    }
}

internal object NsysJsonLinesParser {
    fun parse(file: File, reportName: String): ImportedNsysReport {
        val stringIds = mutableMapOf<Int, String>()
        val events = mutableListOf<NsysEvent>()
        val metadata = mutableMapOf<String, String>()
        val diagnostics = mutableListOf<ReportDiagnostic>()
        val seenTables = mutableSetOf<String>()

        readJsonLines(file) { record ->
            when (val table = record.string("table")) {
                "StringIds" -> {
                    val id = record.int("id")
                    val text = record.string("value")
                    if (id != null && text != null) stringIds[id] = text
                }
                "META_DATA_EXPORT", "META_DATA_CAPTURE" -> {
                    val name = record.string("name")
                    val value = record.string("value")
                    if (name != null && value != null) metadata[name] = value
                }
                null -> diagnostics.add(ReportDiagnostic("NSYS JSONL record has no table name."))
                else -> seenTables.add(table)
            }
        }
        readNsysEvents(file, stringIds, events)
        val tracks = events.map(NsysEvent::lane).distinct().sorted().map(::NsysTrack)
        val origin = events.minOfOrNull(NsysEvent::startNs) ?: 0L
        val end = events.maxOfOrNull(NsysEvent::endNs) ?: origin
        if (events.isEmpty()) {
            diagnostics.add(ReportDiagnostic("NSYS report contains no supported GPU or API activity events."))
        }
        NsysTableCoverage.diagnostics(seenTables, metadata).forEach { diagnostics.add(ReportDiagnostic(it)) }
        return ImportedNsysReport(
            NsysReportModel(
                reportName,
                tracks,
                events.sortedBy(NsysEvent::startNs),
                end - origin,
                NsysMetadata(metadata)
            ),
            diagnostics
        )
    }

    private fun readNsysEvents(
        file: File,
        stringIds: Map<Int, String>,
        events: MutableList<NsysEvent>
    ) {
        readJsonLines(file) { record ->
            val table = record.string("table") ?: return@readJsonLines
            val mapping = NsysTableCatalog.lookup(table) ?: return@readJsonLines
            val start = record.long("start") ?: return@readJsonLines
            val end = record.long("end") ?: return@readJsonLines
            if (start < 0 || end < start) return@readJsonLines
            events.add(toEvent(record, NsysActivityRow(table, mapping, start, end), stringIds))
        }
    }

    private data class NsysActivityRow(
        val table: String,
        val mapping: NsysTableMapping,
        val start: Long,
        val end: Long
    )

    private fun readJsonLines(file: File, onRecord: (JsonObject) -> Unit) {
        FileReader(file).use { reader ->
            reader.readLines().forEach { line ->
                val value = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull()
                    ?: return@forEach
                onRecord(value)
            }
        }
    }

    private fun toEvent(
        record: JsonObject,
        row: NsysActivityRow,
        stringIds: Map<Int, String>
    ): NsysEvent {
        val kernelId = record.int("demangledName") ?: record.int("mangledName") ?: record.int("shortName")
        return NsysEvent(
            eventName(record, row.mapping, kernelId, stringIds),
            row.mapping.kind,
            row.start,
            row.end,
            eventLane(record, row.mapping),
            eventDetails(record, row, kernelId, stringIds)
        )
    }

    private fun eventName(
        record: JsonObject,
        mapping: NsysTableMapping,
        kernelId: Int?,
        stringIds: Map<Int, String>
    ): String {
        val family = mapping.family.displayName
        val nameId = record.int("nameId")?.let(stringIds::get)
        val kernelName = kernelId?.let(stringIds::get)
        return when (mapping.kind) {
            NsysEventKind.KERNEL -> kernelName ?: "$family kernel"
            NsysEventKind.MEMCPY -> "$family memcpy"
            NsysEventKind.CUDA_API -> nameId ?: "CUDA API"
            NsysEventKind.API -> nameId ?: kernelName ?: "$family API"
            NsysEventKind.GPU_WORK -> nameId ?: kernelName ?: "$family GPU work"
        }
    }

    private fun eventLane(
        record: JsonObject,
        mapping: NsysTableMapping
    ): String = when (mapping.kind) {
        NsysEventKind.CUDA_API, NsysEventKind.API ->
            // globalTid is a 64-bit OS thread id: reading it with int() silently truncates it.
            "${mapping.family.displayName} API · thread ${record.long("globalTid") ?: 0}"
        else -> {
            val unit = record.int("streamId") ?: record.int("queueId") ?: record.int("contextId") ?: 0
            val device = record.int("deviceId") ?: record.int("gpu") ?: 0
            "GPU $device · ${mapping.family.gpuLaneUnit} $unit"
        }
    }

    private fun eventDetails(
        record: JsonObject,
        row: NsysActivityRow,
        kernelId: Int?,
        stringIds: Map<Int, String>
    ): Map<String, String> = buildMap {
        if (!row.mapping.isFirstClassCuda) put("table", row.table)
        kernelId?.let { put("kernelId", stringIds[it].orEmpty()) }
        record.int("correlationId")?.let { put("correlation", it.toString()) }
        record.long("bytes")?.let { put("bytes", it.toString()) }
        record.int("gridX")?.let { x ->
            put("grid", "$x×${record.int("gridY") ?: 0}×${record.int("gridZ") ?: 0}")
        }
        record.int("blockX")?.let { x ->
            put("block", "$x×${record.int("blockY") ?: 0}×${record.int("blockZ") ?: 0}")
        }
        record.int("registersPerThread")?.let { put("registers/thread", it.toString()) }
    }

    private fun JsonObject.string(name: String): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString

    private fun JsonObject.long(name: String): Long? = runCatching { get(name)?.asLong }.getOrNull()
    private fun JsonObject.int(name: String): Int? = runCatching { get(name)?.asInt }.getOrNull()
}
