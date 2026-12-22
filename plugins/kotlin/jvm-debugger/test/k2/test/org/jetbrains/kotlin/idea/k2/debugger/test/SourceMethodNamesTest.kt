// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test

import com.intellij.openapi.progress.ProcessCanceledException
import org.jetbrains.kotlin.idea.debugger.core.stackFrame.toSourceMethodNames
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class SourceMethodNamesTest {
    @Test
    fun `no source`() {
        assertEquals("take-gSa4wCw", toSourceMethodNames("take-gSa4wCw") { null })
    }

    @Test
    fun `failure keeps the JVM name`() {
        assertEquals("take-gSa4wCw", toSourceMethodNames("take-gSa4wCw") { throw IllegalStateException("broken") })
    }

    @Test
    fun `cancellation is not a failure`() {
        assertThrows(ProcessCanceledException::class.java) {
            toSourceMethodNames("take-gSa4wCw") { throw ProcessCanceledException() }
        }
    }
}
