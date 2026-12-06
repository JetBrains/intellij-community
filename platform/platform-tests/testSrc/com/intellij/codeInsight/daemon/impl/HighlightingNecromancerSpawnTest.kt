// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.openapi.editor.impl.stickyLines.StickyLinesModelImpl
import com.intellij.openapi.editor.impl.zombie.Necropolis
import com.intellij.openapi.editor.impl.zombie.SpawnRecipe
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.markup.MarkupEditorFilter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
internal class HighlightingNecromancerSpawnTest {
  private val projectFixture: TestFixture<Project> = projectFixture()

  @Test
  fun `a restored highlighter is complete when the listeners get it`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val necromancer = highlightingNecromancer(project)
    val file = LightVirtualFile("restored.txt", "class A {\n  void m() {}\n}\n")
    val document = readAction { FileDocumentManager.getInstance().getDocument(file)!! }
    val markupModel = DocumentMarkupModel.forDocument(document, project, true) as MarkupModelEx
    val added = ConcurrentLinkedQueue<AddedHighlighter>()
    val attributeChanges = AtomicInteger()
    markupModel.addMarkupModelListener(disposable, object : MarkupModelListener {
      override fun afterAdded(highlighter: RangeHighlighterEx) {
        added.add(AddedHighlighter(highlighter))
      }

      override fun attributesChanged(
        highlighter: RangeHighlighterEx,
        renderersChanged: Boolean,
        fontStyleChanged: Boolean,
        foregroundColorChanged: Boolean,
      ) {
        attributeChanges.incrementAndGet()
      }
    })
    val stickyLine = HighlightingLimb(
      0,
      9,
      0,
      HighlighterTargetArea.EXACT_RANGE,
      TextAttributesKey.find(STICKY_LINE_KEY_NAME),
      null,
      null
    )
    val iconLine = HighlightingLimb(
      12,
      23,
      HighlighterLayer.ERROR,
      HighlighterTargetArea.EXACT_RANGE,
      null,
      TextAttributes(),
      AllIcons.General.Error
    )
    val recipe = SpawnRecipe(
      project,
      1,
      file,
      document,
      document.modificationStamp,
      { throw AssertionError("the spawn of highlighting needs no editor") },
      {}
    )
    necromancer.spawnZombie(recipe, listOf(stickyLine, iconLine))
    assertEquals(listOf(true, true), added.map { it.isZombie }, "the listeners get restored highlighters")
    assertEquals(listOf(false, true), added.map { it.hasIcon }, "the listeners get the gutter icon of a restored highlighter")
    assertEquals(0, attributeChanges.get(), "a restored highlighter is complete when it is added")
    val stickyFilter = added.single { it.isStickyLine }.editorFilter
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(document, project)
      try {
        assertFalse(stickyFilter.avaliableIn(editor), "the listeners get a restored sticky line hidden in editors")
      }
      finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private suspend fun highlightingNecromancer(project: Project): HighlightingNecromancer {
    val necropolis = Necropolis.getInstanceAsync(project)!!
    var necromancer: HighlightingNecromancer? = null
    waitUntil("the necromancers are awake") {
      try {
        necromancer = necropolis.necromancerByName(GRAVE_NAME) as HighlightingNecromancer
        true
      }
      catch (_: IllegalStateException) {
        false
      }
    }
    return necromancer!!
  }

  /**
   * What a listener sees of a highlighter in [MarkupModelListener.afterAdded].
   */
  private class AddedHighlighter(highlighter: RangeHighlighterEx) {
    val isZombie: Boolean = HighlightingNecromancer.isZombieMarkup(highlighter)
    val isStickyLine: Boolean = StickyLinesModelImpl.isStickyLine(highlighter)
    val hasIcon: Boolean = highlighter.gutterIconRenderer != null
    val editorFilter: MarkupEditorFilter = highlighter.editorFilter
  }

  private companion object {
    const val GRAVE_NAME = "graved-highlighting" // HighlightingNecromancer.GRAVED_HIGHLIGHTING
    const val STICKY_LINE_KEY_NAME = "STICKY_LINE_MARKER" // StickyLinesModelImpl.STICKY_LINE_MARKER
  }
}
