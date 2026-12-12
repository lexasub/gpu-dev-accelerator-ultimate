/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.runconfig

import com.intellij.execution.configurations.RunConfigurationOptions

/**
 * Persisted options for [CudaGdbRunConfiguration].
 *
 * Stored as plain option properties so the platform serializes them into the run configuration's
 * workspace/shared XML without a custom serializer. Field names are the stable storage keys.
 */
class CudaGdbRunConfigurationOptions : RunConfigurationOptions() {
    var mode by string(CudaGdbRunMode.LAUNCH.name)
    var executable by string("")
    var programArguments by string("")
    var workingDirectory by string("")
    var pid by string("")
    var gdbPath by string("")
    var extraArguments by string("")
    var quiet by property(false)
    var breakOnLaunch by property(false)
    var breakOnError by property(false)
    var noPagination by property(false)
    var runOnStart by property(false)
}
