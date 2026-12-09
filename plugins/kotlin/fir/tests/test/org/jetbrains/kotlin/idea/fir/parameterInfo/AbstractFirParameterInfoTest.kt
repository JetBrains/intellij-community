// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.parameterInfo

import org.jetbrains.kotlin.idea.parameterInfo.doParameterInfoTest
import org.jetbrains.kotlin.idea.parameterInfo.parameterInfoMockLibraryFacility
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the parameter info tests of [doParameterInfoTest] on a module with the stdlib and its sources.
 * A test class whose test data root contains `Lib` gets the mock library of [parameterInfoMockLibraryFacility].
 * With [isMultiline], the tests check the multiline parameter info.
 */
abstract class AbstractFirParameterInfoTest(private val isMultiline: Boolean = false) {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private var mockLibraryFacility: MockLibraryFacility? = null

    @BeforeEach
    fun setUpParameterInfoTest() {
        mockLibraryFacility = parameterInfoMockLibraryFacility(javaClass)
        mockLibraryFacility?.setUp(myFixture.module)

        myFixture.testDataPath = IDEA_TEST_DATA_DIR.resolve("parameterInfo").slashedPath
    }

    @AfterEach
    fun tearDownParameterInfoTest() {
        runAll(
            { myFixture.project.invalidateCaches() },
            { mockLibraryFacility?.tearDown(myFixture.module) },
        )
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doParameterInfoTest(myFixture, it, isMultiline, myFixture.testRootDisposable) }, javaClass, testDataFilePath)
    }

    private companion object {
        val DESCRIPTOR = ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
