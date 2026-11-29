// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.rename

import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow

/** The tests of [RenameKotlinClassInDumbModeTest], run on the ModPlan engine through the rename dialog. */
class RenameKotlinClassInDumbModeOnModPlanTest : RenameKotlinClassInDumbModeTest() {
    override fun setUp() {
        super.setUp()
        Registry.get("refactoring.rename.modPlan").setValue(true, testRootDisposable)
        ModPlanRenameFlow.failOnLegacyInTests(testRootDisposable)
    }
}
