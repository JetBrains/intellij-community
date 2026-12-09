// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.resolve

import org.jetbrains.kotlin.idea.resolve.ReferenceResolveLibraryKind
import org.jetbrains.kotlin.idea.resolve.doReferenceResolveWithLibTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import java.io.File

/**
 * Runs the tests of [doReferenceResolveWithLibTest] with the library kind [ReferenceResolveLibraryKind.WITH_SOURCES].
 */
abstract class AbstractFirReferenceResolveWithLibTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            doReferenceResolveWithLibTest(myFixture, File(it), ReferenceResolveLibraryKind.WITH_SOURCES)
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Runs the tests of [doReferenceResolveWithLibTest] with the library kind [ReferenceResolveLibraryKind.COMPILED].
 */
abstract class AbstractFirReferenceResolveWithCompiledLibTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            doReferenceResolveWithLibTest(myFixture, File(it), ReferenceResolveLibraryKind.COMPILED)
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Runs the tests of [doReferenceResolveWithLibTest] with the library kind [ReferenceResolveLibraryKind.CROSS].
 */
abstract class AbstractFirReferenceResolveWithCrossLibTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({
            doReferenceResolveWithLibTest(myFixture, File(it), ReferenceResolveLibraryKind.CROSS)
        }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        myFixture.project.invalidateCaches()
    }

    private companion object {
        val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceWithStdlibJdk8()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
