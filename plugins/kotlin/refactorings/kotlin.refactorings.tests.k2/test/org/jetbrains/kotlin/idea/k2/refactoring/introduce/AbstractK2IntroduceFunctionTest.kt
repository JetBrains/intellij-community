// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptorWithConflicts
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionData
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionGeneratorConfiguration
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionResult
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.KotlinFirExtractFunctionHandler
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionEngineHelper
import org.jetbrains.kotlin.idea.refactoring.introduce.doExtractFunctionTest
import org.jetbrains.kotlin.idea.refactoring.introduce.extractFunction.EXTRACT_FUNCTION
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionGeneratorOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.processDuplicates
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroduceFunctionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doK2ExtractFunctionTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2ExtractFunctionTest(fixture, it, DESCRIPTOR.sdk) }, javaClass, testDataFilePath)
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Extracts a function from the selection in the main file [path] with [KotlinFirExtractFunctionHandler],
 * and compares the result with the expected files. The handler also replaces the duplicates.
 * See [doExtractFunctionTest] for the directives.
 */
internal fun doK2ExtractFunctionTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?) {
    doExtractFunctionTest(fixture, path, sdk) { acceptAllScopes, extractionOptions ->
        KotlinFirExtractFunctionHandler(
            acceptAllScopes,
            helper = object : ExtractionEngineHelper(EXTRACT_FUNCTION) {
                override fun adjustExtractionData(data: ExtractionData): ExtractionData {
                    return ActionUtil.underModalProgress(fixture.project, "adjust for tests") {
                        data.copy(options = extractionOptions)
                    }
                }

                override fun configureAndRun(
                    project: Project,
                    editor: Editor,
                    descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
                    onFinish: (ExtractionResult) -> Unit
                ) {
                    fun afterFinish(extraction: ExtractionResult) {
                        processDuplicates(extraction.duplicateReplacers, project, editor)
                        onFinish(extraction)
                    }
                    doRefactor(ExtractionGeneratorConfiguration(descriptorWithConflicts.descriptor, ExtractionGeneratorOptions.DEFAULT), ::afterFinish)
                }
            }
        )
    }
}
