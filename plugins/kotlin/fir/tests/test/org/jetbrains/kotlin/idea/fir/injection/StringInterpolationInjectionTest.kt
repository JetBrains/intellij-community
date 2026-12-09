// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.injection

import com.intellij.lang.html.HTMLLanguage
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.undo.UndoManager
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.injection.Injectable
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class StringInterpolationInjectionTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testInterpolationSimpleName(): Unit = doTest(
        """
                        const val body = "Hello!"
                        fun foo(){
                            "<html>${"$"}body</html><caret>"
                        }
                    """,
        "<html>Hello!</html>"
    )



        @Test
        fun testInterpolationBlock(): Unit = doTest(
        """
            const val a = "Hello "
            const val body = "World!"
            fun foo(){
                
                "<html>${"$"}{a + body}</html><caret>"
            }
                    """,
        "<html>Hello World!</html>"
    )

    private fun doTest(text: String, expectedText: String): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        myFixture.configureByText("Injected.kt", text)

        withContext(Dispatchers.EDT) {
            InjectLanguageAction.invokeImpl(
                myFixture.project,
                myFixture.editor,
                myFixture.file,
                Injectable.fromLanguage(HTMLLanguage.INSTANCE)
            )
        }

        readAction {
            val injectedElement = injectedElement ?: error("no injection")
            assertEquals(HTMLLanguage.INSTANCE, injectedElement.language)
            val containingFile = injectedElement.containingFile
            assertEquals(expectedText, containingFile.text)
            assertFalse(
                InjectedLanguageManager.getInstance(containingFile.project).isFrankensteinInjection(containingFile),
                "Shouldn't be FRANKENSTEIN"
            )
        }

        undo(myFixture.editor)
    }

    private suspend fun undo(editor: Editor) {
        withContext(Dispatchers.EDT) {
            val oldTestDialog = TestDialogManager.setTestDialog(TestDialog.OK)
            try {
                val undoManager = UndoManager.getInstance(myFixture.project)
                val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
                undoManager.undo(textEditor)
            } finally {
                TestDialogManager.setTestDialog(oldTestDialog)
            }
        }
    }

    private val injectedLanguageManager: InjectedLanguageManager
        get() = InjectedLanguageManager.getInstance(myFixture.project)

    private val injectedElement: PsiElement?
        get() = injectedLanguageManager.findInjectedElementAt(topLevelFile, topLevelCaretPosition)

    private val topLevelFile: PsiFile get() = myFixture.file.let { injectedLanguageManager.getTopLevelFile(it) }

    private val topLevelCaretPosition get() = myFixture.editor.caretModel.offset

    companion object {
        private val descriptor: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()

        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
