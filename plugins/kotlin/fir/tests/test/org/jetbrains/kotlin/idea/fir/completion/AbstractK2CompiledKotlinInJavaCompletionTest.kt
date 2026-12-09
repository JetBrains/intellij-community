// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] in Java files, with the `inJavaWithMockLib/mockLib` Kotlin library
 * of the completion test data as a compiled library without sources.
 * The directives of the test file select the descriptor of the test. A test file with `IGNORE_K2` must fail.
 */
abstract class AbstractK2CompiledKotlinInJavaCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinLightProjectDescriptor.INSTANCE)

    private val mockLibraryFacility = MockLibraryFacility(
        source = File(COMPLETION_TEST_DATA_BASE, "inJavaWithMockLib/mockLib"),
        attachSources = false
    )

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            mockLibraryFacility.setUp(myFixture.module)
        }
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testFile: File) {
        val tester = KotlinCompletionTester(myFixture, JvmPlatforms.unspecifiedJvmPlatform, CompletionType.BASIC)
        tester.doTest(
            testFile,
            executeTest = { test -> IgnoreTests.runTestIfNotDisabledByFileDirective(testFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) { test() } },
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}
