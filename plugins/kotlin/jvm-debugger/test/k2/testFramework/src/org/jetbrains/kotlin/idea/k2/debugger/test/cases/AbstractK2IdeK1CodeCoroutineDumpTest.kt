// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractCoroutineDumpTest
import org.jetbrains.kotlin.idea.debugger.test.KotlinDebuggerTestOptions

abstract class AbstractK2IdeK1CodeCoroutineDumpTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractCoroutineDumpTest(options)

abstract class AbstractK2IdeK2CodeCoroutineDumpTest(
    options: KotlinDebuggerTestOptions = KotlinDebuggerTestOptions(),
) : AbstractK2IdeK1CodeCoroutineDumpTest(
    options
        .withCompileWithK2(true)
        .withLambdasGenerationScheme(JvmClosureGenerationScheme.INDY)
)
