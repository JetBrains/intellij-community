// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.editor.editor.backspaceHandler

import org.jetbrains.kotlin.idea.editor.backspaceHandler.doBackspaceHandlerTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the backspace handler tests of [doBackspaceHandlerTest]. The directives of the test file select the descriptor.
 */
abstract class AbstractK2BackspaceHandlerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doBackspaceHandlerTest(myFixture, it) }, javaClass, testDataFilePath)
    }

    private companion object {
        val projectFixture = kotlinProjectFixture()
    }
}
