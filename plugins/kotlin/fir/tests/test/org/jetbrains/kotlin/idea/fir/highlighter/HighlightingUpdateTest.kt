// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.highlighter

import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.util.LexerEditorHighlighter
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.kotlin.lexer.KtTokens
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class HighlightingUpdateTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinLightProjectDescriptor.INSTANCE)

    @Test
    fun testUpdateWithBackticks(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val editorText = "fun `two words`() { }"
        myFixture.configureByText("foo.kt", editorText)
        val editorHighlighter = (myFixture.editor as EditorEx).highlighter as LexerEditorHighlighter

        val index = editorText.indexOf("`()")
        withContext(Dispatchers.EDT) {
            myFixture.project.executeWriteCommand("") {
                editorHighlighter.assertHighlighterIteratorTokens(KtTokens.FUN_KEYWORD, KtTokens.WHITE_SPACE, KtTokens.IDENTIFIER)

                myFixture.editor.document.deleteString(index, index + 1)

                editorHighlighter.assertHighlighterIteratorTokens(KtTokens.FUN_KEYWORD, KtTokens.WHITE_SPACE, TokenType.BAD_CHARACTER)

                myFixture.editor.document.insertString(index, "`")

                editorHighlighter.assertHighlighterIteratorTokens(KtTokens.FUN_KEYWORD, KtTokens.WHITE_SPACE, KtTokens.IDENTIFIER)
            }
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinLightProjectDescriptor.INSTANCE)
    }
}

private fun LexerEditorHighlighter.assertHighlighterIteratorTokens(vararg tokens: IElementType) {
    val iterator = createIterator(0)
    for (token in tokens) {
        assertEquals(token, iterator.tokenType)
        iterator.advance()
    }
}
