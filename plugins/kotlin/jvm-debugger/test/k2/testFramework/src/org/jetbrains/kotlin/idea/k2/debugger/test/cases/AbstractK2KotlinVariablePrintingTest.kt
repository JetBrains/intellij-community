// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractKotlinVariablePrintingTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions

abstract class AbstractK2IdeK1CodeKotlinVariablePrintingTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractKotlinVariablePrintingTest(options)

abstract class AbstractK2IdeK2CodeKotlinVariablePrintingTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractK2IdeK1CodeKotlinVariablePrintingTest(
    options
        .withCompileWithK2(true)
        .withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY)
)

abstract class AbstractInlineScopesAndK2IdeK2CodeKotlinVariablePrintingTest : AbstractK2IdeK2CodeKotlinVariablePrintingTest(
    KotlinDebuggerTestOptions().withUseInlineScopes(true)
)
