// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.findUsages

import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the K2 find usages tests of [doFirFindUsagesTest] with the search of the component and destructuring usages off.
 * The results file of a test has the `DisabledComponents.` prefix after the file prefix.
 */
abstract class AbstractFindUsagesWithDisableComponentSearchFirTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        runFindUsagesTest(javaClass, testDataFilePath) { path ->
            withComponentAndDestructionSearchDisabled {
                doFirFindUsagesTest(myFixture, path, prefixForResults = "DisabledComponents.")
            }
        }
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceNoSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
