// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce.introduceVariable

import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import org.jetbrains.kotlin.idea.refactoring.introduce.doIntroduceVariableTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroduceVariableTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doIntroduceVariableTest] with [K2IntroduceVariableHandler] for [testDataFilePath]
     * relative to the `@TestRoot` of the generated class. The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doIntroduceVariableTest(fixture, it, DESCRIPTOR.sdk, K2IntroduceVariableHandler) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = JavaLightProjectDescriptors.JAVA_LATEST
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
