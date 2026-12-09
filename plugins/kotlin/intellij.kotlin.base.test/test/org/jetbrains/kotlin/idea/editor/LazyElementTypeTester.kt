// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.editor

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.EditorTestUtil.performTypingAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import kotlin.time.Duration.Companion.minutes

/**
 * Checks whether typing in a Kotlin file reparses the lazy element of [lazyElementClass] or keeps it.
 */
@TestOnly
class LazyElementTypeTester<T : PsiElement>(
    private val fixture: CodeInsightTestFixture,
    private val lazyElementClass: Class<T>,
) {
    /**
     * Types [char] at the caret of [text] and checks that the typing creates a new lazy element.
     */
    fun reparse(text: String, char: Char): Unit = doTest(text, char, true)

    /**
     * Types [char] at the caret of [text] and checks that the lazy element stays the same.
     */
    fun noReparse(text: String, char: Char): Unit = doTest(text, char, false)

    /**
     * Configures `a.kt` with [text] (with `trimMargin`), types [char] at the caret, and checks that the typing reparses
     * the lazy element if and only if [reparse] is set.
     */
    fun doTest(text: String, char: Char, reparse: Boolean) {
        val file = fixture.configureByText("a.kt", text.trimMargin())

        val actualReparse = timeoutRunBlocking(timeout = 1.minutes) {
            val expressionBefore = readAction { PsiTreeUtil.findChildOfType(file, lazyElementClass) }

            withContext(Dispatchers.EDT) {
                performTypingAction(fixture.editor, char)
                PsiDocumentManager.getInstance(fixture.project).commitDocument(fixture.getDocument(file))
            }

            val expressionAfter = readAction { PsiTreeUtil.findChildOfType(file, lazyElementClass) }

            expressionAfter != expressionBefore
        }

        assertEquals(reparse, actualReparse, "Lazy element behaviour was unexpected")
    }

    /**
     * Returns a property whose initializer is an `if` expression with [then] as its `then` branch.
     */
    fun inIf(then: String): String = "val t: Unit = if (true) $then else {}"
}
