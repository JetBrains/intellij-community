// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] on a project with several files, on the JVM with the Kotlin runtime.
 * The test data of a test is a directory with the name of the test. The test copies all its files to the project,
 * and completes in the `<test name>.kt` file. A test file with `IGNORE_K2` must fail.
 * Each lookup item must be serializable for the Kotlin LSP, see [SerializabilityChecker].
 */
abstract class AbstractHighLevelMultiFileJvmBasicCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest() } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest() {
        val testName = myFixture.getTestName(false)
        val testDataDirectory = File(myFixture.testDataPath).resolve(testName)
        myFixture.testDataPath = testDataDirectory.slashedPath
        val testFile = File(testDataDirectory, "$testName.kt")
        val tester = KotlinCompletionTester(myFixture, JvmPlatforms.jvm8, CompletionType.BASIC, checkLookupElement = {
            SerializabilityChecker.checkLookupElement(it, myFixture.project)
        })
        tester.doTest(
            testFile,
            configure = {
                // We need to copy all files from the testDataPath (= "") to the tested project
                myFixture.copyDirectoryToProject("", "")
                myFixture.configureByFile(testFile.name)
            },
            executeTest = { test -> IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) { test() } },
        )
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
