// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.debugger.test.cases

import org.jetbrains.kotlin.config.JvmClosureGenerationScheme
import org.jetbrains.kotlin.idea.debugger.test.AbstractKotlinSetValueTest

abstract class AbstractK2IdeK1CodeKotlinSetValueTest : AbstractKotlinSetValueTest()

abstract class AbstractK2IdeK2CodeKotlinSetValueTest : AbstractK2IdeK1CodeKotlinSetValueTest() {
    override val compileWithK2 = true

    override fun lambdasGenerationScheme() = JvmClosureGenerationScheme.INDY
}

abstract class AbstractInlineScopesAndK2IdeK2CodeKotlinSetValueTest : AbstractK2IdeK2CodeKotlinSetValueTest() {
    override val useInlineScopes = true
}
