// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.injection

import com.intellij.injected.editor.DocumentWindow
import com.intellij.lang.LanguageASTFactory
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.lang.xml.XMLLanguage
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.util.TextRange
import com.intellij.psi.LiteralTextEscaper
import com.intellij.psi.PlainTextTokenTypes
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.XmlElementFactory
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.impl.source.tree.LeafPsiElement
import com.intellij.psi.impl.source.tree.PlainTextASTFactory
import com.intellij.psi.tree.IElementType
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.text.StringOperation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
internal class InjectedPsiUpdateTest {
  private companion object {
    val project = projectFixture()
  }

  private suspend fun createIndentedHostFile(disposable: Disposable): PsiFile {
    LanguageASTFactory.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, object : PlainTextASTFactory() {
      override fun createLeaf(type: IElementType, text: CharSequence): LeafElement? {
        return if (type == PlainTextTokenTypes.PLAIN_TEXT) IndentedHost(text) else super.createLeaf(type, text)
      }
    }, disposable)
    val currentProject = project.get()
    MultiHostInjector.MULTIHOST_INJECTOR_EP_NAME.getPoint(currentProject).registerExtension(IndentedHostInjector(), disposable)
    return readAction {
      PsiFileFactory.getInstance(currentProject).createFileFromText(
        "host.txt", PlainTextFileType.INSTANCE, "  <root></root>", 0, true,
      )
    }
  }

  @Test
  fun `psi edits refresh indented fragments`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val hostFile = createIndentedHostFile(disposable)
    val currentProject = project.get()
    val injectionManager = InjectedLanguageManager.getInstance(currentProject)
    val documentManager = PsiDocumentManager.getInstance(currentProject)
    val injectedFile = readAction {
      injectionManager.findInjectedElementAt(hostFile, 2)!!.containingFile as XmlFile
    }
    val root = readAction { requireNotNull(injectedFile.rootTag) }
    val window = readAction { documentManager.getDocument(injectedFile) as DocumentWindow }

    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(currentProject) {
        CodeStyleManager.getInstance(currentProject).performActionWithFormatterDisabled {
          root.addSubTag(XmlElementFactory.getInstance(currentProject).createTagFromText("<first>\n<value/>\n</first>"), false)
        }
      }
    }
    readAction {
      assertEquals("  <root><first>\n  <value/>\n  </first></root>", hostFile.text)
      assertEquals("<root><first>\n<value/>\n</first></root>", injectedFile.text)
      assertEquals(injectedFile.text, window.text)
      assertEquals(3, window.hostRanges.size)
    }

    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(currentProject) {
        CodeStyleManager.getInstance(currentProject).performActionWithFormatterDisabled {
          root.addSubTag(XmlElementFactory.getInstance(currentProject).createTagFromText("<second/>"), false)
        }
      }
    }
    readAction {
      assertEquals("  <root><first>\n  <value/>\n  </first><second/></root>", hostFile.text)
      assertEquals("<root><first>\n<value/>\n</first><second/></root>", injectedFile.text)
      assertEquals(injectedFile.text, window.text)
      assertSame(injectedFile, injectionManager.findInjectedElementAt(hostFile, 2)!!.containingFile)
    }
  }

  @Test
  fun `an edit can finish when the injector skips a blank line`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val hostFile = createIndentedHostFile(disposable)
    val currentProject = project.get()
    val injectionManager = InjectedLanguageManager.getInstance(currentProject)
    val root = readAction {
      val file = injectionManager.findInjectedElementAt(hostFile, 2)!!.containingFile as XmlFile
      requireNotNull(file.rootTag)
    }

    withContext(Dispatchers.EDT) {
      WriteCommandAction.runWriteCommandAction(currentProject) {
        CodeStyleManager.getInstance(currentProject).performActionWithFormatterDisabled {
          val tag = XmlElementFactory.getInstance(currentProject).createTagFromText("<first>\n\n<value/></first>")
          root.addSubTag(tag, false)
          assertTrue(root.isValid)
        }
      }
    }

    readAction {
      assertEquals("  <root><first>\n  \n  <value/></first></root>", hostFile.text)
      assertTrue(injectionManager.getCachedInjectedDocumentsInRange(hostFile, hostFile.textRange).isEmpty())
      val refreshed = injectionManager.findInjectedElementAt(hostFile, 2)!!.containingFile
      assertEquals("<root><first>\n<value/></first></root>", refreshed.text)
    }
  }

  private class IndentedHost(text: CharSequence) : LeafPsiElement(PlainTextTokenTypes.PLAIN_TEXT, text), PsiLanguageInjectionHost {
    override fun isValidHost(): Boolean = true

    override fun createLiteralTextEscaper(): LiteralTextEscaper<IndentedHost> = LiteralTextEscaper.createSimple(this, false)

    @Suppress("OVERRIDE_DEPRECATION")
    override fun updateText(text: String): PsiLanguageInjectionHost = replaceWithText(text) as IndentedHost

    override fun updateInjectedText(changes: List<PsiLanguageInjectionHost.InjectedTextChange>): PsiLanguageInjectionHost {
      val edits = changes.map { change ->
        StringOperation.replace(change.shred.rangeInsideHost, change.replacement.replace("\n", "\n  "))
      }
      return replaceWithText(StringOperation.applyOperations(text, edits).toString()) as IndentedHost
    }
  }

  private class IndentedHostInjector : MultiHostInjector, DumbAware {
    override fun elementsToInjectIn(): List<Class<out PsiElement>> = listOf(IndentedHost::class.java)

    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
      val host = context as IndentedHost
      val text = host.text
      registrar.startInjecting(XMLLanguage.INSTANCE)
      var start = 0
      while (start < text.length) {
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it + 1 }
        if (!text.startsWith("  \n", start)) {
          registrar.addPlace(null, null, host, TextRange(start + 2, end))
        }
        start = end
      }
      registrar.doneInjecting()
    }
  }
}
