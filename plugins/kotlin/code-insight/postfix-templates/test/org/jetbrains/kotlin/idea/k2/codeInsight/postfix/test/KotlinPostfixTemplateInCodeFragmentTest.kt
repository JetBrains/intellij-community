// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.codeInsight.postfix.test

import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.KotlinJvmLightProjectDescriptor
import org.jetbrains.kotlin.idea.util.application.executeCommand
import org.jetbrains.kotlin.psi.KtBlockCodeFragment
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinPostfixTemplateInCodeFragmentTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinJvmLightProjectDescriptor.DEFAULT)
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @BeforeEach
    fun setUpTemplateTesting() {
        TemplateManagerImpl.setTemplateTesting(myFixture.testRootDisposable)
    }

    private suspend fun getContextElement(): KtNamedFunction {
        myFixture.configureByText("Context.kt", "fun context() { val x = 0 }")
        return readAction {
            val ktFile = myFixture.file as KtFile
            ktFile.declarations.single() as KtNamedFunction
        }
    }

    private fun expandInCodeFragment(fragmentText: String): String = timeoutRunBlocking(1.minutes) {
        val context = getContextElement()
        val fragment = readAction { KtBlockCodeFragment(myFixture.project, "fragment.kt", fragmentText, "", context) }
        myFixture.configureFromExistingVirtualFile(fragment.virtualFile)
        withContext(Dispatchers.EDT) {
            try {
                myFixture.type("\t")
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
                myFixture.editor.document.text
            } finally {
                val templateState = TemplateManagerImpl.getTemplateState(myFixture.editor)
                if (templateState?.isFinished == false) {
                    myFixture.project.executeCommand("") { templateState.gotoEnd(false) }
                }
            }
        }
    }

    @Test
    fun testIfPostfixExpandsInCodeFragment() {
        val text = expandInCodeFragment("true.if<caret>")
        assertTrue(text.contains("if (true)"), "Expected 'if (true)' in result, got: $text")
    }

    @Test
    fun testSoutPostfixExpandsInCodeFragment() {
        val text = expandInCodeFragment("\"hello\".sout<caret>")
        assertTrue(text.contains("println"), "Expected 'println' in result, got: $text")
    }
}
