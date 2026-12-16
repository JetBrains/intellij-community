// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.TextRange
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.KotlinFirExtractFunctionHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.extractionEngine.resolveResult
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class K2ExtractFunctionCancellationTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun closingPreparedExtractionAfterCancellation(): Unit = timeoutRunBlocking {
        val (file, range, reference) = withContext(Dispatchers.EDT) {
            val file = fixture.configureByText(
                "Variables.kt", """
                    fun scale(value: Int, multiplier: Int): Int {
                        val product = <selection><caret>value * multiplier</selection>
                        return product
                    }
                """.trimIndent()
            ) as KtFile
            val selection = fixture.editor.selectionModel
            val reference = requireNotNull(
                file.findElementAt(fixture.editor.caretModel.offset)?.getNonStrictParentOfType<KtSimpleNameExpression>()
            )
            Triple(file, TextRange(selection.selectionStart, selection.selectionEnd), reference)
        }

        launch {
            val requestJob = currentCoroutineContext().job
            readAction {
                checkNotNull(KotlinFirExtractFunctionHandler.prepareExtractedResult(file, range)).use {
                    assertNotNull(reference.resolveResult, "The prepared extraction must mark the reference")
                    requestJob.cancel()
                }
            }
        }.join()

        readAction {
            assertNull(reference.resolveResult, "The cancelled extraction must clear the reference marker")
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
