// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.codeHighlighting.Pass
import com.intellij.codeInspection.ex.EntryPointsManagerBase
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

/**
 * Test which runs both [com.intellij.codeInsight.daemon.impl.LocalInspectionsPass] and [com.intellij.codeInsight.daemon.impl.GeneralHighlightingPass]
 */
abstract class AbstractK2LocalInspectionAndGeneralHighlightingTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    /**
     * Runs the K2 local inspection test of [testDataFilePath] relative to the `@TestRoot` of the generated class, with the general highlighting pass.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        val tester = k2LocalInspectionTester(fixture, passesToIgnore = PASSES_TO_IGNORE)
        KotlinTestUtils.runTest({ doK2LocalInspectionTest(fixture, tester, it) }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun addEntryPointAnnotation() {
        // to be able to declare some method as an entry point in tests, without any unnecessary extra dependencies
        EntryPointsManagerBase.getInstance(fixture.project).ADDITIONAL_ANNOTATIONS.add(ENTRY_POINT_ANNOTATION)
    }

    @AfterEach
    fun removeEntryPointAnnotationAndInvalidateK2Caches() {
        EntryPointsManagerBase.getInstance(fixture.project).ADDITIONAL_ANNOTATIONS.remove(ENTRY_POINT_ANNOTATION)
        runInEdtAndWait { fixture.project.invalidateCaches() }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

        private const val ENTRY_POINT_ANNOTATION = "TemporaryTestingFakeEntryPointAnnotation"

        private val PASSES_TO_IGNORE = intArrayOf(
            Pass.LINE_MARKERS,
            Pass.SLOW_LINE_MARKERS,
            Pass.EXTERNAL_TOOLS,
            Pass.POPUP_HINTS,
            Pass.UPDATE_FOLDING,
            Pass.WOLF
        )
    }
}
