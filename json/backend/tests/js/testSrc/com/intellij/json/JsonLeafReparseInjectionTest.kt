// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json

import com.intellij.json.psi.JsonArray
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.application.EDT
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A JSON string leaf with an injected fragment gets a new text without a reparse of its container.
 * The host of the injected fragment is the parent of the leaf.
 * So the injection update must find the host around the new leaf, and keep the injected file.
 * An injected file over several hosts must also find the hosts left and right of the leaf.
 */
@TestApplication
class JsonLeafReparseInjectionTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testTypingInAStringWithAnInjectedFragmentKeepsTheInjectedFile() {
    checkTyping("""{"a": "ab<caret>c", "b": 1}""", "abxxc", ::injectIntoEachString)
  }

  @Test
  fun testTypingInTheFirstHostOfAnInjectionKeepsTheInjectedFile() {
    checkTyping("""{"a": ["ab<caret>c", "def"]}""", "abxxcdef", ::injectIntoEachArray)
  }

  @Test
  fun testTypingInTheLastHostOfAnInjectionKeepsTheInjectedFile() {
    checkTyping("""{"a": ["abc", "de<caret>f"]}""", "abcdexxf", ::injectIntoEachArray)
  }

  /**
   * Types 'x' two times at the caret in the host document, and commits the document after each char.
   * The second char checks the shreds that the first commit made.
   * Checks that the host and the injected file stay valid, and that the injected file has [expectedText].
   */
  private fun checkTyping(text: String, expectedText: String, inject: (MultiHostRegistrar, PsiElement) -> Unit) = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      registerInjector(inject)
      myFixture.configureByText("a.json", text)
      val manager = InjectedLanguageManager.getInstance(myFixture.project)
      val injectedFile = myFixture.file
      assertTrue(manager.isInjectedFragment(injectedFile), "the caret must be in the injected fragment")
      val hostFile = manager.getTopLevelFile(injectedFile)
      val offset = manager.injectedToHost(injectedFile, myFixture.caretOffset)
      val host = PsiTreeUtil.getParentOfType(hostFile.findElementAt(offset), PsiLanguageInjectionHost::class.java)!!
      val documentManager = PsiDocumentManager.getInstance(myFixture.project)

      for (i in 0..1) {
        WriteCommandAction.runWriteCommandAction(myFixture.project) {
          documentManager.getDocument(hostFile)!!.insertString(offset + i, "x")
        }
        documentManager.commitAllDocuments()
      }

      assertTrue(host.isValid, "the host must stay, because only its leaf gets the new text")
      assertTrue(injectedFile.isValid, "the injected file must stay valid")
      assertEquals(expectedText, injectedFile.text)
      assertSame(injectedFile, injectedFile(host), "the injected file must be the same")
    }
  }

  private fun injectedFile(host: PsiLanguageInjectionHost): PsiFile? {
    return InjectedLanguageManager.getInstance(myFixture.project).getInjectedPsiFiles(host)?.singleOrNull()?.first?.containingFile
  }

  /** Injects plain text into the text of each string literal, without the quotes. */
  private fun injectIntoEachString(registrar: MultiHostRegistrar, context: PsiElement) {
    val host = context as? PsiLanguageInjectionHost ?: return
    registrar.startInjecting(PlainTextLanguage.INSTANCE)
    addText(registrar, host)
    registrar.doneInjecting()
  }

  /** Injects plain text into the texts of all string literals of an array, as one injected file. */
  private fun injectIntoEachArray(registrar: MultiHostRegistrar, context: PsiElement) {
    val array = context as? JsonArray ?: return
    val hosts = array.valueList.filterIsInstance<PsiLanguageInjectionHost>()
    if (hosts.isEmpty()) return
    registrar.startInjecting(PlainTextLanguage.INSTANCE)
    for (host in hosts) {
      addText(registrar, host)
    }
    registrar.doneInjecting()
  }

  private fun addText(registrar: MultiHostRegistrar, host: PsiLanguageInjectionHost) {
    registrar.addPlace(null, null, host, TextRange(1, host.textLength - 1))
  }

  private fun registerInjector(inject: (MultiHostRegistrar, PsiElement) -> Unit) {
    val injector = object : MultiHostInjector {
      override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) = inject(registrar, context)

      override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(JsonStringLiteral::class.java, JsonArray::class.java)
    }
    InjectedLanguageManager.getInstance(myFixture.project).registerMultiHostInjector(injector, myFixture.testRootDisposable)
  }
}
