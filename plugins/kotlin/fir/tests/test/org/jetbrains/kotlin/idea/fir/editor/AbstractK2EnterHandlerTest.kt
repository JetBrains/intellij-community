// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.testFramework.LightProjectDescriptor
import org.jetbrains.kotlin.formatter.doEnterHandlerTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the enter handler tests of [doEnterHandlerTest] on a module without an SDK, as the JUnit 3 light platform test did.
 */
abstract class AbstractK2EnterHandlerTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with [doNewlineTest] or [doNewlineTestWithInvert].
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doNewlineTest(afterFilePath: String) {
        doEnterHandlerTest(myFixture, afterFilePath)
    }

    protected fun doNewlineTestWithInvert(afterInvFilePath: String) {
        doEnterHandlerTest(myFixture, afterInvFilePath, inverted = true)
    }

    private companion object {
        val DESCRIPTOR: LightProjectDescriptor = LightProjectDescriptor.EMPTY_PROJECT_DESCRIPTOR
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
