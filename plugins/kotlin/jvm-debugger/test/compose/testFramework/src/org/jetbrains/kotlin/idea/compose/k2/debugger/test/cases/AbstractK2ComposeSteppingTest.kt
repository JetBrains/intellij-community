// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.compose.k2.debugger.test.cases

import org.jetbrains.kotlin.idea.debugger.test.TestFiles
import org.jetbrains.kotlin.idea.debugger.test.preference.DebuggerPreferences
import org.jetbrains.kotlin.idea.k2.debugger.test.cases.AbstractK2IdeK2CodeKotlinSteppingTest
import org.junit.jupiter.api.BeforeAll

abstract class AbstractK2IdeK2CodeComposeSteppingTest : AbstractK2IdeK2CodeKotlinSteppingTest(composeTestOptions()) {
    companion object {
        @JvmStatic
        @BeforeAll
        fun registerAndroidThreads() {
            registerLongRunningAndroidThreads()
        }
    }

    override fun doMultiFileTest(files: TestFiles, preferences: DebuggerPreferences) {
        repeat(kotlinDebugger.countBreakpointsNumber(files.wholeFile)) {
            kotlinDebugger.doOnBreakpoint {
                kotlinDebugger.resume(this)
            }
        }
    }
}
