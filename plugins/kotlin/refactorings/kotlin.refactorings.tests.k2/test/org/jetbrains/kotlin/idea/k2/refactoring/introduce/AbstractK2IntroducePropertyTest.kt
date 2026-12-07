// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptorWithConflicts
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionGeneratorConfiguration
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractionResult
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.ExtractionEngineHelper
import org.jetbrains.kotlin.idea.k2.refactoring.introduce.extractionEngine.validate
import org.jetbrains.kotlin.idea.k2.refactoring.introduceProperty.INTRODUCE_PROPERTY
import org.jetbrains.kotlin.idea.k2.refactoring.introduceProperty.KotlinIntroducePropertyHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.ExtractionRefactoring
import org.jetbrains.kotlin.idea.refactoring.introduce.doExtractionTestIfNotDisabledByFileDirective
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.ExtractionGeneratorOptions
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.propertyTargets
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.findElementByCommentPrefix
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroducePropertyTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doIntroducePropertyTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doIntroducePropertyTest(fixture, it, DESCRIPTOR.sdk) }, javaClass, testDataFilePath)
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
 * Introduces a property for the selection in the main file [path], and compares the result with the expected files.
 * The `// EXTRACTION_TARGET:` directive selects the target. The `// SIBLING:` directive marks the element before the property.
 */
private fun doIntroducePropertyTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk) { file ->
        file as KtFile
        val (explicitPreviousSibling, fileText) = runReadAction { file.findElementByCommentPrefix("// SIBLING:") to file.text }

        val extractionTarget = propertyTargets.single {
            it.targetName == InTextDirectivesUtils.findStringWithPrefixes(fileText, "// EXTRACTION_TARGET: ")
        }

        val helper = object : ExtractionEngineHelper(INTRODUCE_PROPERTY) {
            override fun validate(descriptor: ExtractableCodeDescriptor) = descriptor.validate(extractionTarget)

            override fun configureAndRun(
                project: Project,
                editor: Editor,
                descriptorWithConflicts: ExtractableCodeDescriptorWithConflicts,
                onFinish: (ExtractionResult) -> Unit
            ) {
                doRefactor(
                    ExtractionGeneratorConfiguration(
                        descriptorWithConflicts.descriptor,
                        ExtractionGeneratorOptions.DEFAULT.copy(target = extractionTarget, delayInitialOccurrenceReplacement = true)
                    ),
                    onFinish
                )
            }
        }
        val handler = KotlinIntroducePropertyHandler(helper)

        ExtractionRefactoring {
            val editor = fixture.editor
            handler.selectElements(editor, file) { elements, previousSibling ->
                handler.doInvoke(fixture.project, editor, file, elements, explicitPreviousSibling ?: previousSibling)
            }
        }
    }
}
