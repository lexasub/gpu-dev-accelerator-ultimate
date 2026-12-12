/*
 * Copyright (c) 2026 Jakub Jirák.
 * Licensed under the Apache License, Version 2.0. See LICENSE for details.
 */
package com.gpudev.accelerator.tools

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TargetArchitectureTest {

    @Test
    fun `configured arch forms map to an sm label`() {
        assertEquals("sm_86", TargetArchitecture.archLabel("sm_86"))
        assertEquals("sm_86", TargetArchitecture.archLabel("-arch=sm_86"))
        assertEquals("sm_86", TargetArchitecture.archLabel("compute_86a"))
        assertEquals("sm_86", TargetArchitecture.archLabel("8.6"))
        assertEquals("sm_120", TargetArchitecture.archLabel("sm_120"))
        assertEquals("sm_121", TargetArchitecture.archLabel("12.1"))
    }

    @Test
    fun `unknown arch yields no label`() {
        assertNull(TargetArchitecture.archLabel(""))
        assertNull(TargetArchitecture.archLabel("native"))
        assertNull(TargetArchitecture.archLabel("sm_88"))
    }
}
