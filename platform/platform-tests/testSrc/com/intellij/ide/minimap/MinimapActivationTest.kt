// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.minimap

import com.intellij.ide.minimap.settings.MinimapSettings
import com.intellij.ide.minimap.settings.MinimapSettingsState
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.ui.ComponentUtil
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.awt.event.MouseWheelListener
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.SwingUtilities

/**
 * Guards the minimap *activation* path: given availability + the enabled setting + a supported file, the
 * [MinimapService] must actually attach a `MinimapPanel` to the editor (and must not when any precondition fails).
 * This catches the "minimap silently never appears" regression that the render/pure-logic tests cannot see.
 */
@TestApplication
class MinimapActivationTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  private val project: Project
    get() = projectFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private var originalState: MinimapSettingsState? = null

  private val editors = mutableListOf<EditorImpl>()

  @BeforeEach
  fun setUp() {
    originalState = MinimapSettings.getInstance().state.copy()
    setSettings(enabled = true)
  }

  @AfterEach
  fun tearDown() {
    timeoutRunBlocking(context = Dispatchers.EDT) {
      editors.forEach { EditorFactory.getInstance().releaseEditor(it) }
    }
    originalState?.let { MinimapSettings.getInstance().setState(it) }
  }

  private fun setSettings(enabled: Boolean, insideScrollbar: Boolean = false) {
    MinimapSettings.getInstance().setState(
      MinimapSettings.getInstance().state.copy(enabled = enabled, insideScrollbar = insideScrollbar)
    )
  }

  private fun openMainEditor(name: String, text: String): EditorImpl {
    val virtualFile = myFixture.configureByText(name, text).virtualFile
    val document = FileDocumentManager.getInstance().getDocument(virtualFile)!!
    val editor = EditorFactory.getInstance()
      .createEditor(document, project, virtualFile, false, EditorKind.MAIN_EDITOR) as EditorImpl
    editors.add(editor)
    return editor
  }

  private fun openAndUpdate(name: String, text: String): EditorImpl {
    val editor = openMainEditor(name, text)
    MinimapService.getInstance().editorOpened(editor)
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    return editor
  }

  @Test
  fun testInstalledWhenAvailableEnabledAndSupported(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = openAndUpdate("a.txt", "alpha\nbeta\ngamma\n")
    assertTrue(MinimapService.getInstance().isMinimapInstalled(editor))
  }

  @Test
  fun testEditorFactoryInstallsMinimapAsynchronously(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = openMainEditor("a.txt", "alpha\nbeta\ngamma\n")
    val service = MinimapService.getInstance()
    assertFalse(service.isMinimapInstalled(editor), "The editor callback must defer minimap initialization.")

    PlatformTestUtil.waitWithEventsDispatching(
      "The editor callback did not install the minimap.",
      { service.isMinimapInstalled(editor) },
      5,
    )
  }

  @Test
  fun testBuildsInitialSnapshot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = openAndUpdate("a.txt", (0 until 100).joinToString("\n") { "line $it" })
    val minimap = (editor.component as JPanel).components.filterIsInstance<MinimapPanel>().single()

    PlatformTestUtil.waitWithEventsDispatching(
      "The minimap snapshot was not built.",
      { minimap.currentSnapshot()?.tokenEntries?.isNotEmpty() == true },
      5,
    )
  }

  @Test
  fun testNotInstalledWhenDisabled(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    setSettings(enabled = false)
    val editor = openAndUpdate("a.txt", "alpha\nbeta\n")
    assertFalse(MinimapService.getInstance().isMinimapInstalled(editor))
  }

  @Test
  fun testWheelEventIsForwardedToEditorScrollPane(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val editor = openAndUpdate("a.txt", (0 until 100).joinToString("\n") { "line $it" })
    val minimap = (editor.component as JPanel).components.filterIsInstance<MinimapPanel>().single()
    val scrollPane = ComponentUtil.getParentOfType(JScrollPane::class.java, editor.contentComponent)!!
    var forwardedEvent: MouseWheelEvent? = null
    val recordingListener = MouseWheelListener { forwardedEvent = it }
    scrollPane.addMouseWheelListener(recordingListener)
    Disposer.register(testRootDisposable) { scrollPane.removeMouseWheelListener(recordingListener) }

    val event = MouseWheelEvent(
      minimap,
      MouseEvent.MOUSE_WHEEL,
      1,
      0,
      0,
      0,
      0,
      0,
      0,
      false,
      MouseWheelEvent.WHEEL_UNIT_SCROLL,
      3,
      1,
      0.25,
    )
    minimap.mouseWheelListeners.single().mouseWheelMoved(event)

    assertNotNull(forwardedEvent, "the editor scroll pane must receive the wheel event")
    assertSame(scrollPane, forwardedEvent!!.source)
    assertEquals(event.preciseWheelRotation, forwardedEvent!!.preciseWheelRotation, 0.0)
    assertEquals(event.scrollAmount, forwardedEvent!!.scrollAmount)

    forwardedEvent = null
    val zeroDeltaEvent = MouseWheelEvent(
      minimap,
      MouseEvent.MOUSE_WHEEL,
      2,
      0,
      0,
      0,
      0,
      0,
      0,
      false,
      MouseWheelEvent.WHEEL_UNIT_SCROLL,
      0,
      0,
      0.0,
    )
    minimap.mouseWheelListeners.single().mouseWheelMoved(zeroDeltaEvent)

    assertNotNull(forwardedEvent, "the editor scroll pane must receive a zero-delta wheel event")
  }

  @Test
  fun testInsideScrollbarMinimapStartsBelowStatus(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    setSettings(enabled = true, insideScrollbar = true)
    val editor = openAndUpdate("a.txt", (0 until 100).joinToString("\n") { "line $it" })
    val scrollPane = editor.scrollPane as JBScrollPane
    val status = scrollPane.statusComponent!!
    status.preferredSize = Dimension(200, 30)
    layoutEditor(editor)

    val statusBounds = SwingUtilities.convertRectangle(status.parent, status.bounds, scrollPane)
    val minimap = scrollPane.components.filterIsInstance<MinimapPanel>().single()
    val viewport = scrollPane.viewport
    assertTrue(statusBounds.height > 0, "The status component has no height: $statusBounds")
    assertTrue(statusBounds.y < viewport.y + viewport.height, "The status component is below the viewport: $statusBounds")
    assertTrue(statusBounds.x < minimap.x + minimap.width, "The status component is right of the minimap: $statusBounds")
    assertEquals(statusBounds.y + statusBounds.height, minimap.y)
    assertEquals(viewport.y + viewport.height, minimap.y + minimap.height)
    waitForSnapshotOfPanelHeight(minimap)

    status.isVisible = false
    layoutEditor(editor)
    assertEquals(viewport.y, minimap.y)
    waitForSnapshotOfPanelHeight(minimap)
  }

  private fun layoutEditor(editor: EditorImpl) {
    val component = editor.component
    component.setSize(800, 600)
    UIUtil.layoutRecursively(component)
  }

  private fun waitForSnapshotOfPanelHeight(minimap: MinimapPanel) {
    PlatformTestUtil.waitWithEventsDispatching(
      { "The minimap snapshot height ${minimap.currentSnapshot()?.context?.panelHeight} is not the panel height ${minimap.height}." },
      { minimap.currentSnapshot()?.context?.panelHeight == minimap.height },
      5,
    )
  }
}
