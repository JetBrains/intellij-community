// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.intellij.ide.DataManager
import com.intellij.ide.impl.HeadlessDataManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.platform.compose.swing.components.Comment
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.ui.WidthBasedLayout
import kotlinx.coroutines.Dispatchers
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Row
import org.jetbrains.compose.swing.foundation.layout.height
import org.jetbrains.compose.swing.foundation.layout.width
import org.jetbrains.compose.swing.foundation.layout.wrapContentHeight
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.accessibleName
import org.jetbrains.compose.swing.style.enabled
import org.jetbrains.compose.swing.test.runComposeSwingTest
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.FlowLayout
import java.util.concurrent.atomic.AtomicInteger
import javax.accessibility.Accessible
import javax.accessibility.AccessibleRole
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * When a hosted composition runs, and when it ends.
 *
 * A plain host joins the composition its window shares, so a host built away from any window holds a mount
 * waiting for one. A page does not wait: it composes as it is built, because Settings search walks a page it
 * never displays. Either way the lifetime ends with the [com.intellij.openapi.Disposable] the host was given,
 * and with nothing else.
 */
@TestApplication
class ComposeSwingPanelTest {

  private class TestConfigurable : ComposeSwingSearchableConfigurable() {
    override fun getId(): String = "test.compose.swing.host"
    override fun getDisplayName(): String = "Test"

    @Composable
    override fun ComposeContent() {
      Label("page")
    }
  }

  private val Component.awaitsAWindow: Boolean get() = hierarchyListeners.isNotEmpty()

  /** The text of every label the host holds, which is what an off-screen traversal of it would read. */
  private val Container.labels: List<String>
    get() = components.filterIsInstance<JLabel>().map { it.text }

  private val Container.descendants: List<Component>
    get() = components.flatMap { listOf(it) + ((it as? Container)?.descendants.orEmpty()) }

  /** The host answers an IDE layout that asks for the content's height at a given width. */
  @Test
  fun theHeightTheHostAnswersFollowsTheWidthItIsAskedAbout() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withComposedPanel({ Column { Comment(LONG_TEXT) } }) { panel ->
      val wide = panel.getPreferredHeight(600)
      val narrow = panel.getPreferredHeight(150)

      assertTrue(narrow > wide, "a wrapping comment is taller at a narrower width: $narrow at 150, $wide at 600")
    }
  }

  /** The host is the root of the content's layout, so a layout modifier applies at the top level. */
  @Test
  fun aTopLevelLayoutModifierApplies() = timeoutRunBlocking(context = Dispatchers.EDT) {
    withComposedPanel({ Label("top", SwingModifier.wrapContentHeight(Alignment.Top)) }) { panel ->
      panel.setSize(300, 200)
      panel.doLayout()

      val label = panel.components.single() as JLabel
      assertEquals(0, label.y)
      assertEquals(label.preferredSize.height, label.height, "the label keeps its own height")
      assertEquals(300, label.width, "the label still fills the width of the host")
    }
  }

  @Test
  fun theAccessibleTreeAndFocusCycleSurviveHostReattachment() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val content: @Composable ConstrainedScope.() -> Unit = {
      Column {
        Button("", {}, style = { accessibleName("first") })
        Button("", {}, style = { accessibleName("second") })
      }
    }
    withComposedPanel(content) { panel ->
      val context = panel.accessibleContext
      context.accessibleName = "settings"
      context.accessibleDescription = "Compose Swing page"
      val accessibleChildren = (0 until context.accessibleChildrenCount).map { context.getAccessibleChild(it) }
      val buttons = panel.descendants.filterIsInstance<JButton>()
      val swingButtons = listOf("first", "second").map { name ->
        JButton().apply { accessibleContext.accessibleName = name }
      }
      val swingPanel = JPanel().apply {
        accessibleContext.accessibleName = "settings"
        accessibleContext.accessibleDescription = "Compose Swing page"
        add(JPanel().apply { swingButtons.forEach(::add) })
      }
      val firstParent = JPanel().apply { isFocusCycleRoot = true }
      val secondParent = JPanel().apply { isFocusCycleRoot = true }
      val swingParent = JPanel().apply { isFocusCycleRoot = true }

      assertEquals(AccessibleRole.PANEL, context.accessibleRole)
      assertEquals("settings", context.accessibleName)
      assertEquals("Compose Swing page", context.accessibleDescription)
      assertEquals(AccessibleRole.PANEL, accessibleChildren.single()?.accessibleContext?.accessibleRole)
      assertEquals(accessibleDescendantRoles(swingPanel), accessibleDescendantRoles(panel))
      assertEquals(accessibleDescendantNames(swingPanel), accessibleDescendantNames(panel))
      assertEquals(setOf("first", "second"), buttons.map { it.accessibleContext.accessibleName }.toSet())
      assertFalse(panel.isFocusCycleRoot)
      assertFalse(panel.isFocusTraversalPolicyProvider)

      firstParent.add(panel)
      swingParent.add(swingPanel)
      assertTrue(buttons.all { it.focusCycleRootAncestor === firstParent })
      assertTrue(buttons.all { it.isFocusable })
      assertTrue(swingButtons.all { it.focusCycleRootAncestor === swingParent && it.isFocusable })
      assertEquals(swingParent.focusTraversalPolicy.javaClass, firstParent.focusTraversalPolicy.javaClass)
      firstParent.remove(panel)
      secondParent.add(panel)

      assertSame(context, panel.accessibleContext)
      assertSame(accessibleChildren[0], context.getAccessibleChild(0))
      assertEquals(accessibleDescendantRoles(swingPanel), accessibleDescendantRoles(panel))
      assertEquals(accessibleDescendantNames(swingPanel), accessibleDescendantNames(panel))
      assertTrue(buttons.all { it.focusCycleRootAncestor === secondParent })
      assertEquals(swingParent.focusTraversalPolicy.javaClass, secondParent.focusTraversalPolicy.javaClass)
    }
  }

  @Test
  fun theHostIsTornDownWithTheDisposableItWasGiven() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val parent = Disposer.newDisposable("host")
    val panel = composeSwingPanel(parent) { }

    assertTrue(panel.awaitsAWindow, "the mount waits for the host to reach a window")

    Disposer.dispose(parent)

    assertFalse(panel.awaitsAWindow, "disposing the parent takes the waiting mount down with it")
  }

  @Test
  fun disposingTwiceTearsDownOnce() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val parent = Disposer.newDisposable("host")
    val panel = composeSwingPanel(parent) { }

    Disposer.dispose(parent)
    Disposer.dispose(parent)

    assertFalse(panel.awaitsAWindow)
  }

  /**
   * A page the Settings dialog has never shown holds its components all the same, which is what settings
   * search walks when it indexes the page and when it spotlights an option on it.
   */
  @Test
  fun anUnshownPageHoldsItsComponents() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = TestConfigurable()
    try {
      assertEquals(listOf("page"), configurable.createComponent().labels)
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  @Test
  fun aDisposedPageHoldsNothing() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = TestConfigurable()
    val page = configurable.createComponent()

    configurable.disposeUIResources()

    assertTrue(page.labels.isEmpty(), "disposing the page takes its composition down with it")
  }

  /** The Settings dialog builds a page again after disposing it, so disposal has to leave it buildable. */
  @Test
  fun aPageCanBeBuiltAgainAfterItWasDisposed() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = TestConfigurable()

    val first = configurable.createComponent()
    configurable.disposeUIResources()

    val second = configurable.createComponent()
    assertEquals(listOf("page"), second.labels, "the rebuilt page composed content of its own")
    assertTrue(first.labels.isEmpty(), "the page it replaced stays disposed")

    configurable.disposeUIResources()
    assertTrue(second.labels.isEmpty())
  }

  @Test
  fun anIntrinsicHostReportsAndKeepsTheIntrinsicSizeOfItsContent(
    @TestDisposable testDisposable: Disposable,
  ) {
    runComposeSwingTest(rootSize = Dimension(400, 120)) {
      val disposable = Disposer.newDisposable(testDisposable, "intrinsic-host")
      try {
        val panel = composeIntrinsicSwingPanel(disposable) {
          Label("bar", SwingModifier.width(96).height(28))
        }
        assertFalse(panel.isOpaque)
        assertEquals(Dimension(0, 0), panel.preferredSize)

        val parent = JPanel(FlowLayout(FlowLayout.LEFT, 0, 0))
        parent.add(panel)
        setContent {
          SwingNode(factory = { parent })
        }
        awaitIdle()

        assertEquals(Dimension(96, 28), panel.preferredSize)
        assertEquals(Dimension(96, 28), panel.size)
        assertEquals(28, (panel as ComposeSwingPanel).getPreferredHeight(40))

        panel.setSize(300, 90)
        panel.doLayout()
        val label = panel.descendants.filterIsInstance<JLabel>().single()
        assertEquals(Dimension(96, 28), panel.preferredSize)
        assertEquals(Dimension(96, 28), label.size)
        assertEquals((90 - 28) / 2, label.y)
      }
      finally {
        Disposer.dispose(disposable)
      }
    }
  }

  @Test
  fun anIntrinsicHostRevalidatesItsParentWhenContentSizeChangesAndSkipsUnchangedPasses(
    @TestDisposable testDisposable: Disposable,
  ) {
    runComposeSwingTest(rootSize = Dimension(500, 120)) {
      val disposable = Disposer.newDisposable(testDisposable, "intrinsic-resize")
      try {
        var text by mutableStateOf("Ok")
        var buttonEnabled by mutableStateOf(true)
        val revalidations = AtomicInteger()
        val parent = object : JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)) {
          override fun revalidate() {
            revalidations.incrementAndGet()
            super.revalidate()
          }
        }
        val panel = composeIntrinsicSwingPanel(disposable) {
          Row {
            Label(text)
            Button("Run", onClick = {}, style = { enabled(buttonEnabled) })
          }
        }
        parent.add(panel)
        setContent {
          SwingNode(factory = { parent })
        }
        awaitIdle()

        val initialSize = panel.preferredSize
        assertTrue(initialSize.width in 1..<300, "expected compact initial width: $initialSize")
        assertEquals(initialSize, panel.size)
        val afterInit = revalidations.get()

        text = "A much longer status text in the bar"
        awaitIdle()

        val grownSize = panel.preferredSize
        assertTrue(grownSize.width > initialSize.width, "expected width growth: $initialSize -> $grownSize")
        assertTrue(grownSize.width < 500, "expected intrinsic width below host width: $grownSize")
        assertEquals(grownSize, panel.size)
        val afterGrow = revalidations.get()
        assertTrue(afterGrow > afterInit, "expected automatic parent revalidation on growth")

        text = "Ok"
        awaitIdle()
        assertEquals(initialSize, panel.preferredSize)
        assertEquals(initialSize, panel.size)

        val settled = revalidations.get()
        awaitIdle()
        assertEquals(settled, revalidations.get(), "idle pass must not revalidate again")

        buttonEnabled = false
        awaitIdle()
        assertEquals(initialSize, panel.preferredSize)
        assertEquals(settled, revalidations.get(), "state change with unchanged size must not revalidate")
      }
      finally {
        Disposer.dispose(disposable)
      }
    }
  }

  @Test
  fun anIntrinsicHostStretchedByItsParentDoesNotLoopRevalidation(
    @TestDisposable testDisposable: Disposable,
  ) {
    runComposeSwingTest(rootSize = Dimension(300, 48)) {
      val disposable = Disposer.newDisposable(testDisposable, "intrinsic-box-layout")
      try {
        val revalidations = AtomicInteger()
        val parent = object : JPanel() {
          override fun revalidate() {
            revalidations.incrementAndGet()
            super.revalidate()
          }
        }.apply {
          layout = BoxLayout(this, BoxLayout.X_AXIS)
        }
        val panel = composeIntrinsicSwingPanel(disposable) {
          Label("status", SwingModifier.width(80).height(20))
        }
        parent.add(panel)
        setContent {
          Box {
            SwingNode(factory = { parent }, modifier = SwingModifier.width(300).height(48))
          }
        }
        awaitIdle()

        assertEquals(Dimension(80, 20), panel.preferredSize)
        assertEquals(Dimension(80, 48), panel.size)
        val label = panel.descendants.filterIsInstance<JLabel>().single()
        assertEquals(14, label.y)

        val settled = revalidations.get()
        awaitIdle()
        assertEquals(settled, revalidations.get())
      }
      finally {
        Disposer.dispose(disposable)
      }
    }
  }

  @Test
  fun anIntrinsicHostRevalidatesWhenValidationDiscoversANewPreferredSize(
    @TestDisposable testDisposable: Disposable,
  ) {
    runComposeSwingTest(rootSize = Dimension(300, 80)) {
      val disposable = Disposer.newDisposable(testDisposable, "intrinsic-border-layout")
      try {
        var width by mutableStateOf(60)
        val revalidations = AtomicInteger()
        // BorderLayout.CENTER sizes its child without reading preferredSize during parent.doLayout().
        val parent = object : JPanel(BorderLayout()) {
          override fun revalidate() {
            revalidations.incrementAndGet()
            super.revalidate()
          }
        }
        val panel = composeIntrinsicSwingPanel(disposable) {
          Label("slot", SwingModifier.width(width).height(22))
        }
        parent.add(panel, BorderLayout.CENTER)
        setContent {
          Box {
            SwingNode(factory = { parent }, modifier = SwingModifier.width(300).height(80))
          }
        }
        awaitIdle()

        assertEquals(Dimension(60, 22), panel.preferredSize)
        val beforeChange = revalidations.get()

        width = 140
        awaitIdle()

        assertEquals(Dimension(140, 22), panel.preferredSize)
        val afterChange = revalidations.get()
        assertTrue(afterChange > beforeChange)

        awaitIdle()
        assertEquals(afterChange, revalidations.get())
      }
      finally {
        Disposer.dispose(disposable)
      }
    }
  }

  @Test
  fun anIntrinsicHostIsTornDownWithTheDisposableItWasGiven() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val parent = Disposer.newDisposable("intrinsic-host")
    val panel = composeIntrinsicSwingPanel(parent) { }

    assertTrue(panel.awaitsAWindow)

    Disposer.dispose(parent)

    assertFalse(panel.awaitsAWindow)
  }

  /** A data provider does not wrap the host, so an IDE layout still finds the [WidthBasedLayout] of the host. */
  @Test
  fun aHostWithADataProviderGivesItsDataAndKeepsWidthBasedLayout() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val parent = Disposer.newDisposable("host")
    try {
      val panel = composeSwingPanel(parent, dataProvider = UiDataProvider { it[KEY] = "value" }) { Label("data") }
      HeadlessDataManager.fallbackToProductionDataManager(parent)

      assertIs<WidthBasedLayout>(panel)
      assertEquals("value", DataManager.getInstance().getDataContext(panel).getData(KEY))
    }
    finally {
      Disposer.dispose(parent)
    }
  }

  private fun withComposedPanel(content: @Composable ConstrainedScope.() -> Unit, assertions: (ComposeSwingPanel) -> Unit) {
    val panel = ComposeSwingPanel()
    val composition = panel.setContentWithOwnRecomposer(content)
    try {
      assertions(panel)
    }
    finally {
      Disposer.dispose(composition)
    }
  }

  private fun accessibleDescendantNames(accessible: Accessible): List<String> =
    accessibleDescendants(accessible).mapNotNull { it.accessibleContext.accessibleName }

  private fun accessibleDescendantRoles(accessible: Accessible): List<AccessibleRole> =
    accessibleDescendants(accessible).map { it.accessibleContext.accessibleRole }

  private fun accessibleDescendants(accessible: Accessible): List<Accessible> {
    val context = accessible.accessibleContext
    return (0 until context.accessibleChildrenCount).flatMap { index ->
      context.getAccessibleChild(index)?.let { listOf(it) + accessibleDescendants(it) } ?: emptyList()
    }
  }


  private companion object {
    val KEY: DataKey<String> = DataKey.create("compose.swing.panel.test")
    const val LONG_TEXT: String =
      "A comment long enough to wrap: it says what the option does, when it applies, and what happens to the " +
      "projects that already use it, so it takes more than one line at a narrow width."
  }
}
