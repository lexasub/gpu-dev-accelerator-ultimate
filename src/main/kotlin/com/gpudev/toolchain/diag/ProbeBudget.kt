/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.diag

import com.gpudev.toolchain.settings.ToolchainProfile

/**
 * Hard UI-side deadline for one probe run: the profile's connection timeout plus a fixed grace for
 * the tool and GPU steps. The worker cannot outlive this and leave the wizard busy, because the
 * Swing timer forces a terminal "no answer" state at the deadline.
 */
internal object ProbeBudget {

    /** Grace beyond the connection timeout for the tool and GPU probes. */
    const val STEP_GRACE_MS = 60_000L

    fun budgetMs(profile: ToolchainProfile): Long =
        ToolchainWizardProbe.connectTimeoutMs(profile).toLong() + STEP_GRACE_MS
}
