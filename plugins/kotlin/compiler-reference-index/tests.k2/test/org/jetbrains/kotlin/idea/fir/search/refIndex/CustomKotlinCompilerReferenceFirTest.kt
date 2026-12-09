// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search.refIndex

import com.intellij.testFramework.SkipSlowTestLocally
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.codeInsight.lineMarkers.CallableOverridingsTooltip
import org.jetbrains.kotlin.idea.codeInsight.lineMarkers.ClassInheritorsTooltip
import org.jetbrains.kotlin.idea.search.refIndex.AbstractCustomKotlinCompilerReferenceTest6
import org.junit.jupiter.api.Test

@SkipSlowTestLocally
@TestApplication
class CustomKotlinCompilerReferenceFirTest : AbstractCustomKotlinCompilerReferenceTest6() {

    @Test
    override fun testTooltips() {
        doTestTooltips(ClassInheritorsTooltip, CallableOverridingsTooltip)
    }
}
