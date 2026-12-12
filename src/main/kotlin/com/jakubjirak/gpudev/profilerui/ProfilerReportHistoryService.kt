package com.jakubjirak.gpudev.profilerui

import com.gpudev.accelerator.profiling.ProfilerReportKind
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.project.Project
import com.jakubjirak.gpudev.profilerui.model.ProfilerReportHistory
import com.jakubjirak.gpudev.profilerui.model.ProfilerReportHistoryEntry

/**
 * Project-scoped history of recently imported NCU/NSYS reports.
 *
 * The list logic lives in [ProfilerReportHistory]; this service only persists it next to the
 * other project GPU settings. Storing it with the project means reopening a project offers the
 * reports that belong to it, and a restart does not lose the list.
 */
@Service(Service.Level.PROJECT)
@State(
    name = "GpuDevProfilerReportHistory",
    storages = [Storage("gpu-dev-accelerator-project.xml")]
)
class ProfilerReportHistoryService : PersistentStateComponent<ProfilerReportHistoryService.State> {

    data class State(
        /** Newest first; see [ProfilerReportHistory] for ordering and size guarantees. */
        var entries: MutableList<ProfilerReportHistoryEntry> = mutableListOf()
    )

    private var myState = State()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        myState = state
    }

    override fun noStateLoaded() {
        myState = State()
    }

    fun entries(): List<ProfilerReportHistoryEntry> = myState.entries.toList()

    /** Records a successful import; importing the same path again refreshes its entry. */
    fun record(
        path: String,
        kind: ProfilerReportKind,
        summary: String?,
        now: Long = System.currentTimeMillis()
    ) {
        val entry = ProfilerReportHistoryEntry(
            path = path,
            kind = kind,
            importedAtEpochMs = now,
            summary = summary.orEmpty().trim()
        )
        myState.entries = ProfilerReportHistory.add(myState.entries, entry).toMutableList()
    }

    /** Removes an entry whose file no longer exists, so the UI does not keep a dead link. */
    fun remove(path: String) {
        myState.entries = ProfilerReportHistory.remove(myState.entries, path).toMutableList()
    }

    companion object {
        fun getInstance(project: Project): ProfilerReportHistoryService =
            project.getService(ProfilerReportHistoryService::class.java)
    }
}
