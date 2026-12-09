// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.actions

import org.jetbrains.kotlin.idea.actions.doAddImportActionTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the add import action tests of [doAddImportActionTest]. The directives of the test file select the descriptor.
 */
abstract class AbstractK2AddImportActionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = DEFAULT_DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doAddImportActionTest(myFixture, it) }, javaClass, testDataFilePath)
    }

    private companion object {
        val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}
