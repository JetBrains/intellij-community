// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.projectView

import com.intellij.testFramework.common.timeoutRunBlocking
import org.jetbrains.kotlin.idea.projectView.doKotlinProjectViewTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinMultiFileHeavyProjectFixture
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the Project View tests of [doKotlinProjectViewTest]. Each test gets a new heavy project, as in JUnit 3.
 */
abstract class AbstractK2ProjectViewTest {
    private val fixture by kotlinMultiFileHeavyProjectFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 2.minutes) { doKotlinProjectViewTest(fixture, it) } }, javaClass, testDataFilePath)
    }
}
