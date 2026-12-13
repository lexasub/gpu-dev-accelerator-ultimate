/*
 * Copyright (c) 2026 Alex (github.com/lexasub).
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.projectplugin.model

/** Which layer produced a resolved value. */
enum class Provenance { USER, PLUGIN, AUTO, NONE }

/**
 * A value plus the layer that won resolution.
 *
 * Precedence is `USER > PLUGIN > AUTO`. The UI shows [provenance] for every value so a plugin
 * value is never mistaken for a user setting.
 */
data class ResolvedValue<T>(
    val value: T?,
    val provenance: Provenance,
    val origin: String? = null
) {
    val isPresent: Boolean get() = value != null

    companion object {
        fun <T> user(value: T, origin: String? = null): ResolvedValue<T> =
            ResolvedValue(value, Provenance.USER, origin)

        fun <T> plugin(value: T, origin: String): ResolvedValue<T> =
            ResolvedValue(value, Provenance.PLUGIN, origin)

        fun <T> auto(value: T?): ResolvedValue<T> = ResolvedValue(value, Provenance.AUTO)

        fun <T> none(): ResolvedValue<T> = ResolvedValue(null, Provenance.NONE)
    }
}
