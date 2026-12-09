// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.completion

import com.intellij.codeInsight.completion.CompletionType
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.KotlinCompletionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 basic completion tests of [KotlinCompletionTester] on the JVM with a compiled library.
 * The library of a test is the `basic/withLib/<test name>Src` directory of the completion test data.
 * A test reads the `.fir` file of the test when it exists. The directives of this file select the descriptor of the test.
 * A test file with `IGNORE_K2` must fail. Each lookup item must be serializable for the Kotlin LSP, see [SerializabilityChecker].
 */
abstract class AbstractFirWithLibBasicCompletionTest {
    private val myFixture: LightJavaCodeInsightTestFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = {
        kotlinProjectDescriptorFromFileDirective(k2CompletionTestFile(it), DEFAULT_DESCRIPTOR)
    })

    private var mockLibraryFacility: MockLibraryFacility? = null

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val facility = MockLibraryFacility(
            source = File(MOCK_SOURCES_BASE, myFixture.getTestName(false) + "Src"),
            attachSources = false
        )
        withContext(Dispatchers.EDT) {
            facility.setUp(myFixture.module)
        }
        mockLibraryFacility = facility
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(File(it)) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: File) {
        val testFile = k2CompletionTestFile(testPath)
        val tester = KotlinCompletionTester(myFixture, JvmPlatforms.unspecifiedJvmPlatform, CompletionType.BASIC, checkLookupElement = {
            SerializabilityChecker.checkLookupElement(it, myFixture.project)
        })
        tester.doTest(testFile, executeTest = { test -> runK2CompletionTest(testFile, cleanUpIdenticalK2File = true, test) })
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        try {
            myFixture.project.invalidateCaches()
        }
        finally {
            mockLibraryFacility?.let { facility ->
                withContext(Dispatchers.EDT) { facility.tearDown(myFixture.module) }
            }
        }
    }

    companion object {
        private val MOCK_SOURCES_BASE = File(COMPLETION_TEST_DATA_BASE, "basic/withLib")
        private val DEFAULT_DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DEFAULT_DESCRIPTOR)
    }
}
