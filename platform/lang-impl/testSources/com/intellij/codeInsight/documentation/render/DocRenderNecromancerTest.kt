// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation.render

import com.intellij.idea.TestFor
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.impl.zombie.Necromancer
import com.intellij.openapi.editor.impl.zombie.Necropolis
import com.intellij.openapi.editor.impl.zombie.SpawnRecipe
import com.intellij.openapi.editor.impl.zombie.Zombie
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.InlineDocumentation
import com.intellij.platform.backend.documentation.InlineDocumentationProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class DocRenderNecromancerTest {
  private companion object {
    val projectFixture = projectFixture(openAfterCreation = true)
    val sourceRoot = projectFixture.moduleFixture().sourceRootFixture()
  }

  private val fileFixture = sourceRoot.psiFileFixture("sample.txt", "/** doc */")

  @Test
  fun `the cache renders the documentation of a committed document`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val file = fileFixture.get().virtualFile
    maskInlineDocumentation(disposable)
    withEditor(project, file) { editor ->
      spawnNoZombie(project, file, editor)
      assertThat(renderedItems(editor)).hasSize(1)
    }
  }

  @Test
  @TestFor(issues = ["IJPL-249927"])
  fun `the cache skips an uncommitted document`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val file = fileFixture.get().virtualFile
    maskInlineDocumentation(disposable)
    withEditor(project, file) { editor ->
      val document = editor.document
      val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx
      try {
        withContext(Dispatchers.EDT) {
          documentManager.disableBackgroundCommit(disposable)
          WriteCommandAction.runWriteCommandAction(project) {
            document.deleteString(3, document.textLength)
          }
          assertThat(documentManager.isCommitted(document)).isFalse()
        }
        spawnNoZombie(project, file, editor)
        assertThat(renderedItems(editor)).isNullOrEmpty()
      } finally {
        withContext(NonCancellable + Dispatchers.EDT) {
          documentManager.commitDocument(document)
        }
      }
    }
  }

  private fun maskInlineDocumentation(disposable: Disposable) {
    ExtensionTestUtil.maskExtensions(
      InlineDocumentationProvider.EP_NAME,
      listOf(WholeFileDocumentationProvider()),
      disposable,
    )
  }

  private suspend fun withEditor(project: Project, file: VirtualFile, action: suspend (EditorEx) -> Unit) {
    val document = readAction {
      requireNotNull(FileDocumentManager.getInstance().getDocument(file))
    }
    val editor = withContext(Dispatchers.EDT) {
      val editor = EditorFactory.getInstance().createEditor(document, project) as EditorEx
      DocRenderManager.setDocRenderingEnabled(editor, true)
      editor
    }
    try {
      action(editor)
    } finally {
      withContext(NonCancellable + Dispatchers.EDT) {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  private suspend fun spawnNoZombie(project: Project, file: VirtualFile, editor: EditorEx) {
    val document = editor.document
    val recipe = SpawnRecipe(
      project,
      0,
      file,
      document,
      document.modificationStamp,
      editorSupplier = { editor },
      highlighterReady = {},
    )
    docRenderNecromancer(project).spawnZombie(recipe, null)
  }

  private suspend fun renderedItems(editor: EditorEx): Collection<DocRenderItem>? {
    return withContext(Dispatchers.EDT) {
      DocRenderItemManager.getInstance().getItems(editor)
    }
  }

  private suspend fun docRenderNecromancer(project: Project): Necromancer<Zombie> {
    val necropolis = requireNotNull(Necropolis.getInstanceAsync(project))
    var necromancer: Necromancer<Zombie>? = null
    waitUntil("the necromancers are awake") {
      try {
        necromancer = necropolis.necromancerByName("graved-doc-render")
        true
      } catch (_: IllegalStateException) {
        false
      }
    }
    return requireNotNull(necromancer)
  }
}

/**
 * Documents the whole PSI file.
 * The documentation range follows the PSI text, not the document text.
 *
 * Thread-safe.
 */
private class WholeFileDocumentationProvider : InlineDocumentationProvider {
  override fun inlineDocumentationItems(file: PsiFile): Collection<InlineDocumentation> {
    return listOf(TextDocumentation(file.textRange))
  }

  override fun findInlineDocumentation(file: PsiFile, textRange: TextRange): InlineDocumentation? {
    return null
  }
}

/**
 * Documentation with a fixed text and no owner.
 *
 * Thread-safe.
 */
private class TextDocumentation(private val range: TextRange) : InlineDocumentation {
  override fun getDocumentationRange(): TextRange {
    return range
  }

  override fun getDocumentationOwnerRange(): TextRange? {
    return null
  }

  override fun renderText(): String {
    return "doc"
  }

  override fun getOwnerTarget(): DocumentationTarget? {
    return null
  }
}
