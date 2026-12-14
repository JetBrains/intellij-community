// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractKotlinSetValueTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions

abstract class AbstractK2IdeK1CodeKotlinSetValueTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractKotlinSetValueTest(options)

abstract class AbstractK2IdeK2CodeKotlinSetValueTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractK2IdeK1CodeKotlinSetValueTest(
    options
        .withCompileWithK2(true)
        .withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY)
)

abstract class AbstractInlineScopesAndK2IdeK2CodeKotlinSetValueTest : AbstractK2IdeK2CodeKotlinSetValueTest(
    KotlinDebuggerTestOptions().withUseInlineScopes(true)
)
