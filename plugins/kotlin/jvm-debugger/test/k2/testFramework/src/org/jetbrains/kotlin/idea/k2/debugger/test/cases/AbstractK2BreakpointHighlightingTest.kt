// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractIrBreakpointHighlightingTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions

abstract class AbstractK2IdeK1CodeBreakpointHighlightingTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractIrBreakpointHighlightingTest(options)

abstract class AbstractK2IdeK2CodeBreakpointHighlightingTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractK2IdeK1CodeBreakpointHighlightingTest(
    options
        .withCompileWithK2(true)
        .withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY)
)
