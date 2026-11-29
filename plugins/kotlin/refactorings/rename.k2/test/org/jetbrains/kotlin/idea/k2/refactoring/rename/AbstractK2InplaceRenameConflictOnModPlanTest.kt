// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow
import org.jetbrains.kotlin.idea.refactoring.rename.checkMarkedRenameResult
import org.jetbrains.kotlin.idea.refactoring.rename.doInplaceRenameTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.BeforeEach

/** The tests of the conflicts of the inline rename of Kotlin, with the rename of members on the ModPlan engine. */
abstract class AbstractK2InplaceRenameConflictOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    @BeforeEach
    fun enableModPlanRename() {
        Registry.get("refactoring.rename.modPlan").setValue(true, fixture.testRootDisposable)
        ModPlanRenameFlow.failOnLegacyInTests(fixture.testRootDisposable)
    }

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest(
            { doInplaceRenameTest(fixture, it) { file -> checkMarkedRenameResult(file as KtFile) } },
            javaClass,
            testDataFilePath,
        )
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
