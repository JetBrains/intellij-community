// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] in Java files, with the Kotlin sources of the `mockLib` directory
 * of the test data in the project. A test file with `IGNORE_K2` must fail.
 */
abstract class AbstractK2KotlinSourceInJavaWithMockLibCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testFile: File) {
        val testDataDirectory = File(myFixture.testDataPath)
        val mockLibDir = File(testDataDirectory, "mockLib")

        val files = mockLibDir.walk().filter { it.isFile }
        for (file in files) {
            val localPath = file.toRelativeString(testDataDirectory)
            val vFile = myFixture.copyFileToProject(localPath)
            myFixture.configureFromExistingVirtualFile(vFile)
        }

        val tester = KotlinCompletionTester(myFixture, JvmPlatforms.unspecifiedJvmPlatform, CompletionType.BASIC)
        tester.doTest(
            testFile,
            executeTest = { test -> IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) { test() } },
        )
    }

    companion object {
        private val DESCRIPTOR = JavaLightProjectDescriptors.JAVA_LATEST
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
