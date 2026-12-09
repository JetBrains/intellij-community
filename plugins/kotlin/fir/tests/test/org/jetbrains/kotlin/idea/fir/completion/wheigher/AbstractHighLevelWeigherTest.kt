// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion.wheigher

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.completion.test.weighers.doCompletionWeigherTest
import org.jetbrains.kotlin.idea.fir.completion.k2CompletionTestFile
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 completion weigher tests of [doCompletionWeigherTest] with [completionType].
 * A test reads the `.fir` file of the test when it exists. The directives of this file select the descriptor of the test.
 */
abstract class AbstractHighLevelWeigherTest(private val completionType: CompletionType) {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        kotlinProjectDescriptorFromFileDirective(k2CompletionTestFile(it), DEFAULT_DESCRIPTOR)
    })

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            timeoutRunBlocking(timeout = 1.minutes) { doCompletionWeigherTest(myFixture, completionType, k2CompletionTestFile(File(it))) }
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}

abstract class AbstractBasicCompletionWeigherTest : AbstractHighLevelWeigherTest(CompletionType.BASIC)
abstract class AbstractSmartCompletionWeigherTest : AbstractHighLevelWeigherTest(CompletionType.SMART)
