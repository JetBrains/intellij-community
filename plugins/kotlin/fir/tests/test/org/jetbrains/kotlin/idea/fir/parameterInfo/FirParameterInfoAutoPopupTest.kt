// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.parameterInfo

import com.intellij.codeInsight.CodeInsightSettings
import com.intellij.codeInsight.hint.ShowParameterInfoHandler
import com.intellij.java.codeInsight.AbstractParameterInfoTestCase
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorModificationUtilEx
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.AutoPopupParameterInfoTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorHintFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class FirParameterInfoAutoPopupTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private lateinit var hintFixture: EditorHintFixture
    private var storedParameterInfoDelay = 0

    @BeforeEach
    fun setUp() {
        hintFixture = EditorHintFixture(myFixture.testRootDisposable)
        storedParameterInfoDelay = CodeInsightSettings.getInstance().PARAMETER_INFO_DELAY
        CodeInsightSettings.getInstance().PARAMETER_INFO_DELAY = 0
    }

    @AfterEach
    fun tearDown() {
        CodeInsightSettings.getInstance().PARAMETER_INFO_DELAY = storedParameterInfoDelay
    }

    @Test
    fun testCommaInArgumentList(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1<caret>)
            }
        """,
        isHintExpected = true,
    )
    }

    @Test
    fun testCommaInEndOfLineCommentInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    // <caret>
                }
            }
        """,
        isHintExpected = false,
    )
    }

    @Test
    fun testCommaInBlockCommentInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    /* <caret> */
                }
            }
        """,
        isHintExpected = false,
    )
    }

    @Test
    fun testCommaInKDocInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    /** <caret> */
                }
            }
        """,
        isHintExpected = false,
    )
    }

    @Test
    fun testCommaAfterBlockCommentInArgumentList(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1 /* first */<caret>)
            }
        """,
        isHintExpected = true,
    )
    }

    @Test
    fun testCommaAfterKDocInArgumentList(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1 /** first */<caret>)
            }
        """,
        isHintExpected = true,
    )
    }

    @Test
    fun testCommaAfterCharacterLiteralInArgumentList(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(a: Char, b: Char) {}
            fun test() {
                foo('a'<caret>)
            }
        """,
        isHintExpected = true,
    )
    }

    @Test
    fun testCommaInBlankKDocLineInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    /**
                    <caret>
                    */
                }
            }
        """,
        isHintExpected = false,
    )
    }

    @Test
    fun testCommaReplacesSelectionThatEndsInComment(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        ',',
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1<selection>, 2 // note<caret></selection>
                )
            }
        """,
        isHintExpected = true,
    )
    }

    @Test
    fun testCommaAfterBlockCommentInArgumentListWithStaleParameterListStart(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestWithStaleParameterListStart(
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1 /* first */<caret>)
            }
        """,
    )
    }

    @Test
    fun testCommaAfterKDocInArgumentListWithStaleParameterListStart(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTestWithStaleParameterListStart(
        """
            fun foo(a: Int, b: Int) {}
            fun test() {
                foo(1 /** first */<caret>)
            }
        """,
    )
    }

    @Test
    fun testExplicitParameterInfoInCommentInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText(
            "a.kt",
            """
                fun foo(f: () -> Unit) {}
                fun test() {
                    foo {
                        // <caret>
                    }
                }
            """.trimIndent()
        )
        withContext(Dispatchers.EDT) {
            myFixture.performEditorAction(IdeActions.ACTION_EDITOR_SHOW_PARAMETER_INFO)
            AbstractParameterInfoTestCase.waitForParameterInfo()

            assertNotNull(hintFixture.currentHintText, "The parameter info is expected to show")
        }
    }

    @Test
    fun testLeftParenthesisInCommentInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        '(',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    // bar<caret>
                }
            }
        """,
        isHintExpected = false,
    )
    }

    @Test
    fun testLeftBraceInCommentInsideLambda(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        doTest(
        '{',
        """
            fun foo(f: () -> Unit) {}
            fun test() {
                foo {
                    // <caret>
                }
            }
        """,
        isHintExpected = false,
    )
    }

    private suspend fun doTest(c: Char, text: String, isHintExpected: Boolean) {
        myFixture.configureByText("a.kt", text.trimIndent())
        withContext(Dispatchers.EDT) {
            myFixture.type(c)
            AutoPopupParameterInfoTestUtil.waitForAutoPopup(myFixture.project)
            AutoPopupParameterInfoTestUtil.waitForParameterInfoUpdate(myFixture.editor)
            AbstractParameterInfoTestCase.waitForParameterInfo()

            if (isHintExpected) {
                PlatformTestUtil.waitWithEventsDispatching(
                    "The parameter info is expected to pop up",
                    { hintFixture.currentHintText != null },
                    10,
                )
            } else {
                assertNull(hintFixture.currentHintText, "The parameter info is not expected to pop up")
            }
        }
    }

    /**
     * Inserts `,` without the typed handler and shows the parameter info with a stale parameter list start.
     * The auto-popup gets this value when it reads the caret offset before the typed character is inserted.
     */
    private suspend fun doTestWithStaleParameterListStart(text: String) {
        myFixture.configureByText("a.kt", text.trimIndent())
        withContext(Dispatchers.EDT) {
            val project = myFixture.project
            val editor = myFixture.editor
            val staleParameterListStart = editor.caretModel.offset - 1
            WriteCommandAction.runWriteCommandAction(project) {
                EditorModificationUtilEx.insertStringAtCaret(editor, ",")
            }
            PsiDocumentManager.getInstance(project).commitAllDocuments()

            ShowParameterInfoHandler.invoke(project, editor, myFixture.file, staleParameterListStart, null, false)
            AbstractParameterInfoTestCase.waitForParameterInfo()

            assertNotNull(hintFixture.currentHintText, "The parameter info is expected to pop up")
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
