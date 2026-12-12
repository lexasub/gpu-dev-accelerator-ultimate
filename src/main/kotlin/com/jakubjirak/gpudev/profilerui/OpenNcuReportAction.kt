package com.jakubjirak.gpudev.profilerui

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

class OpenNcuReportAction : AnAction() {
    override fun actionPerformed(event: AnActionEvent) {
        event.project?.let(::importNcuReport)
    }
}
