package com.jakubjirak.gpudev.profilerui

import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity

/** Ensures profiler source annotation lifecycle is installed for the project. */
class ProfilerAnnotationStartup : ProjectActivity {
    override suspend fun execute(project: Project) {
        ProfilerSourceAnnotationService.getInstance(project).rebuildAllOpenEditors()
    }
}
