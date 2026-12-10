// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.modificationEvents

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runUndoTransparentWriteAction
import com.intellij.psi.PsiElement
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaFirDiagnostic
import org.jetbrains.kotlin.analysis.api.fir.diagnostics.KaUnstableDiagnosticApi
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Whitespace modification is usually harmless but can affect diagnostics. See KT-82629.
 */
@TestApplication
class KotlinWhitespaceModificationTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private val TOP_LEVEL_IF_ELSE_FILE_TEXT =
        """
            val s = if (true) "a"<caret>else "b"
        """.trimIndent()

    private val CLASS_IF_ELSE_FILE_TEXT =
        """
            class Foo {
                val s = if (true) "a"<caret>else "b"
            } 
        """.trimIndent()

    private val LOCAL_IF_ELSE_FILE_TEXT =
        """
            fun foo(): String {
                return if (true) "a"<caret>else "b"
            }
        """.trimIndent()

    private val TOP_LEVEL_DELEGATION_FILE_TEXT =
        """
            val s2 by<caret>"a"
        """.trimIndent()

    private val CLASS_DELEGATION_FILE_TEXT =
        """
            class Foo {
                val s2 by<caret>"a"
            }
        """.trimIndent()

    private val LOCAL_DELEGATION_FILE_TEXT =
        """
            fun foo() {
                val s2 by<caret>"a"
            }
        """.trimIndent()

    private val CLASS_INIT_FOR_IN_FILE_TEXT =
        """
            class Foo {
                init {
                    for (c in<caret>"abcdef") {
                        println(c)
                    }
                }
            }
        """.trimIndent()

    private val LOCAL_FOR_IN_FILE_TEXT =
        """
            fun foo() {
                for (c in<caret>"abcdef") {
                    println(c)
                }
            }
        """.trimIndent()

    @Test
    fun `test top-level if-else literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `if (true) "a" else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(TOP_LEVEL_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test top-level if-else literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `if (true) "a"/**/else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(TOP_LEVEL_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test class if-else literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `if (true) "a" else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(CLASS_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test class if-else literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `if (true) "a"/**/else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(CLASS_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test local if-else literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `return if (true) "a" else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(LOCAL_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test local if-else literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `return if (true) "a"/**/else "b"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(LOCAL_IF_ELSE_FILE_TEXT)
    }

    @Test
    fun `test top-level delegation literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by "a"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(TOP_LEVEL_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test top-level delegation literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by/**/"a"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(TOP_LEVEL_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test class delegation literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by "a"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(CLASS_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test class delegation literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by/**/"a"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(CLASS_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test local delegation literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by "a"`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(LOCAL_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test local delegation literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `val s2 by/**/"a"`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(LOCAL_DELEGATION_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test class-init for-in literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `for (c in "abcdef") { ... }`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(CLASS_INIT_FOR_IN_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test class-init for-in literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `for (c in/**/"abcdef") { ... }`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(CLASS_INIT_FOR_IN_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test local for-in literal whitespace diagnostics adding whitespace`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `for (c in "abcdef") { ... }`.
        performLiteralWhitespaceDiagnosticsTestAddingWhitespace(LOCAL_FOR_IN_FILE_TEXT, selectTarget = { it.parent })
    }

    @Test
    fun `test local for-in literal whitespace diagnostics adding comment`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // Target state: `for (c in/**/"abcdef") { ... }`.
        performLiteralWhitespaceDiagnosticsTestAddingComment(LOCAL_FOR_IN_FILE_TEXT, selectTarget = { it.parent })
    }

    private suspend fun performLiteralWhitespaceDiagnosticsTestAddingWhitespace(
        fileText: String,
        selectTarget: (PsiElement) -> PsiElement? = { it },
    ) =
        performLiteralWhitespaceDiagnosticsTest(fileText, selectTarget) {
            KtPsiFactory(myFixture.project, markGenerated = false).createWhiteSpace()
        }

    private suspend fun performLiteralWhitespaceDiagnosticsTestAddingComment(
        fileText: String,
        selectTarget: (PsiElement) -> PsiElement? = { it },
    ) =
        performLiteralWhitespaceDiagnosticsTest(fileText, selectTarget) {
            KtPsiFactory(myFixture.project, markGenerated = false).createComment("/* */")
        }

    private suspend fun performLiteralWhitespaceDiagnosticsTest(
        fileText: String,
        selectTarget: (PsiElement) -> PsiElement? = { it },
        createWhitespace: () -> PsiElement,
    ) {
        val ktFile = myFixture.configureByText("file.kt", fileText) as KtFile

        // One error: Literal must be surrounded by whitespace.
        assertLiteralWhitespaceDiagnosticsCount(file = ktFile, expectedCount = 1)

        val whitespaceElement = withContext(Dispatchers.EDT) {
            runUndoTransparentWriteAction {
                val targetElement = ktFile.findElementAt(myFixture.caretOffset)?.let(selectTarget)
                    ?: error("Cannot find the target element.")

                val parent = targetElement.parent ?: error("Cannot find the parent of the target element.")
                parent.addBefore(createWhitespace(), targetElement)

                // When adding a space, the result of `addBefore` returns the closing quote (`"`) of the preceding string instead of the
                // whitespace element itself. The result of `createWhitespace()` is not guaranteed to be the actual added element either.
                // So, taken together, we have to fetch the new element manually.
                targetElement.prevSibling
            }
        }

        // After inserting the whitespace, the error should be fixed.
        assertLiteralWhitespaceDiagnosticsCount(file = ktFile, expectedCount = 0)

        // Finally, we remove the whitespace again to check that the error reappears (modification detection in the other direction).
        withContext(Dispatchers.EDT) {
            runUndoTransparentWriteAction {
                whitespaceElement.delete()
            }
        }
        assertLiteralWhitespaceDiagnosticsCount(file = ktFile, expectedCount = 1)
    }

    @OptIn(KaUnstableDiagnosticApi::class)
    private suspend fun assertLiteralWhitespaceDiagnosticsCount(file: KtFile, expectedCount: Int) {
        readAction {
            analyze(file) {
                // We only want to grab "At least one leading whitespace is required." and "At least one trailing whitespace is required." diagnostics.
                val diagnosticsCount = file
                    .diagnostics()
                    .filter { it is KaFirDiagnostic.LeadingWhitespaceRequired || it is KaFirDiagnostic.TrailingWhitespaceRequired }
                    .count()

                assertEquals(expectedCount, diagnosticsCount)
            }
        }
    }
}
