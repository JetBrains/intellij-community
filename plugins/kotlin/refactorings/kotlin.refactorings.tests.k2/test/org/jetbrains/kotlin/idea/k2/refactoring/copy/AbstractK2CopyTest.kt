// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.copy

import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.copy.CopyHandler
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.refactoring.copy.AbstractMultiModuleCopyTest
import org.jetbrains.kotlin.idea.refactoring.copy.runCopyRefactoring
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture

/**
 * Runs the copy test data with the legacy copy of [CopyHandler]. See [runCopyRefactoring] for the configuration.
 * Only the copy runs on the EDT.
 */
abstract class AbstractK2CopyTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            doK2CopyTest(fixture, path) { elements, targetDirectory ->
                runInEdtAndWait { CopyHandler.doCopy(elements, targetDirectory) }
            }
        }, javaClass, testDataFilePath)
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

abstract class AbstractK2MultiModuleCopyTest : AbstractMultiModuleCopyTest() {
    override fun setUp() {
        super.setUp()
        // checks the legacy copy
        Registry.get("refactoring.copyClass.modPlan").setValue(false, testRootDisposable)
    }
}
