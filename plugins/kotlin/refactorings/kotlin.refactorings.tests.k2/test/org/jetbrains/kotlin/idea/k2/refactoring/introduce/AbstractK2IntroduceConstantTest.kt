// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptorWithConflicts
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionGeneratorConfiguration
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionResult
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionEngineHelper
import org.jetbrains.kotlin.idea.k2.refactoring.introduceConstant.INTRODUCE_CONSTANT
import org.jetbrains.kotlin.idea.k2.refactoring.introduceConstant.KotlinIntroduceConstantHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.ExtractionRefactoring
import org.jetbrains.kotlin.idea.refactoring.introduce.doExtractionTestIfNotDisabledByFileDirective
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionGeneratorOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.propertyTargets
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroduceConstantTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doIntroduceConstantTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doIntroduceConstantTest(fixture, it, DESCRIPTOR.sdk) }, javaClass, testDataFilePath)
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
 * Introduces a constant for the selection in the main file [path], and compares the result with the expected files.
 * The `// EXTRACTION_TARGET:` directive selects the target. The `// NO_DUPLICATES` directive keeps the duplicates.
 */
private fun doIntroduceConstantTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk) { file ->
        file as KtFile
        val fileText = runReadAction { file.text }

        val extractionTarget = propertyTargets.single {
            it.targetName == InTextDirectivesUtils.findStringWithPrefixes(fileText, "// EXTRACTION_TARGET: ")
        }

        val replaceAll = !InTextDirectivesUtils.isDirectiveDefined(fileText, "// NO_DUPLICATES")

        val helper = object : ExtractionEngineHelper(INTRODUCE_CONSTANT) {
            override fun configureAndRun(
                project: Project,
                editor: Editor,
                descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
                onFinish: (ExtractionResult) -> Unit
            ) {
                doRefactor(
                    ExtractionGeneratorConfiguration(
                        descriptorWithConflicts.descriptor,
                        ExtractionGeneratorOptions(target = extractionTarget, delayInitialOccurrenceReplacement = true, isConst = true)
                    ),
                    onFinish
                )
            }

            override fun replaceAllByDefault(): Boolean {
                return replaceAll
            }
        }
        val handler = KotlinIntroduceConstantHandler(helper)

        ExtractionRefactoring {
            val editor = fixture.editor
            handler.selectElements(editor, file) { elements, target ->
                handler.doInvoke(fixture.project, editor, file, elements, target)
            }
        }
    }
}
