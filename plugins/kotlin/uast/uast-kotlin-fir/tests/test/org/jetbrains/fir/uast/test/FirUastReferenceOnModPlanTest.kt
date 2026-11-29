// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.ModPlanRenameTestSupport
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture

/** The tests of [FirUastReferenceTest], run on the ModPlan engine. */
class FirUastReferenceOnModPlanTest : FirUastReferenceTest() {
    override fun rename(myFixture: JavaCodeInsightTestFixture, newName: String) {
        ModPlanRenameTestSupport.renameElementAtCaretOnModPlan(myFixture, newName)
    }
}
