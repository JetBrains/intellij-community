// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.runReadAction
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.inspections.KotlinAmbiguousActualsInspection
import org.jetbrains.kotlin.idea.inspections.runInspection
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.allKotlinFiles
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.idea.test.runSkippingUnsupportedTarget
import org.jetbrains.kotlin.idea.test.util.slashedPath
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

/**
 * Runs [KotlinAmbiguousActualsInspection] on a multiplatform project. The test data directory of a test holds a directory for each module.
 * The `// AMBIGUOUS_ACTUALS:` directive of `top.kt` or `common-1.kt` lists the modules of the expected problem.
 * The tests of a class share one project.
 */
abstract class AbstractK2AmbiguousActualsTest {
    private val fixture by kotlinMultiModuleTestFixture(projectFixture, File(TestMetadataUtil.getTestDataPath(javaClass)).slashedPath)

    /**
     * Runs the test of the directory [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            runSkippingUnsupportedTarget { doTest(File(path)) }
        }, javaClass, testDataFilePath)
    }

    private fun doTest(dataFile: File) {
        val project = fixture.project
        runInEdtAndWait { fixture.setupMppProjectFromDirStructure(dataFile) }
        val actionFile = runReadAction {
            project.allKotlinFiles().single {
                it.name == "top.kt" || it.name == "common-1.kt"
            }
        }
        val virtualFilePath = actionFile.virtualFile!!.toNioPath()

        val ignoreDirective = IgnoreTests.DIRECTIVES.IGNORE_K2

        IgnoreTests.runTestIfNotDisabledByFileDirective(virtualFilePath, ignoreDirective) {
            val directiveFileText = runReadAction { actionFile.text }
            withCustomCompilerOptions(directiveFileText, project, fixture.module) {
                val fileText = directiveFileText
                val ambiguousActualDirective = InTextDirectivesUtils.findLineWithPrefixRemoved(fileText, "// AMBIGUOUS_ACTUALS:")
                assertNotNull(ambiguousActualDirective, "Missing AMBIGUOUS_ACTUALS declaration in config file")
                val expectedAmbiguousActualModules = ambiguousActualDirective!!.substringAfter(":").trim()
                    .takeIf { !it.isEmpty() }?.split(",")?.map { it.trim() } ?: emptyList()
                val problemDescriptors = runInEdtAndGet {
                    runInspection(
                        KotlinAmbiguousActualsInspection::class.java,
                        project,
                        settings = null
                    ).problemElements.values.map { it.descriptionTemplate }
                }


                val ambiguousActuals = if (problemDescriptors.isEmpty()) {
                    emptyList()
                } else {
                    val differentErrors =
                        problemDescriptors.map {
                            it.substringAfter("in modules", "").trim().split(",").map { it.trim() }.filter { !it.isBlank() }
                        }
                            .distinct()
                    assertTrue(differentErrors.size <= 1, "Found more than one problemDescriptor")
                    differentErrors.firstOrNull() ?: emptyList()
                }
                assertEquals(LinkedHashSet(expectedAmbiguousActualModules), LinkedHashSet(ambiguousActuals))
            }
        }
    }

    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }
}
