/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.toolchain.debug.dap

/**
 * Validation of the DAP `attach` request before the adapter process is started.
 *
 * The old flow passed `pid = 0` to the adapter and relied on it to fail late. Failing here keeps the
 * message next to the configuration the user has to fix, and never starts a debugger for a request
 * that cannot succeed.
 */
internal object CudaGdbDapAttach {

    /**
     * Returns the positive PID from `processId`/`pid`, or throws with instructions that name both
     * supported discovery routes (the run-configuration picker and the raw `nvidia-smi` query).
     */
    fun requirePid(optionArgs: Map<String, Any?>): Int =
        CudaGdbDapRequest.attachPid(optionArgs) ?: error(missingPidMessage())

    fun missingPidMessage(): String = buildString {
        append("Attach needs a positive process id. Set \"pid\" (or \"processId\") in the DAP attach ")
        append("configuration, for example ")
        append(CudaGdbProcessList.attachJson(4242))
        append(". Use \"Select process…\" in a cuda-gdb run configuration (Attach to PID), or run ")
        append(CudaGdbProcessList.NVIDIA_SMI_QUERY)
        append(" on the target machine to list GPU processes.")
    }
}
