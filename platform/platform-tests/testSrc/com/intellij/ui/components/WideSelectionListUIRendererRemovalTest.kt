// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.components

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import javax.swing.DefaultListModel
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.ListCellRenderer

private const val ITEM_COUNT = 50

@TestApplication
internal class WideSelectionListUIRendererRemovalTest {
  @Test
  fun `a measured list keeps no renderer component in the renderer pane after the current event`(): Unit = timeoutRunBlocking {
    val renderer = NewComponentPerCallRenderer()
    val attachedAfterEvent = CompletableDeferred<Int>()
    val attachedInEvent = withContext(Dispatchers.UI) {
      val list = createDisplayableList(renderer)
      list.preferredSize
      // this event comes after the removal that the measurement scheduled
      EventQueue.invokeLater {
        attachedAfterEvent.complete(renderer.attachedCount())
        list.removeNotify()
      }
      renderer.attachedCount()
    }

    assertThat(attachedInEvent).isEqualTo(ITEM_COUNT)
    assertThat(attachedAfterEvent.await()).isZero()
  }

  @Test
  fun `measurements in one event remove a shared renderer once, after the event`(): Unit = timeoutRunBlocking {
    val renderer = RemovalCountingRenderer()
    val afterEvent = CompletableDeferred<RendererState>()
    val removalsInEvent = withContext(Dispatchers.UI) {
      val list = createDisplayableList(renderer)
      val model = list.model as DefaultListModel<String>
      repeat(3) {
        model.addElement("Added $it")
        list.preferredSize
      }
      EventQueue.invokeLater {
        afterEvent.complete(RendererState(renderer.removals, renderer.parent))
        list.removeNotify()
      }
      renderer.removals
    }
    val state = afterEvent.await()

    assertThat(removalsInEvent).isZero()
    assertThat(state.removals).isEqualTo(1)
    assertThat(state.parent).isNull()
  }

  private fun createDisplayableList(renderer: ListCellRenderer<in String>): JBList<String> {
    val model = DefaultListModel<String>()
    repeat(ITEM_COUNT) { model.addElement("Item $it") }
    val list = JBList(model)
    list.cellRenderer = renderer
    list.addNotify()
    return list
  }
}

private data class RendererState(val removals: Int, val parent: Container?)

/** Returns a new panel on each call, as the renderer of the Docker dashboard does. */
private class NewComponentPerCallRenderer : ListCellRenderer<String> {
  private val created = mutableListOf<Component>()

  override fun getListCellRendererComponent(
    list: JList<out String>,
    value: String,
    index: Int,
    isSelected: Boolean,
    cellHasFocus: Boolean,
  ): Component {
    val component = JPanel(BorderLayout()).apply { add(JLabel(value), BorderLayout.CENTER) }
    created += component
    return component
  }

  fun attachedCount(): Int = created.count { it.parent != null }
}

/** One renderer component with one child, which all items share. */
private class RemovalCountingRenderer : JPanel(BorderLayout()), ListCellRenderer<String> {
  private val label = JLabel()

  var removals: Int = 0
    private set

  init {
    add(label, BorderLayout.CENTER)
  }

  override fun getListCellRendererComponent(
    list: JList<out String>,
    value: String,
    index: Int,
    isSelected: Boolean,
    cellHasFocus: Boolean,
  ): Component {
    label.text = value
    return this
  }

  override fun removeNotify() {
    removals++
    super.removeNotify()
  }
}
