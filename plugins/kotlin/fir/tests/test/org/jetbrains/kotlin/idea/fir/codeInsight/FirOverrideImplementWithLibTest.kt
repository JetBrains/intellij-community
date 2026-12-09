// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.codeInsight

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.codeInsight.KotlinOverrideImplementTester
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the override and implement members tests with the K2 handlers and a mock library from `<test name>Src`.
 * The library has its sources when the test name contains `Cls`.
 */
@TestRoot("idea/tests")
@TestMetadata("testData/codeInsight/overrideImplement/withLib")
@TestApplication
internal class FirOverrideImplementWithLibTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val tester by lazy { KotlinOverrideImplementTester(myFixture, FirOverrideImplementTestMixIn) }

    private var mockLibraryFacility: MockLibraryFacility? = null

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        val mockSourcesBase = IDEA_TEST_DATA_DIR.resolve("codeInsight/overrideImplement/withLib")
        val testName = myFixture.getTestName(true)
        val mockSource = mockSourcesBase.resolve(testName + "Src")

        val facility = MockLibraryFacility(mockSource, attachSources = testName.contains("Cls"))
        mockLibraryFacility = facility
        withContext(Dispatchers.EDT) {
            facility.setUp(myFixture.module)
        }
    }

    @AfterEach
    fun tearDownMockLibrary() {
        runAll(
            // If we pass something as a context, then the DependencyListForCliModule will be built with dependencies from the previous test
            // and will not be reinitialized later on. Because of that the first test might pass, but the other ones probably won't
            { myFixture.project.invalidateCaches() },
            { mockLibraryFacility?.let { timeoutRunBlocking { withContext(Dispatchers.EDT) { it.tearDown(myFixture.module) } } } },
        )
    }

    @Test
    fun testFakeOverride() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testGenericSubstituted() {
        tester.doOverrideFileTest()
    }

    @Test
    fun testJavaClsParameterNames() {
        tester.doMultiOverrideFileTest()
    }

    @Test
    fun testContextParameterNames() {
        tester.doImplementFileTest()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
