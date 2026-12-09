// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import org.jetbrains.kotlin.idea.navigation.GOTO_TYPE_DECLARATION_ACTION
import org.jetbrains.kotlin.idea.navigation.doGotoActionTest
import org.jetbrains.kotlin.idea.navigation.gotoActionTestDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

/**
 * Runs the "Go to Type Declaration" tests of [doGotoActionTest].
 * The name of the test file selects the descriptor, see [gotoActionTestDescriptor].
 */
abstract class AbstractFirGotoTypeDeclarationTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        gotoActionTestDescriptor(it, DESCRIPTOR)
    })

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doGotoActionTest(myFixture, it, GOTO_TYPE_DECLARATION_ACTION) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}