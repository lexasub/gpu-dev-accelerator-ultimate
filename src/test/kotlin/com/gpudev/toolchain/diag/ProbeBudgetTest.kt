/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainKind
import com.gpudev.toolchain.settings.ToolchainProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ProbeBudgetTest {

    @Test
    fun `budget is the profile connect timeout plus the per-step grace`() {
        val plugin = profile(ToolchainKind.PLUGIN_SSH_SHARED_FS).apply {
            remote.connectTimeoutSeconds = 10
        }
        assertEquals(15_000L + ProbeBudget.STEP_GRACE_MS, ProbeBudget.budgetMs(plugin))

        plugin.remote.connectTimeoutSeconds = 600
        assertEquals(60_000L + ProbeBudget.STEP_GRACE_MS, ProbeBudget.budgetMs(plugin))

        assertEquals(20_000L + ProbeBudget.STEP_GRACE_MS, ProbeBudget.budgetMs(local()))
        assertEquals(
            ProbeBudget.budgetMs(local()),
            ProbeBudget.budgetMs(profile(ToolchainKind.CLION_SSH_DEFAULT))
        )
    }

    private fun local(): ToolchainProfile =
        ToolchainProfile(id = "local", name = "Local", kind = ToolchainKind.LOCAL)

    private fun profile(kind: ToolchainKind): ToolchainProfile =
        ToolchainProfile(id = "draft", name = "Draft", kind = kind)
}
