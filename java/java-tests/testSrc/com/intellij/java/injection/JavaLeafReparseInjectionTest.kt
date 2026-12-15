// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.injection

import com.intellij.injected.editor.EditorWindow
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiLiteralExpression
import com.intellij.testFramework.EdtTestUtil
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.fixtures.lightJavaTestDescriptor
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Typing in an injected fragment reparses only the string leaf of the host.
 * The injected editor and the injected file stay, because the injection update finds the host around the reparsed leaf.
 */
@TestApplication
class JavaLeafReparseInjectionTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor())
  }

  private val daemonFixture = injectedLanguageFixture(projectFixture)

  @Test
  fun testTypingInAnInjectedFragmentKeepsTheInjectedFile() {
    val fixture = daemonFixture.get().fixture
    injectJavaIntoStrings()
    daemonFixture.get().configureFromFileText("A.java", "class A { void m() { String s = \"class C { int ab<caret>c; }\"; } }")
    EdtTestUtil.runInEdtAndWait<Throwable> {
      val editor = fixture.editor
      assertInstanceOf(EditorWindow::class.java, editor, "the caret must be in the injected fragment")
      val injectedFile = fixture.file
      fixture.type('x')
      PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()
      assertFalse((editor as EditorWindow).isDisposed, "the injected editor must stay")
      assertTrue(injectedFile.isValid, "the injected file must stay valid")
      assertEquals("class C { int abxc; }", injectedFile.text)
    }
  }

  /** Injects Java into the text of each string literal, without the quotes. */
  private fun injectJavaIntoStrings() {
    val fixture = daemonFixture.get().fixture
    val injector = object : MultiHostInjector {
      override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
        val host = context as? PsiLanguageInjectionHost ?: return
        if (host.textLength < 2) return
        registrar.startInjecting(JavaLanguage.INSTANCE).addPlace(null, null, host, TextRange(1, host.textLength - 1)).doneInjecting()
      }

      override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(PsiLiteralExpression::class.java)
    }
    InjectedLanguageManager.getInstance(fixture.project).registerMultiHostInjector(injector, fixture.testRootDisposable)
  }
}
