// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinNoActualForExpectInspection
import org.jetbrains.kotlin.idea.inspections.runInspection
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs [KotlinNoActualForExpectInspection] on the light multiplatform project with the files of the test.
 * The `// MISSING_ACTUALS:` directive of the test file lists the modules of the expected problem.
 */
abstract class AbstractK2ActualExpectTest {
    private val fixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(testPath: String) {
        runInEdtAndWait { fixture.configureMultiPlatformModuleStructure(testPath) }

        val configFile = File(testPath)
        assertTrue(configFile.exists(), "File should exist $configFile")
        val fileText = configFile.readText()
        val missingActualDirective = InTextDirectivesUtils.findLineWithPrefixRemoved(fileText, "// MISSING_ACTUALS:")
        assertNotNull(missingActualDirective, "Missing MISSING_ACTUALS declaration in config file")
        val expectedMissingActualModules = missingActualDirective!!.substringAfter(":").trim()
            .takeIf { !it.isEmpty() }?.split(",")?.map { it.trim() } ?: emptyList()
        val problemDescriptors = runInEdtAndGet {
            runInspection(
                KotlinNoActualForExpectInspection::class.java,
                fixture.project,
                settings = null
            ).problemElements.values.map { it.descriptionTemplate }
        }

        assertTrue(problemDescriptors.size <= 1, "Found more than one problemDescriptor")
        val problemDescriptor = problemDescriptors.firstOrNull()
        val missingActuals = if (problemDescriptor.isNullOrEmpty()) {
            emptyList()
        } else {
            problemDescriptor.substringAfter(":").trim().split(",").map { it.trim() }.filter { !it.isBlank() }
        }
        assertEquals(LinkedHashSet(expectedMissingActualModules), LinkedHashSet(missingActuals))
    }
}
