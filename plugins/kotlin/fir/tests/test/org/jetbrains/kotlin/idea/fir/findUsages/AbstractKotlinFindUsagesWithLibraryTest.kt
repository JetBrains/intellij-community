// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.findUsages

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.runAllSuspend
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.findUsages.findUsagesMockLibraryFacility
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.time.Duration.Companion.minutes

/**
 * Runs the K2 find usages tests of [doFirFindUsagesTest] on a module with the compiled mock library of [findUsagesMockLibraryFacility].
 * Each test compiles the library and adds it to the module.
 */
abstract class AbstractKotlinFindUsagesWithLibraryFirTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    private val mockLibraryFacility = findUsagesMockLibraryFacility(javaClass)

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
        withContext(Dispatchers.EDT) { mockLibraryFacility.setUp(myFixture.module) }
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        runFindUsagesTest(javaClass, testDataFilePath) { path -> doFirFindUsagesTest(myFixture, path) }
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        runAllSuspend(
            { myFixture.project.invalidateCaches() },
            { withContext(Dispatchers.EDT) { mockLibraryFacility.tearDown(myFixture.module) } },
        )
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceNoSources()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}
