// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.minimap

import com.intellij.ide.minimap.geometry.MinimapGeometryCalculator
import com.intellij.ide.minimap.geometry.MinimapScaleData
import com.intellij.ide.minimap.hover.MinimapHoverHitCheck
import com.intellij.ide.minimap.layout.MinimapLayoutCalculator
import com.intellij.ide.minimap.model.MinimapModel
import com.intellij.ide.minimap.model.MinimapStructureMarker
import com.intellij.ide.minimap.render.MinimapRenderEntry
import com.intellij.ide.minimap.scene.MinimapSceneBuilder
import com.intellij.ide.minimap.scene.MinimapSnapshot
import com.intellij.ide.minimap.settings.MinimapScaleMode
import com.intellij.ide.structureView.StructureViewElementWithRange
import com.intellij.ide.structureView.StructureViewModelBase
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.ide.util.treeView.smartTree.TreeElement
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.PsiStructureViewFactory
import com.intellij.navigation.ItemPresentation
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteIntentReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.impl.editorModelFixture
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.EmptyIcon
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.JPanel

/**
 * End-to-end smoke test of the minimap render pipeline against a real editor (document, syntax highlighter, folding model).
 */
@TestApplication
class MinimapSnapshotSmokeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  private fun buildSnapshot(): MinimapSnapshot {
    val editor = fixture.editor
    val model = MinimapModel(editor)
    Disposer.register(fixture.testRootDisposable, model)
    val sceneBuilder = MinimapSceneBuilder(editor, model, MinimapLayoutCalculator(editor), MinimapGeometryCalculator(editor))
    return WriteIntentReadAction.compute {
      sceneBuilder.buildSnapshot(
        panelWidth = 120,
        panelHeight = 600,
        scaleData = MinimapScaleData(width = 120, fitToHeight = false),
        scaleMode = MinimapScaleMode.FILL,
      )
    }
  }

  @Test
  fun testHoverFollowsStructureUpdatesWithoutEdits(): Unit = timeoutRunBlocking {
    fixture.runTest {
      initText("fun first() {}\nfun second() {}\n")
      setEditorVisibleSize(80, 20)
    }
    val loaded = CompletableDeferred<Unit>()
    val root = object : OutlineElement("root", TextRange.EMPTY_RANGE) {
      @Volatile var declaration: OutlineElement? = null

      override fun getChildren(): Array<out TreeElement> {
        val children = listOfNotNull(declaration).toTypedArray()
        loaded.complete(Unit)
        return children
      }
    }
    val model = CompletableDeferred<StructureViewModelBase>()
    val factory = PsiStructureViewFactory { file ->
      object : TreeBasedStructureViewBuilder() {
        override fun createStructureViewModel(editor: Editor?) = StructureViewModelBase(file, editor, root).also { model.complete(it) }
      }
    }
    val language = readAction { fixture.file.language }
    LanguageStructureViewBuilder.getInstance().addExplicitExtension(language, factory, fixture.testRootDisposable)
    val scope = this
    val panel = withContext(Dispatchers.EDT) {
      MinimapPanel(scope, fixture.editor, JPanel().apply { setSize(1200, 600) })
    }
    try {
      loaded.await()
      val structure = model.await()
      val checker = MinimapHoverHitCheck(fixture.editor)
      suspend fun publish(element: OutlineElement?): MinimapSnapshot {
        withContext(Dispatchers.EDT) {
          root.declaration = element
          structure.fireModelUpdate()
        }
        while (true) {
          val snapshot = withContext(Dispatchers.EDT) { panel.currentSnapshot() }
          if (snapshot != null && snapshot.structureEntries.map { it.element } == listOfNotNull(element)) return snapshot
          delay(10)
        }
      }

      val firstRange = TextRange(4, 14)
      val initial = publish(OutlineElement("first", firstRange))
      val rect = checkNotNull(checker.computeHoverRect(initial.structureEntries.single(), initial.context))
      publish(null)
      withContext(Dispatchers.EDT) {
        val event = MouseEvent(panel, MouseEvent.MOUSE_MOVED, 0, 0, rect.centerX.toInt(), rect.centerY.toInt(), 0, false)
        panel.mouseMotionListeners.forEach { it.mouseMoved(event) }
      }
      val first = OutlineElement("first", firstRange)
      publish(first)
      first.presentationRequested.await()

      val snapshot = publish(OutlineElement("second", TextRange(19, 30)))
      val hit = readAction {
        val target = checkNotNull(checker.computeHoverRect(snapshot.structureEntries.single(), snapshot.context))
        checker.resolveHit(snapshot, Point(target.centerX.toInt(), target.centerY.toInt()))
      }
      assertEquals("second", hit?.text)
      assertSame(EmptyIcon.ICON_16, hit?.icon)
      publish(null)
    }
    finally {
      withContext(Dispatchers.EDT) { panel.onClose() }
    }
  }

  private open class OutlineElement(val name: String, private val range: TextRange) : StructureViewElementWithRange {
    val presentationRequested = CompletableDeferred<Unit>()

    override fun getValue(): Any = name
    override fun getSourceRange(document: Document): TextRange = range
    override fun getChildren(): Array<out TreeElement> = TreeElement.EMPTY_ARRAY
    override fun getPresentation(): ItemPresentation {
      presentationRequested.complete(Unit)
      return object : ItemPresentation {
        override fun getPresentableText(): String = name
        override fun getIcon(unused: Boolean) = EmptyIcon.ICON_16
      }
    }
  }

  @Test
  fun testMinimapSkipsNavigationOnlyFactory(): Unit = timeoutRunBlocking {
    fixture.runTest { initText("example") }
    val model = MinimapModel(fixture.editor)
    Disposer.register(fixture.testRootDisposable, model)
    val factory = object : PsiStructureViewFactory {
      override fun isSuitableForFileStructure(): Boolean = false

      override fun getStructureViewBuilder(psiFile: PsiFile): Nothing =
        error("The minimap requested a navigation-only structure view")
    }
    val language = readAction { fixture.file.language }
    LanguageStructureViewBuilder.getInstance().addExplicitExtension(language, factory, fixture.testRootDisposable)
    readAction { model.findStructureViewBuilder() }
  }

  @Test
  fun testSnapshotHasContentForNonEmptyFile(): Unit = fixture.runTest {
    initText((0 until 30).joinToString("\n") { "value$it = compute($it)" })
    setEditorVisibleSize(80, 20)

    val snapshot = buildSnapshot()

    assertTrue(snapshot.geometry.minimapHeight > 0, "minimap should have a non-degenerate height")
    assertFalse(snapshot.tokenEntries.isEmpty(), "minimap should render token rectangles for a non-empty file")
    assertNotNull(snapshot.layoutMetrics, "layout metrics should be computed for a non-empty file")
  }

  @Test
  fun testSnapshotIsGracefulForEmptyFile(): Unit = fixture.runTest {
    initText("")
    setEditorVisibleSize(80, 20)

    val snapshot = buildSnapshot()

    assertTrue(snapshot.geometry.minimapHeight >= 0)
    assertTrue(snapshot.tokenEntries.isEmpty(), "an empty document has nothing to render")
  }

  @Test
  fun testStructureEntriesDoNotRetainStructureElementsDirectly(): Unit = fixture.runTest {
    assertHasNoStructureElementField(MinimapStructureMarker::class.java)
    assertHasNoStructureElementField(MinimapRenderEntry::class.java)
  }

  private fun assertHasNoStructureElementField(clazz: Class<*>) {
    val retainingField = clazz.declaredFields.firstOrNull { StructureViewTreeElement::class.java.isAssignableFrom(it.type) }
    assertNull(retainingField, "${clazz.simpleName} must not retain a structure element directly")
  }
}
