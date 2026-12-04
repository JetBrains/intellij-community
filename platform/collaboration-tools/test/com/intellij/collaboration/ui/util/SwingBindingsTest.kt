// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.util

import com.intellij.collaboration.ui.SimpleHtmlPane
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.platform.util.coroutines.childScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.MutableCollectionComboBoxModel
import com.intellij.ui.components.panels.Wrapper
import com.intellij.util.ui.EmptyIcon
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.event.ActionEvent
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.JToggleButton
import javax.swing.ListModel
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder

@TestApplication
class SwingBindingsTest {
  @Test
  fun `combo box model binding follows the list selection and gives the selections of the user`() =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val model = MutableCollectionComboBoxModel<String>()
      val selection = MutableStateFlow(ListWithSelection.simple(listOf("a", "b"), "b"))
      val picks = mutableListOf<String>()
      val bindingScope = childScope("combo box model binding")
      model.bindIn(bindingScope, selection) { picks += it }
      assertEquals(listOf("a", "b"), model.items)
      assertEquals("b", model.selectedItem)

      selection.value = ListWithSelection.simple(listOf("a", "b"), "a")
      awaitUntil { model.selectedItem == "a" }

      model.selectedItem = "b"
      assertEquals(listOf("b"), picks)
      bindingScope.cancel()
    }

  @Test
  fun `combo box model binding does not give the changes that it applies`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val model = MutableCollectionComboBoxModel<String>()
    val selection = MutableStateFlow(ListWithSelection.simple(listOf("a", "b"), "b"))
    val picks = mutableListOf<String>()
    val bindingScope = childScope("combo box model binding")
    model.bindIn(bindingScope, selection) { picks += it }

    selection.value = ListWithSelection.simple(listOf("c", "d"), "d")
    awaitUntil { model.items == listOf("c", "d") }
    assertEquals("d", model.selectedItem)

    selection.value = ListWithSelection.simple(emptyList(), null)
    awaitUntil { model.items.isEmpty() }
    assertEquals(null, model.selectedItem)
    assertEquals(emptyList<String>(), picks)
    bindingScope.cancel()
  }

  @Test
  fun `combo box model binding keeps the order of the list`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val model = MutableCollectionComboBoxModel<String>()
    val selection = MutableStateFlow(ListWithSelection.simple(listOf("a", "c"), "c"))
    val picks = mutableListOf<String>()
    val bindingScope = childScope("combo box model binding")
    model.bindIn(bindingScope, selection) { picks += it }

    selection.value = ListWithSelection.simple(listOf("a", "b", "c"), "c")
    awaitUntil { model.items == listOf("a", "b", "c") }
    assertEquals("c", model.selectedItem)

    model.selectedItem = "b"
    assertEquals(listOf("b"), picks)
    bindingScope.cancel()
  }

  @Test
  fun `combo box model binding selects no item for an index outside the items`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val model = MutableCollectionComboBoxModel<String>()
    val selection = MutableStateFlow(ListWithSelection.simple(listOf("a", "b"), "b"))
    val bindingScope = childScope("combo box model binding")
    model.bindIn(bindingScope, selection) {}

    selection.value = object : ListWithSelection<String> {
      override val items = listOf("c", "d")
      override val selectedIndex = 2
    }
    awaitUntil { model.items == listOf("c", "d") }
    assertEquals(null, model.selectedItem)

    selection.value = ListWithSelection.simple(listOf("c", "d"), "d")
    awaitUntil { model.selectedItem == "d" }
    bindingScope.cancel()
  }

  @Test
  fun `selected item binding follows the selection in both directions`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val model = DefaultComboBoxModel(arrayOf("a", "b"))
    val selection = MutableStateFlow<String?>("b")
    val bindingScope = childScope("selected item binding")
    model.bindSelectedItemIn(bindingScope, selection) { selection.value = it }
    assertEquals("b", model.selectedItem)

    selection.value = "a"
    awaitUntil { model.selectedItem == "a" }

    model.selectedItem = "b"
    assertEquals("b", selection.value)
    bindingScope.cancel()
  }

  @Test
  fun `visibility binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = false, second = true, current = label::isVisible) { cs, flow ->
      label.bindVisibilityIn(cs, flow)
    }
  }

  @Test
  fun `enabled binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = false, second = true, current = label::isEnabled) { cs, flow ->
      label.bindEnabledIn(cs, flow)
    }
  }

  @Test
  fun `disabled binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = true, second = false, current = { !label.isEnabled }) { cs, flow ->
      label.bindDisabledIn(cs, flow)
    }
  }

  @Test
  fun `border binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = EmptyBorder(1, 1, 1, 1), second = EmptyBorder(2, 2, 2, 2), current = label::getBorder) { cs, flow ->
      label.bindBorderIn(cs, flow)
    }
  }

  @Test
  fun `background binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = Color.RED, second = Color.BLUE, current = label::getBackground) { cs, flow ->
      label.bindBackgroundIn(cs, flow)
    }
  }

  @Test
  fun `tooltip text binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = "a", second = "b", current = label::getToolTipText) { cs, flow ->
      label.bindTooltipTextIn(cs, flow)
    }
  }

  @Test
  fun `text binding of a text component`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val field = JTextField()
    assertBindingFollows(first = "a", second = "b", current = field::getText) { cs, flow ->
      field.bindTextIn(cs, flow)
    }
  }

  @Test
  fun `text binding of a text component reports the edits of the text`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val field = JTextField()
    val texts = MutableStateFlow("a")
    val edits = mutableListOf<String>()
    val bindingScope = childScope("text binding")
    field.bindTextIn(bindingScope, texts) { edits += it }
    assertEquals("a", field.text)

    field.text = "typed"
    assertEquals("typed", edits.last())

    texts.value = "b"
    awaitUntil { field.text == "b" }
    bindingScope.cancel()
  }

  @Test
  fun `text binding of a text component stops reporting the edits when its scope is cancelled`() =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val field = JTextField()
      val edits = mutableListOf<String>()
      val bindingScope = childScope("text binding")
      field.bindTextIn(bindingScope, MutableStateFlow("a")) { edits += it }
      bindingScope.cancel()
      bindingScope.coroutineContext.job.join()
      edits.clear()

      field.text = "typed"
      assertEquals(emptyList<String>(), edits)
    }

  @Test
  fun `replaced text binding of a text component stops reporting the edits`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val field = JTextField()
    val firstEdits = mutableListOf<String>()
    val secondEdits = mutableListOf<String>()
    val bindingScope = childScope("text bindings")
    field.bindTextIn(bindingScope, MutableStateFlow("a")) { firstEdits += it }
    field.bindTextIn(bindingScope, MutableStateFlow("b")) { secondEdits += it }
    awaitUntil { field.text == "b" }
    firstEdits.clear()

    field.text = "typed"
    assertEquals(emptyList<String>(), firstEdits)
    assertEquals("typed", secondEdits.last())
    bindingScope.cancel()
  }

  @Test
  fun `text binding of an editor pane`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val pane = JEditorPane()
    assertBindingFollows(first = "a", second = "b", current = pane::getText) { cs, flow ->
      pane.bindTextIn(cs, flow)
    }
  }

  @Test
  fun `html text binding of an editor pane`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val pane = SimpleHtmlPane()
    assertBindingFollows(first = "a", second = "b", current = { pane.document.getText(0, pane.document.length).trim() }) { cs, flow ->
      pane.bindTextHtmlIn(cs, flow)
    }
  }

  @Test
  fun `text binding of a label`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = "a", second = "b", current = label::getText) { cs, flow ->
      label.bindTextIn(cs, flow)
    }
  }

  @Test
  fun `icon binding of a label`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    assertBindingFollows(first = EmptyIcon.create(1), second = EmptyIcon.create(2), current = label::getIcon) { cs, flow ->
      label.bindIconIn(cs, flow)
    }
  }

  @Test
  fun `text binding of a button`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val button = JButton()
    assertBindingFollows(first = "a", second = "b", current = button::getText) { cs, flow ->
      button.bindTextIn(cs, flow)
    }
  }

  @Test
  fun `text binding of an action`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val action = TestAction()
    assertBindingFollows(first = "a", second = "b", current = { action.getValue(Action.NAME) }) { cs, flow ->
      action.bindTextIn(cs, flow)
    }
  }

  @Test
  fun `enabled binding of an action`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val action = TestAction()
    assertBindingFollows(first = false, second = true, current = action::isEnabled) { cs, flow ->
      action.bindEnabledIn(cs, flow)
    }
  }

  @Test
  fun `text binding of a document follows the text in both directions`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val document = EditorFactory.getInstance().createDocument("")
    val texts = MutableStateFlow("a")
    val bindingScope = childScope("document text binding")
    document.bindTextIn(bindingScope, texts) { texts.value = it }
    assertEquals("a", document.text)

    WriteAction.run<Throwable> { document.setText("typed") }
    assertEquals("typed", texts.value)

    texts.value = "b"
    awaitUntil { document.text == "b" }
    bindingScope.cancel()
  }

  @Test
  fun `content binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val wrapper = Wrapper()
    assertBindingFollows(first = JLabel("a"), second = JLabel("b"), current = wrapper::getTargetComponent) { cs, flow ->
      wrapper.bindContentIn(cs, flow)
    }
  }

  @Test
  fun `content binding creates the content for each value and restores the default content when it stops`() =
    timeoutRunBlocking(context = Dispatchers.EDT) {
      val default = JLabel("default")
      val wrapper = Wrapper(default)
      val values = MutableStateFlow("a")
      val contentScopes = mutableListOf<CoroutineScope>()
      val bindingScope = childScope("content binding")
      wrapper.bindContentIn(bindingScope, values, default) { value ->
        contentScopes += this
        JLabel(value)
      }
      assertEquals("a", wrapper.contentText())

      values.value = "b"
      awaitUntil { wrapper.contentText() == "b" }
      assertFalse(contentScopes.first().isActive)

      bindingScope.cancel()
      awaitUntil { wrapper.targetComponent === default }
    }

  @Test
  fun `child binding replaces its child for each value`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val panel = JPanel().apply {
      add(JLabel("fixed"))
    }
    val values = MutableStateFlow<String?>("a")
    val bindingScope = childScope("child binding")
    panel.bindChildIn(bindingScope, values, index = 0) { value -> value?.let(::JLabel) }
    assertEquals(listOf("a", "fixed"), panel.texts())

    values.value = null
    awaitUntil { panel.texts() == listOf("fixed") }

    values.value = "b"
    awaitUntil { panel.texts() == listOf("b", "fixed") }

    bindingScope.cancel()
    awaitUntil { panel.texts() == listOf("fixed") }
  }

  @Test
  fun `children binding replaces only its own components`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val panel = JPanel().apply {
      add(JLabel("fixed"))
    }
    val texts = MutableStateFlow(listOf("a", "b"))
    val bindingScope = childScope("children binding")
    panel.bindChildrenIn(bindingScope, texts) { values -> values.map(::JLabel) }
    assertEquals(listOf("fixed", "a", "b"), panel.texts())

    texts.value = listOf("c")
    awaitUntil { panel.texts() == listOf("fixed", "c") }

    bindingScope.cancel()
    awaitUntil { panel.texts() == listOf("fixed") }
  }

  @Test
  fun `selected binding with a callback gives only the changes that it does not apply`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val button = JToggleButton()
    val selected = MutableStateFlow(true)
    val changes = mutableListOf<Boolean>()
    val bindingScope = childScope("selected binding")
    button.bindSelectedIn(bindingScope, selected) { changes += it }
    assertTrue(button.isSelected)

    selected.value = false
    awaitUntil { !button.isSelected }
    assertEquals(emptyList<Boolean>(), changes)

    button.isSelected = true
    assertEquals(listOf(true), changes)
    bindingScope.cancel()
  }

  @Test
  fun `list model follows the items`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val items = MutableStateFlow<Iterable<String>>(listOf("a", "b"))
    val bindingScope = childScope("list model binding")
    val model = items.toListModelIn(bindingScope)
    awaitUntil { model.elements() == listOf("a", "b") }

    items.value = listOf("b", "c")
    awaitUntil { model.elements() == listOf("b", "c") }
    bindingScope.cancel()
  }

  @Test
  fun `new binding of a property replaces the active binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    val first = MutableStateFlow("a")
    val second = MutableStateFlow("b")
    val bindingScope = childScope("text bindings")
    label.bindTextIn(bindingScope, first)
    assertEquals("a", label.text)

    label.bindTextIn(bindingScope, second)
    awaitUntil { label.text == "b" }
    first.value = "c"
    repeat(10) { yield() }
    assertEquals("b", label.text)
    bindingScope.cancel()
  }

  @Test
  fun `cleanup of a replaced content binding keeps the content of the new binding`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val default = JLabel("default")
    val wrapper = Wrapper(default)
    val first = MutableStateFlow("a")
    val bindingScope = childScope("content bindings")
    wrapper.bindContentIn(bindingScope, first, default) { JLabel(it) }
    assertEquals("a", wrapper.contentText())

    wrapper.bindContentIn(bindingScope, MutableStateFlow("b"), default) { JLabel(it) }
    awaitUntil { wrapper.contentText() == "b" }
    first.value = "c"
    repeat(10) { yield() }
    assertEquals("b", wrapper.contentText())
    bindingScope.cancel()
  }

  @Test
  fun `binding of a property clears its client property on the EDT when it stops`() = timeoutRunBlocking(context = Dispatchers.EDT) {
    val label = JLabel()
    val writes = label.recordBindingWrites()
    val bindingScope = childScope("text bindings")
    label.bindTextIn(bindingScope, MutableStateFlow("a"))
    label.bindTextIn(bindingScope, MutableStateFlow("b"))
    awaitUntil { label.text == "b" }

    bindingScope.cancel()
    bindingScope.coroutineContext.job.join()
    assertEquals(listOf("set on EDT", "set on EDT", "clear on EDT"), writes)
  }

  /**
   * Checks that the binding that [bind] launches applies [first] before it returns, then follows [second],
   * and stops when its scope is cancelled.
   */
  private suspend fun <T> CoroutineScope.assertBindingFollows(first: T, second: T, current: () -> Any?, bind: (CoroutineScope, StateFlow<T>) -> Unit) {
    val values = MutableStateFlow(first)
    val bindingScope = childScope("binding")
    bind(bindingScope, values)
    assertEquals(first, current(), "The binding did not apply the first value in place")

    values.value = second
    awaitUntil { current() == second }

    bindingScope.cancel()
    bindingScope.coroutineContext.job.join()
    values.value = first
    repeat(10) { yield() }
    assertEquals(second, current(), "The binding applied a value after its scope was cancelled")
  }

  private suspend fun awaitUntil(condition: () -> Boolean) {
    while (!condition()) {
      yield()
    }
  }

  private fun JPanel.texts(): List<String> = components.map { (it as JLabel).text }

  private fun <T> ListModel<T>.elements(): List<T> = (0 until size).map(::getElementAt)

  private fun Wrapper.contentText(): String? = (targetComponent as? JLabel)?.text

  private class TestAction : AbstractAction() {
    override fun actionPerformed(e: ActionEvent) = Unit
  }

  /**
   * Records each write of a client property of a binding: whether the write sets or clears the property, and on which thread.
   */
  private fun JComponent.recordBindingWrites(): List<String> {
    val writes = mutableListOf<String>()
    addPropertyChangeListener { event ->
      if (event.propertyName.orEmpty().startsWith("Collaboration.Binding.")) {
        val write = if (event.newValue == null) "clear" else "set"
        val thread = if (SwingUtilities.isEventDispatchThread()) "EDT" else Thread.currentThread().name
        writes += "$write on $thread"
      }
    }
    return writes
  }
}
