// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import org.jetbrains.kotlin.idea.decompiler.navigation.SOURCE_EXPECTED_FILE_EXTENSION
import org.jetbrains.kotlin.idea.decompiler.navigation.doNavigateToLibraryTest
import org.jetbrains.kotlin.idea.decompiler.navigation.navigateToLibraryFacility
import org.jetbrains.kotlin.idea.decompiler.navigation.setUpMockLibraries
import org.jetbrains.kotlin.idea.decompiler.navigation.tearDownMockLibraries
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinStdJSProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the tests that navigate from Kotlin code to the sources of a library, in a project with an additional JS module.
 * The descriptor adds a second library from `decompiler/navigation/fromJavaSource` to the main module.
 * Both libraries have the same name, and the test removes both after the test.
 */
abstract class AbstractFirNavigateToLibrarySourceTestWithJS {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val library = navigateToLibraryFacility(attachSources = true)

    @BeforeEach
    fun setUpLibrary() {
        setUpMockLibraries(myFixture.module, library)
    }

    @AfterEach
    fun tearDownLibrary() {
        tearDownMockLibraries(myFixture.module, DESCRIPTOR_LIBRARY, library)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doNavigateToLibraryTest(myFixture, it, SOURCE_EXPECTED_FILE_EXTENSION) }, javaClass, testDataFilePath)
    }

    private companion object {
        val DESCRIPTOR_LIBRARY = MockLibraryFacility(
            IDEA_TEST_DATA_DIR.resolve("decompiler/navigation/fromJavaSource"),
            options = listOf("-Xcontext-parameters"),
        )
        val DESCRIPTOR = KotlinMultiModuleProjectDescriptor(
            "AbstractNavigateToLibrarySourceTestWithJS",
            DESCRIPTOR_LIBRARY.asKotlinLightProjectDescriptor,
            KotlinStdJSProjectDescriptor,
        )
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
