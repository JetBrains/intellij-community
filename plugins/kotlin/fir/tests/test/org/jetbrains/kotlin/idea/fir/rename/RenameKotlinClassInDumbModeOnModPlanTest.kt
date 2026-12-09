// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.rename

import com.intellij.openapi.Disposable
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.BeforeEach

/** The tests of [RenameKotlinClassInDumbModeTest], run on the ModPlan engine through the rename dialog. */
@RegistryKey(key = "rename.files.in.dumb.mode.enable", value = "true")
@RegistryKey(key = "refactoring.rename.modPlan", value = "true")
class RenameKotlinClassInDumbModeOnModPlanTest : RenameKotlinClassInDumbModeTest() {
    @TestDisposable
    lateinit var disposable: Disposable

    @BeforeEach
    fun failOnLegacyRename() {
        ModPlanRenameFlow.failOnLegacyInTests(disposable)
    }
}
