// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.actions

import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.progress.coroutineToIndicator
import com.intellij.openapi.progress.runBlockingCancellable
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.impl.source.codeStyle.CodeFormattingData
import com.intellij.psi.impl.source.codeStyle.CodeFormattingDataPreparer
import com.intellij.psi.impl.source.codeStyle.PreFormatProcessor
import com.intellij.psi.xml.XmlAttributeValue
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.application
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestApplication
class ReformatCodeProcessorInjectionTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val initialText = "<root value=\"injected\"/>"
  private val fileFixture = projectFixture.moduleFixture().sourceRootFixture().psiFileFixture("test.xml", initialText)

  @Test
  @RegistryKey(key = "reformat.code.processor.wait.for.async.doc.commit", value = "true")
  fun `read action restart formats the moved injection`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    // 1. Formatting prepares the injection ranges and pauses.
    // 2. The test starts a write action, which cancels the read action.
    // 3. The write action moves the injection.
    // 4. Formatting retries preparation and formats the moved injection.
    // 5. The test checks that preparation ran again and the injected text changed.
    val psiFile = fileFixture.get()
    val documentManager = PsiDocumentManager.getInstance(psiFile.project)
    val injectionManager = InjectedLanguageManager.getInstance(psiFile.project)
    val document = readAction { requireNotNull(documentManager.getDocument(psiFile)) }

    MultiHostInjector.MULTIHOST_INJECTOR_EP_NAME.getPoint(psiFile.project).registerExtension(object : MultiHostInjector, DumbAware {
      override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(XmlAttributeValue::class.java)

      override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
        val host = context as PsiLanguageInjectionHost
        registrar.startInjecting(PlainTextLanguage.INSTANCE)
          .addPlace(null, null, host, TextRange(1, host.textLength - 1))
          .doneInjecting()
      }
    }, disposable)

    readAction {
      assertNotNull(injectionManager.findInjectedElementAt(psiFile, initialText.indexOf("injected")))
    }

    val prepared = CompletableDeferred<Unit>()
    val fileChanged = CompletableDeferred<Unit>()
    val preparationAttempts = AtomicInteger()
    CodeFormattingDataPreparer.EP_NAME.point.registerExtension(object : CodeFormattingDataPreparer() {
      override fun prepareFormattingData(file: PsiFile, ranges: MutableList<TextRange>, data: CodeFormattingData) {
        if (file != psiFile) return
        assertFalse(application.isWriteAccessAllowed)
        preparationAttempts.incrementAndGet()
        prepared.complete(Unit)
        runBlockingCancellable { fileChanged.await() }
      }
    }, disposable)

    var processedInjections = 0
    PreFormatProcessor.EP_NAME.point.registerExtension(PreFormatProcessor { element, range ->
      val file = element.psi.containingFile
      if (injectionManager.isInjectedFragment(file) && injectionManager.getTopLevelFile(file) == psiFile) {
        processedInjections++
        val injectedDocument = requireNotNull(documentManager.getDocument(file))
        injectedDocument.setText("INJECTED")
        documentManager.commitDocument(injectedDocument)
      }
      range
    }, disposable)

    val formatting = async {
      coroutineToIndicator { ReformatCodeProcessor(psiFile, false).processFilesUnderProgress(it) }
    }

    prepared.await()
    writeCommandAction(psiFile.project, "Move injected fragment") {
      document.insertString(0, "<!-- moved -->\n")
      fileChanged.complete(Unit)
    }

    assertTrue(formatting.await())
    assertTrue(preparationAttempts.get() >= 2)
    assertEquals(1, processedInjections)
    readAction {
      assertEquals("INJECTED", (psiFile as XmlFile).document?.rootTag?.getAttributeValue("value"))
    }
  }
}
