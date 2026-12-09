// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.editor

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.ScrollType
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.utils.coroutines.waitCoroutinesBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.codeInsight.copyPaste.KotlinCopyPasteCoroutineScopeService
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Checks that a paste from one string literal into another keeps the scrolling position of the editor.
 */
@TestApplication
class StringTemplatePasteScrollingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @AfterEach
    fun tearDown() {
        // Without this wait, KotlinCopyPasteReferenceProcessor finishes after the tear down if the test fails and uses invalid PSI
        waitCoroutinesBlocking(KotlinCopyPasteCoroutineScopeService.getCoroutineScope(myFixture.project))
    }

    @Test
    fun testEscapedLineBreaks(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        source = """val source = "<selection>a\nb\nc</selection>"""",
        target = """val target = "<caret>"""",
        expected = """val target = "a\nb\nc<caret>"""",
    )
    }

    @Test
    fun testEscapedLineBreaksWithEntries(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        source = $$"""val source = "<selection>$a\n$b\n$c</selection>"""",
        target = """val target = "<caret>"""",
        expected = $$"""val target = "$a\n$b\n$c<caret>"""",
    )
    }

    @Test
    fun testEscapedLineBreaksToPrefixedString(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        source = """val source = "<selection>a\nb\nc</selection>"""",
        target = """val target = $$"<caret>"""",
        expected = """val target = $$"a\nb\nc<caret>"""",
    )
    }

    private suspend fun doTest(source: String, target: String, expected: String) {
        myFixture.configureByText("source.kt", source)
        myFixture.performEditorAction(IdeActions.ACTION_COPY)

        myFixture.configureByText("target.kt", "$FILLER_BEFORE\n$target\n$FILLER_AFTER")
        val editor = myFixture.editor
        val scrollOffsetBeforePaste = withContext(Dispatchers.EDT) {
            EditorTestUtil.setEditorVisibleSize(editor, 80, 10)
            editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
            editor.scrollingModel.verticalScrollOffset
        }

        myFixture.performEditorAction(IdeActions.ACTION_PASTE)

        myFixture.checkResult("$FILLER_BEFORE\n$expected\n$FILLER_AFTER")
        assertEquals(
            scrollOffsetBeforePaste,
            withContext(Dispatchers.EDT) { editor.scrollingModel.verticalScrollOffset },
            "Unexpected scrolling after the paste",
        )
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()

        private val FILLER_BEFORE: String = (1..40).joinToString("\n") { "val v$it = $it" }
        private val FILLER_AFTER: String = (41..80).joinToString("\n") { "val v$it = $it" }
    }
}
