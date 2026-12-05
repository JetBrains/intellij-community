// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing

import androidx.compose.runtime.Composable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.options.ex.ConfigurableCardPanel
import com.intellij.openapi.options.ex.SingleConfigurableEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.IdeFocusTraversalPolicy
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.gridLayout.GridLayout
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.swing.components.button.Button
import org.jetbrains.compose.swing.components.text.TextField
import org.jetbrains.compose.swing.components.text.rememberDocumentState
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.node.SwingNode
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.FocusTraversalPolicy
import java.awt.GraphicsEnvironment
import java.awt.Insets
import java.awt.KeyboardFocusManager
import java.awt.event.ActionEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.text.DefaultEditorKit
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
class ComposeSwingSearchableConfigurableTest {

  private class Store {
    var flag: Boolean = false
  }

  private class InaccessiblePanel : JComponent() {
    init {
      add(JButton("inside"))
    }
  }

  private class TestConfigurable(store: Store) : ComposeSwingSearchableConfigurable() {
    val flag = bind(store::flag)

    override fun getId(): String = "test.compose.swing.configurable"
    override fun getDisplayName(): String = "Test"
  }

  private class FocusConfigurable : ComposeSwingSearchableConfigurable() {
    var preferredOverride: JComponent? = null

    fun control(name: String): JButton = descendants(getContent()).filterIsInstance<JButton>().single { it.text == name }

    override fun getId(): String = "test.compose.swing.focus"
    override fun getDisplayName(): String = "Focus test"

    @Composable
    override fun ComposeContent() {
      Column {
        listOf("first", "preferred", "last").forEach { name ->
          Button(name, {})
        }
      }
    }

    override fun getPreferredFocusedComponent(): JComponent? = preferredOverride ?: super.getPreferredFocusedComponent()
  }

  @Test
  fun bindTracksModifiedAppliesAndResets() {
    val store = Store()
    val configurable = TestConfigurable(store)

    assertFalse(configurable.isModified())

    configurable.flag.value = true
    assertTrue(configurable.isModified(), "editing the bound state marks the page modified")

    configurable.apply()
    assertTrue(store.flag, "apply writes the state into the store")
    assertFalse(configurable.isModified())

    store.flag = false
    configurable.reset()
    assertFalse(configurable.flag.value, "reset reloads the state from the store")
    assertFalse(configurable.isModified())
  }

  @Test
  fun preferredFocusDelegatesToPlatformAndCanBeOverridden() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = FocusConfigurable()
    try {
      assertEquals(null, configurable.getPreferredFocusedComponent())
      val page = configurable.createComponent()
      fun assertPlatformPreferredFocus() {
        assertSame(IdeFocusTraversalPolicy.getPreferredFocusedComponent(page), configurable.getPreferredFocusedComponent())
      }

      val first = configurable.control("first")
      val preferred = configurable.control("preferred")
      assertPlatformPreferredFocus()
      first.isVisible = false
      assertPlatformPreferredFocus()
      preferred.isEnabled = false
      assertPlatformPreferredFocus()
      preferred.isEnabled = true
      configurable.preferredOverride = preferred
      assertSame(preferred, configurable.getPreferredFocusedComponent())
      configurable.preferredOverride = null
      configurable.disposeUIResources()
      assertEquals(null, configurable.getPreferredFocusedComponent())
      val recreatedPage = configurable.createComponent()
      assertSame(IdeFocusTraversalPolicy.getPreferredFocusedComponent(recreatedPage), configurable.getPreferredFocusedComponent())
      assertTrue(first !== configurable.control("first"))
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  @Test
  fun preferredFocusRespectsAComposeContainersExplicitPolicy() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = FocusConfigurable()
    try {
      configurable.createComponent()
      val preferred = configurable.control("preferred")
      val container = preferred.parent
      container.focusTraversalPolicy = object : FocusTraversalPolicy() {
        override fun getDefaultComponent(root: Container): Component = preferred
        override fun getFirstComponent(root: Container): Component = preferred
        override fun getLastComponent(root: Container): Component = preferred
        override fun getComponentAfter(root: Container, component: Component): Component = preferred
        override fun getComponentBefore(root: Container, component: Component): Component = preferred
      }
      assertSame(preferred, configurable.getPreferredFocusedComponent())
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  @Test
  fun preferredFocusIncludesSwingComponentsWithoutAnAccessibleContext() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = object : ComposeSwingSearchableConfigurable() {
      override fun getId(): String = "test.compose.swing.inaccessible"
      override fun getDisplayName(): String = "Test"

      @Composable
      override fun ComposeContent() {
        SwingNode(factory = { InaccessiblePanel() })
      }
    }
    try {
      val page = configurable.createComponent()
      val button = descendants(page).filterIsInstance<JButton>().single()
      assertSame(button, configurable.getPreferredFocusedComponent())
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  @Test
  fun anUnpaintedTextFieldHandlesACaretMove() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val swingField = JTextField("abc")
    val configurable = object : ComposeSwingSearchableConfigurable() {
      override fun getId(): String = "test.compose.swing.caret"
      override fun getDisplayName(): String = "Test"

      @Composable
      override fun ComposeContent() {
        TextField(state = rememberDocumentState("abc"))
      }
    }
    try {
      val page = configurable.createComponent()
      val field = descendants(page).filterIsInstance<JTextField>().single()
      swingField.accessibleContext
      swingField.caretPosition = 0
      swingField.actionMap.get(DefaultEditorKit.forwardAction).actionPerformed(ActionEvent(swingField, ActionEvent.ACTION_PERFORMED, ""))
      field.accessibleContext
      field.caretPosition = 0
      field.actionMap.get(DefaultEditorKit.forwardAction).actionPerformed(ActionEvent(field, ActionEvent.ACTION_PERFORMED, ""))
      assertEquals(swingField.caretPosition, field.caretPosition)
      assertTrue(field.caretPosition >= 0)
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  @Test
  fun theEditorForwardsAnExplicitPreferredComponent() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val configurable = FocusConfigurable()
    val dialog = SingleConfigurableEditor(null as Project?, configurable, null, false, DialogWrapper.IdeModalityType.IDE)
    try {
      val preferred = configurable.control("preferred")
      configurable.preferredOverride = preferred
      assertSame(preferred, dialog.preferredFocusedComponent)
    }
    finally {
      Disposer.dispose(dialog.disposable)
    }
  }

  @Test
  fun thePreferredComponentAcceptsFocusInADisplayedWindow() = timeoutRunBlocking(context = Dispatchers.EDT) {
    assumeFalse(GraphicsEnvironment.isHeadless())
    val configurable = FocusConfigurable()
    val dialog = SingleConfigurableEditor(null as Project?, configurable, null, false, DialogWrapper.IdeModalityType.IDE)
    val preferred = configurable.control("preferred")
    configurable.preferredOverride = preferred
    val frame = JFrame()
    try {
      assertSame(preferred, dialog.preferredFocusedComponent)
      frame.contentPane.add(SwingUtilities.getAncestorOfClass(ComposeSwingPanel::class.java, preferred))
      frame.pack()
      frame.isVisible = true
      val focused = withTimeoutOrNull(5.seconds) {
        while (!frame.isActive) {
          delay(10.milliseconds)
        }
        preferred.requestFocusInWindow()
        while (KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner !== preferred) {
          delay(10.milliseconds)
        }
        true
      }
      val manager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
      assertEquals(true, focused, "focus owner: ${manager.focusOwner}; active window: ${manager.activeWindow}; frame: $frame")
    }
    finally {
      frame.dispose()
      Disposer.dispose(dialog.disposable)
    }
  }

  /**
   * The Settings dialog decides what to put around a page from the runtime type of the component the page
   * hands it, and a page hosting a composition is not the type it looks for. What it settles on has to be
   * what a page written with `panel { }` gets, or the page stands differently from every page beside it.
   *
   * The margins have to reach the component the composition mounts rather than the host around it: a form
   * laid out by the platform grid steps a row that starts with a check box out to the left of the content
   * the other rows start at, and it can only do that inside the insets of the component it lays out. Margins
   * on the host leave it nowhere to step and stand the rest of the page a few pixels too far right - which
   * insets on the host cannot tell apart from margins that work, so this asks where they landed.
   *
   * The page mounts nothing until it reaches a window, which a test has no way to give it, so what mounting
   * does - a component arriving in the host - is done here instead.
   */
  @Test
  fun theMarginsOfAPageReachWhatTheCompositionMounts() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val gridPage = object : SearchableConfigurable {
      override fun getId(): String = "test.ui.dsl.configurable"
      override fun getDisplayName(): String = "Test"
      override fun createComponent(): JComponent = panel { row("Name:") { checkBox("On") } }
      override fun isModified(): Boolean = false
      override fun apply() {}
    }
    val plainPage = object : SearchableConfigurable {
      override fun getId(): String = "test.plain.configurable"
      override fun getDisplayName(): String = "Test"
      override fun createComponent(): JComponent = JPanel(BorderLayout())
      override fun isModified(): Boolean = false
      override fun apply() {}
    }

    val configurable = TestConfigurable(Store())
    try {
      val host = configurable.createComponent()
      assertEquals(JBUI.emptyInsets(), host.insets, "the host carries no margins of its own")

      val form = JPanel(GridLayout())
      host.add(form)
      assertEquals(insetsAroundPage(gridPage), form.insets, "a form laid out by the platform grid")

      val plain = JPanel(BorderLayout())
      host.add(plain)
      assertEquals(insetsAroundPage(plainPage), plain.insets, "content laid out by anything else")
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  /**
   * A page refuses a value by throwing from `apply`, which is what keeps the Settings dialog open and puts
   * the message in front of the user. The base collects the bindings; it must not stand between the page
   * and the dialog when the page refuses.
   */
  @Test
  fun aPageThatRefusesAValueSaysSoThroughApply() {
    val configurable = object : ComposeSwingSearchableConfigurable() {
      override fun getId(): String = "test.compose.swing.validation"
      override fun getDisplayName(): String = "Test"
      override fun apply() {
        super.apply()
        throw ConfigurationException("Port must be between 1024 and 65535")
      }
    }

    val refused = assertFailsWith<ConfigurationException> { configurable.apply() }
    assertEquals("Port must be between 1024 and 65535", refused.messageHtml.toString())
  }

  /** What the Settings dialog leaves around the page itself, once it has wrapped and bordered it. */
  private fun insetsAroundPage(configurable: Configurable): Insets {
    try {
      val component = checkNotNull(ConfigurableCardPanel.createConfigurableComponent(configurable))
      val page = generateSequence(component) { (it as? JScrollPane)?.viewport?.view as? JComponent }.last()
      return page.insets
    }
    finally {
      configurable.disposeUIResources()
    }
  }

  private companion object {
    fun descendants(container: Container): List<Component> =
      container.components.flatMap { listOf(it) + ((it as? Container)?.let(::descendants).orEmpty()) }
  }
}
