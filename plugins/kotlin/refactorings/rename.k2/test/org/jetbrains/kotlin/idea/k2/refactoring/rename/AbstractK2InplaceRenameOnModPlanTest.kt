// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.rename

import com.intellij.openapi.util.registry.Registry
import com.intellij.refactoring.modplan.rename.impl.ModPlanRenameFlow
import com.intellij.testFramework.PlatformTestUtil
import org.jetbrains.kotlin.idea.refactoring.rename.doInplaceRenameTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.TestInfo

/**
 * The tests of the inline rename of Kotlin, with the rename of members on the ModPlan engine. The known differences from the legacy rename
 * are in [KNOWN_GAPS], by their reason, and such a test fails once the gap is gone.
 */
abstract class AbstractK2InplaceRenameOnModPlanTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private lateinit var testName: String

    @BeforeEach
    fun enableModPlanRename(testInfo: TestInfo) {
        testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, false)
        Registry.get("refactoring.rename.modPlan").setValue(true, fixture.testRootDisposable)
        ModPlanRenameFlow.failOnLegacyInTests(fixture.testRootDisposable)
    }

    /**
     * Runs the test for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        if (testName.removePrefix("test") !in KNOWN_GAPS.values.flatten()) {
            doInplaceRenameTest(fixture, path)
            return
        }
        val failure = runCatching { doInplaceRenameTest(fixture, path) }.exceptionOrNull()
        assertNotNull(failure, "The known gap is gone: remove $testName from KNOWN_GAPS")
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

private val KNOWN_GAPS: Map<String, List<String>> = emptyMap()
