// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiLocalVariable
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor
import com.intellij.testFramework.ModPlanIntroduceParameterTestSupport

/**
 * The tests of `IntroduceJavaParameter` on the ModPlan engine: the Kotlin callers of a Java method change through the extension point
 * `IntroduceParameterMethodUsagesProcessor`, as in the legacy processor. The test builds the legacy processor and the hook gives its
 * arguments to the engine, which refuses with an [AssertionError] instead of running the processor.
 */
abstract class AbstractK2IntroduceJavaParameterOnModPlanTest : AbstractK2IntroduceParameterTest() {
    override fun introduceJavaParameter(processor: IntroduceParameterProcessor, expression: PsiExpression?, localVariable: PsiLocalVariable?) {
        ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(processor, true)
    }
}
