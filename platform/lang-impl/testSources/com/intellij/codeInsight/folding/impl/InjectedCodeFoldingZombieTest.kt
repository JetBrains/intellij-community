// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.folding.impl

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.impl.source.tree.injected.FoldingRegionWindow
import com.intellij.testFramework.IndexingTestUtil.Companion.suspendUntilIndexesAreReady
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class InjectedCodeFoldingZombieTest {
  private companion object {
    val projectFixture = projectFixture(openAfterCreation = true)
    const val TEXT = "class Sample {\n  String xml = \"\"\"\n    <a>\n      <b>\n      </b>\n      <c>\n      </c>\n    </a>\n    \"\"\";\n}\n"
  }

  private val manager: CodeFoldingManager get() = CodeFoldingManager.getInstance(projectFixture.get())

  @Test
  fun `zombies at injected ranges become injected fold regions`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    suspendUntilIndexesAreReady(project)
    InjectedLanguageManager.getInstance(project).registerMultiHostInjector(XmlInTextBlockInjector(), disposable)
    withEditor { editor, psiFile ->
      updateFoldings(editor, psiFile, firstTime = true)
      val injectedRanges = withContext(Dispatchers.EDT) {
        injectedRegionRanges(editor)
      }
      assertThat(injectedRanges).isNotEmpty()
      withContext(Dispatchers.EDT) {
        replaceRegionsWithZombies(editor)
        FoldingUpdate.clearFoldingCache(editor)
      }
      updateFoldings(editor, psiFile, firstTime = false)
      withContext(Dispatchers.EDT) {
        assertThat(editor.foldingModel.allFoldRegions).noneMatch { FoldingKeys.ZOMBIE_REGION_KEY.isIn(it) }
        assertThat(injectedRegionRanges(editor)).isEqualTo(injectedRanges)
      }
    }
  }

  /**
   * Runs the update of the host fold regions and then the update of the injected fold regions, as the two folding passes do.
   */
  private suspend fun updateFoldings(editor: Editor, psiFile: PsiFile, firstTime: Boolean) {
    val hostUpdate = readAction {
      manager.updateFoldRegionsAsync(editor, firstTime)
    }
    withContext(Dispatchers.EDT) {
      requireNotNull(hostUpdate).run()
    }
    val injectedUpdate = readAction {
      InjectedLanguageManager.getInstance(psiFile.project).findInjectedElementAt(psiFile, TEXT.indexOf("<a>"))
      FoldingUpdate.updateInjectedFoldRegions(editor, psiFile, firstTime)
    }
    withContext(Dispatchers.EDT) {
      requireNotNull(injectedUpdate).run()
    }
  }

  private fun injectedRegionRanges(editor: Editor): List<TextRange> {
    return editor.foldingModel.allFoldRegions
      .filter { FoldingRegionWindow.getInjectedRegion(it) != null }
      .map { it.textRange }
  }

  /**
   * Replaces each fold region of the editor with a zombie region of the same range and placeholder, as the folding cache restores them.
   */
  private fun replaceRegionsWithZombies(editor: Editor) {
    val model = editor.foldingModel as FoldingModelEx
    val regions = model.allFoldRegions.map { it.textRange to it.placeholderText }
    model.runBatchFoldingOperation {
      model.clearFoldRegions()
      for ((range, placeholder) in regions) {
        val zombie = requireNotNull(model.addFoldRegion(range.startOffset, range.endOffset, placeholder))
        zombie.putUserData(FoldingKeys.ZOMBIE_REGION_KEY, true)
      }
    }
  }

  private suspend fun withEditor(action: suspend (Editor, PsiFile) -> Unit) {
    val (editor, psiFile) = withContext(Dispatchers.EDT) {
      val project = projectFixture.get()
      val fileType = FileTypeManager.getInstance().getFileTypeByExtension("java")
      val psiFile = PsiFileFactory.getInstance(project).createFileFromText("Sample.java", fileType, TEXT, 0, true)
      val document = requireNotNull(PsiDocumentManager.getInstance(project).getDocument(psiFile))
      val file = requireNotNull(FileDocumentManager.getInstance().getFile(document))
      val editor = EditorFactory.getInstance().createEditor(document, project, file, false) as EditorEx
      editor.setFile(file)
      editor to psiFile
    }
    try {
      action(editor, psiFile)
    } finally {
      withContext(Dispatchers.EDT) {
        manager.releaseFoldings(editor)
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  private class XmlInTextBlockInjector : MultiHostInjector {
    override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
      if (context is PsiLanguageInjectionHost && context.text.startsWith("\"\"\"")) {
        registrar.startInjecting(requireNotNull(Language.findLanguageByID("XML")))
          .addPlace(null, null, context, ElementManipulators.getValueTextRange(context))
          .doneInjecting()
      }
    }

    override fun elementsToInjectIn(): List<Class<out PsiElement>> {
      return listOf(PsiLanguageInjectionHost::class.java)
    }
  }
}
