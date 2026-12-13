/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.hostkit.launch

import com.gpudev.hostkit.remote.PathMapper
import com.gpudev.hostkit.remote.RemoteTarget

/**
 * Where one launch is meant to run, expressed without the application's settings types.
 *
 * A host application converts its own toolchain profile into this value, so the launch and session
 * components never learn what a "toolchain profile" is. Adding another backend means adding a case
 * here plus a converter on the application side, not editing the launch code.
 */
internal sealed interface LaunchTarget {

    /** Run on this machine; printed paths are already local. */
    data object Local : LaunchTarget

    /** Run on [remote] through a shared filesystem, whose paths [mapper] translates. */
    data class SharedFilesystem(
        val remote: RemoteTarget,
        val mapper: PathMapper,
        /** Name of the profile, used in the console header; never parsed. */
        val displayName: String
    ) : LaunchTarget

    /** The active backend cannot host this launch; [reason] is shown to the user verbatim. */
    data class Unsupported(val reason: String) : LaunchTarget
}
