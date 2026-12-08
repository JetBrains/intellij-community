// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.inspections.tests

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.core.script.alwaysVirtualFile
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.inspections.KotlinInspectionTester
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import kotlin.io.path.Path

/**
 * Runs the K2 global inspection tests of [KotlinInspectionTester]. The fixture loads the script configuration of each script file.
 */
abstract class AbstractK2InspectionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

    /**
     * Runs the test of the options file [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ path ->
            IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
                KotlinInspectionTester(fixture, processKotlinScriptIfNeeded = { loadScriptConfiguration(it) }).doTest(path)
            }
        }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun addEntryPointAnnotation() {
        KotlinInspectionTester.addEntryPointAnnotation(fixture.project)
    }

    @AfterEach
    fun invalidateK2CachesAndRemoveEntryPointAnnotation() {
        runInEdtAndWait { fixture.project.invalidateCaches() }
        KotlinInspectionTester.removeEntryPointAnnotation(fixture.project)
    }

    private fun loadScriptConfiguration(psiFile: PsiFile) {
        if (psiFile !is KtFile || !runReadAction { psiFile.isScript() }) return

        // Script configuration is loaded asynchronously. Ensure it is ready before
        // running inspections to avoid a race with `.kts` setup.
        runBlocking {
            KotlinScriptService.getInstance(fixture.project).load(psiFile.alwaysVirtualFile)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }
}
