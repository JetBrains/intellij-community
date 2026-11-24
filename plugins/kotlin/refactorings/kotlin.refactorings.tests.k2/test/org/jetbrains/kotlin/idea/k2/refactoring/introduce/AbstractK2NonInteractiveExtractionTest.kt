// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.KotlinFirExtractFunctionHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.resolveResult
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.jetbrains.kotlin.test.InTextDirectivesUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

abstract class AbstractK2NonInteractiveExtractionTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doNonInteractiveExtractionTest(fixture, it) }, javaClass, testDataFilePath)
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

private fun doNonInteractiveExtractionTest(fixture: JavaCodeInsightTestFixture, path: String) {
    val file = fixture.configureByFile(path) as KtFile
    runReadAction {
        val editor = fixture.editor
        val reference = requireNotNull(file.findElementAt(editor.caretModel.offset)?.getNonStrictParentOfType<KtSimpleNameExpression>())
        val selection = editor.selectionModel
        assertTrue(selection.hasSelection(), "The test must specify a selection")
        val endOffsetShift = InTextDirectivesUtils.getPrefixedInt(file.text, "// END_OFFSET_SHIFT:") ?: 0
        val range = TextRange(selection.selectionStart, selection.selectionEnd + endOffsetShift)
        val extractable = requireNotNull(InTextDirectivesUtils.getPrefixedBoolean(file.text, "// EXTRACTABLE:"))

        val extraction = KotlinFirExtractFunctionHandler.prepareExtractedResult(file, range)
        extraction.use {
            assertEquals(extractable, extraction != null, "The preparation result must match EXTRACTABLE")
            if (extractable) {
                assertNotNull(reference.resolveResult, "The prepared extraction must mark the reference")
            }
        }

        assertNull(reference.resolveResult, "The preparation must leave no reference marker after it closes")
    }
}
