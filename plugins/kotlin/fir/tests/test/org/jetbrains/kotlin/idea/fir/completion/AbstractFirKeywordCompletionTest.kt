// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.completion.KeywordLookupObject
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinProjectDescriptorWithFacet
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 keyword completion tests of [KotlinCompletionTester] on a multiplatform JVM module with the Kotlin runtime.
 * The test completes once, and checks only the keyword items of the lookup.
 * Each test gets a new module, because the rollback of a compiler option directive resets the multiplatform facet settings of the module.
 * A test reads the `.fir` file of the test when it exists. A test file with `IGNORE_K2` must fail.
 */
abstract class AbstractFirKeywordCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        KotlinProjectDescriptorWithFacet.createKotlinWithMultiplatformAndStdlib()
    })

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: File) {
        val testFile = k2CompletionTestFile(testPath)
        val tester = KotlinCompletionTester(
            myFixture,
            JvmPlatforms.unspecifiedJvmPlatform,
            CompletionType.BASIC,
            defaultInvocationCount = 1,
            complete = { completionType, _ ->
                myFixture.complete(completionType)?.filter { it.`object` is KeywordLookupObject }?.toTypedArray()
            },
        )
        tester.doTest(testFile, executeTest = { test -> runK2CompletionTest(testFile, cleanUpIdenticalK2File = true, test) })
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinProjectDescriptorWithFacet.createKotlinWithMultiplatformAndStdlib())
    }
}
