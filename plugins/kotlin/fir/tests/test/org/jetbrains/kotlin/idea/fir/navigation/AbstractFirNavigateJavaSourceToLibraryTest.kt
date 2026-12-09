// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.navigation

import org.jetbrains.kotlin.idea.decompiler.navigation.SOURCE_EXPECTED_FILE_EXTENSION
import org.jetbrains.kotlin.idea.decompiler.navigation.doNavigateToLibraryTest
import org.jetbrains.kotlin.idea.decompiler.navigation.navigateJavaToLibraryFacility
import org.jetbrains.kotlin.idea.decompiler.navigation.setUpMockLibraries
import org.jetbrains.kotlin.idea.decompiler.navigation.tearDownMockLibraries
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Runs the tests that navigate from Java code to the decompiled code of a Kotlin library without sources.
 */
abstract class AbstractFirNavigateJavaSourceToLibraryTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val library = navigateJavaToLibraryFacility("decompiler/navigation/fromJavaSource", attachSources = false)

    @BeforeEach
    fun setUpLibrary() {
        setUpMockLibraries(myFixture.module, library)
    }

    @AfterEach
    fun tearDownLibrary() {
        tearDownMockLibraries(myFixture.module, library)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doNavigateToLibraryTest(myFixture, it, SOURCE_EXPECTED_FILE_EXTENSION) }, javaClass, testDataFilePath)
    }

    private companion object {
        val projectFixture = kotlinProjectFixture()
    }
}