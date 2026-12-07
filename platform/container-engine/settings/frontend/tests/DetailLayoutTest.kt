// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.application.UI
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Splitter
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.dsl.builder.COLUMNS_LARGE
import com.intellij.ui.dsl.builder.COLUMNS_MEDIUM
import com.intellij.ui.dsl.builder.MAX_LINE_LENGTH_WORD_WRAP
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.event.FocusEvent
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JRootPane
import javax.swing.JTextField
import javax.swing.text.JTextComponent

private const val TALL = 2000

@TestApplication
class DetailLayoutTest {
  private class Detail {
    val holder = DetailHolder().apply { border = JBUI.Borders.empty(5, 10) }
    val scrollPane = DetailScrollPane(holder)
    lateinit var name: JComponent
    lateinit var combo: JComponent
    lateinit var editableCombo: ComboBox<String>
    lateinit var cliPath: JComponent
    lateinit var comment: JEditorPane

    val mediumFields: List<JComponent> get() = listOf(name, combo, editableCombo)
    val fields: List<JComponent> get() = mediumFields + cliPath
    val preferredWidth: Int get() = holder.preferredScrollableViewportSize.width

    init {
      val panel = panel {
        row("Name") {
          name = textField().columns(COLUMNS_MEDIUM).shrinkable()
            .applyToComponent { (this as JTextComponent).text = "Podman (podman-machine-default-root)" }.component
        }
        row("Selector") {
          val cell = comboBox(listOf("default", "desktop-linux")).columns(COLUMNS_MEDIUM).shrinkable()
            .comment("A long comment that wraps. ".repeat(20), MAX_LINE_LENGTH_WORD_WRAP)
          comment = cell.comment!!
          combo = cell.component
        }
        row("Context") {
          editableCombo = comboBox(listOf("default", "desktop-linux")).applyToComponent { isEditable = true }.columns(COLUMNS_MEDIUM)
            .shrinkable().component
        }
        row("CLI") {
          cliPath = textField().columns(COLUMNS_LARGE).shrinkable()
            .applyToComponent { (this as JTextComponent).text = "C:/Program Files/Docker/Docker/resources/bin/docker.exe" }.component
        }
      }
      holder.showDetail(panel)
    }

    /** Lays the scroll pane out until the sizes stop changing. */
    fun layOut(width: Int, height: Int = TALL) {
      scrollPane.setSize(width, height)
      var previous = snapshot()
      repeat(10) {
        layoutRecursively(scrollPane)
        val current = snapshot()
        if (current == previous) return
        previous = current
      }
    }

    private fun snapshot(): List<Any> = (fields + comment).map { it.bounds } + holder.preferredSize
  }

  @Test
  fun `fields do not grow above their preferred width in a wide panel`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val detail = Detail()
      detail.layOut(detail.preferredWidth + 400)
      WideResult(
        barVisible = detail.scrollPane.horizontalScrollBar.isVisible,
        rightEdges = listOf(detail.combo, detail.editableCombo).map { it.x + it.width },
        widthsOverPreferred = detail.mediumFields.map { it.width - it.preferredSize.width },
        pathWidth = detail.cliPath.width,
        nameWidth = detail.name.width,
      )
    }
    assertFalse(result.barVisible)
    assertTrue(result.rightEdges.max() - result.rightEdges.min() <= JBUI.scale(3), "right edges of the combo boxes: ${result.rightEdges}")
    assertTrue(result.widthsOverPreferred.all { it <= 0 }, "width over preferred: ${result.widthsOverPreferred}")
    assertTrue(result.pathWidth > result.nameWidth, "path ${result.pathWidth}, name ${result.nameWidth}")
  }

  private class WideResult(
    val barVisible: Boolean,
    val rightEdges: List<Int>,
    val widthsOverPreferred: List<Int>,
    val pathWidth: Int,
    val nameWidth: Int,
  )

  @Test
  fun `fields shrink with the viewport and no horizontal scroll bar shows above the minimum width`(): Unit = timeoutRunBlocking {
    val (wide, narrow, state) = withContext(Dispatchers.UI) {
      val detail = Detail()
      detail.layOut(detail.preferredWidth + 400)
      val wide = detail.fields.map { it.width }
      detail.layOut(detail.holder.minimumSize.width + JBUI.scale(10))
      Triple(
        wide,
        detail.fields.map { it.width },
        listOf(
          if (detail.scrollPane.horizontalScrollBar.isVisible) 1 else 0,
          if (detail.scrollPane.verticalScrollBar.isVisible) 1 else 0,
          detail.holder.width - detail.scrollPane.viewport.width,
          detail.fields.maxOf { it.x + it.width } - detail.scrollPane.viewport.width,
        ),
      )
    }
    assertEquals(0, state[0], "horizontal bar")
    assertEquals(0, state[1], "vertical bar")
    assertEquals(0, state[2], "holder width minus viewport width")
    assertTrue(state[3] <= 0, "the fields end past the viewport by ${state[3]}")
    for (index in wide.indices) {
      assertTrue(narrow[index] < wide[index], "field $index: ${narrow[index]}, wide ${wide[index]}")
    }
  }

  @Test
  fun `a viewport below the minimum width scrolls horizontally`(): Unit = timeoutRunBlocking {
    val (minimumWidth, barVisible, holderWidth) = withContext(Dispatchers.UI) {
      val detail = Detail()
      val minimumWidth = detail.holder.minimumSize.width
      detail.layOut(minimumWidth - 30)
      Triple(minimumWidth, detail.scrollPane.horizontalScrollBar.isVisible, detail.holder.width)
    }
    assertTrue(barVisible)
    assertEquals(minimumWidth, holderWidth)
  }

  @Test
  fun `an editable combo box shrinks to the minimum width at the smallest width without a scroll bar`(): Unit = timeoutRunBlocking {
    val (barVisible, comboWidth, comboPreferredWidth) = withContext(Dispatchers.UI) {
      val detail = Detail()
      detail.layOut(detail.holder.minimumSize.width)
      Triple(detail.scrollPane.horizontalScrollBar.isVisible, detail.editableCombo.width, detail.editableCombo.preferredSize.width)
    }
    val minimum = JBUI.scale(120)
    assertFalse(barVisible)
    assertTrue(comboWidth < comboPreferredWidth, "combo $comboWidth, preferred $comboPreferredWidth")
    assertTrue(comboWidth <= minimum + JBUI.scale(4), "combo $comboWidth, minimum $minimum")
  }

  @Test
  fun `the scroll pane reserves the same width for the vertical scroll bar before and after it shows`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val detail = Detail()
      detail.layOut(detail.preferredWidth + 100)
      val reservedBefore = detail.scrollPane.minimumSize.width - detail.holder.minimumSize.width
      val barBefore = detail.scrollPane.verticalScrollBar.isVisible
      detail.layOut(detail.preferredWidth + 100, JBUI.scale(60))
      val reservedAfter = detail.scrollPane.minimumSize.width - detail.holder.minimumSize.width
      val barAfter = detail.scrollPane.verticalScrollBar.isVisible
      val bar = if (detail.scrollPane.isOverlappingScrollBar) 0 else detail.scrollPane.verticalScrollBar.preferredSize.width
      listOf(reservedBefore, reservedAfter, bar, if (barBefore) 1 else 0, if (barAfter) 1 else 0)
    }
    assertEquals(0, result[3], "the vertical bar must be hidden at first")
    assertEquals(1, result[4], "the vertical bar must show in the short viewport")
    assertEquals(result[2], result[0], "reserved width before the bar shows")
    assertEquals(result[2], result[1], "reserved width after the bar shows")
  }

  @Test
  fun `the right side of the splitter keeps the minimum width of the detail scroll pane`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val detail = Detail()
      val list = JPanel().apply { minimumSize = JBUI.size(100, 10) }
      val splitter = createPageSplitter(list, detail.scrollPane)
      val bar = if (detail.scrollPane.isOverlappingScrollBar) 0 else detail.scrollPane.verticalScrollBar.preferredSize.width
      val borderWidth = detail.scrollPane.border.getBorderInsets(detail.scrollPane).let { it.left + it.right }
      val expected = detail.holder.minimumSize.width + borderWidth + bar
      val actual = detail.scrollPane.minimumSize.width

      splitter.proportion = 0.9f
      splitter.setSize(list.minimumSize.width + splitter.dividerWidth + actual + JBUI.scale(50), 400)
      layoutRecursively(splitter)
      listOf(expected, actual, detail.scrollPane.width, list.width, list.minimumSize.width)
    }
    assertEquals(result[0], result[1], "minimum width of the scroll pane")
    assertTrue(result[2] >= result[1], "right ${result[2]}, minimum ${result[1]}")
    assertTrue(result[3] >= result[4], "left ${result[3]}, minimum ${result[4]}")
  }

  @Test
  fun `a new detail panel with a larger minimum width reaches the page and raises the right side`(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val detail = Detail()
      val list = JPanel().apply { minimumSize = JBUI.size(100, 10) }
      val splitter = createPageSplitter(list, detail.scrollPane)
      splitter.proportion = 0.95f
      val root = JRootPane()
      root.contentPane.layout = BorderLayout()
      root.contentPane.add(splitter)
      root.setSize(JBUI.scale(900), TALL)
      layoutRecursively(root)
      val minimumBefore = detail.scrollPane.minimumSize.width

      val wider = JPanel().apply {
        minimumSize = JBUI.size(500, 10)
        preferredSize = JBUI.size(500, 10)
      }
      detail.holder.showDetail(wider)
      val validateRoot = generateSequence<Component>(detail.holder) { it.parent }.first { it is JComponent && it.isValidateRoot }
      layoutRecursively(root)
      listOf(
        minimumBefore, detail.scrollPane.minimumSize.width, detail.scrollPane.width,
        if (detail.scrollPane.horizontalScrollBar.isVisible) 1 else 0,
        if (validateRoot === root) 1 else 0,
      )
    }
    assertEquals(1, result[4], "a revalidation of the holder must reach the root pane")
    assertTrue(result[1] > result[0], "minimum before ${result[0]}, after ${result[1]}")
    assertTrue(result[2] >= result[1], "right ${result[2]}, minimum ${result[1]}")
    assertEquals(0, result[3], "horizontal bar")
  }

  @Test
  fun `the page uses the detail scroll pane as the right side`(): Unit = timeoutRunBlocking {
    val scope = this
    val second = withContext(Dispatchers.UI) {
      (ContainerEnginesPage(scope).component as Splitter).secondComponent
    }
    assertTrue(second is DetailScrollPane)
  }

  @Test
  fun `a field shows the start of a long text when it has no focus`(): Unit = timeoutRunBlocking {
    val field = withContext(Dispatchers.UI) { JTextField(10).apply { showCutText() } }
    withContext(Dispatchers.UI) { field.text = "C:/Program Files/Docker/Docker/resources/bin/docker.exe" }
    withContext(Dispatchers.UI) { }
    val afterText = withContext(Dispatchers.UI) { field.caretPosition }
    assertEquals(0, afterText)

    val (temporary, permanent) = withContext(Dispatchers.UI) {
      field.caretPosition = field.text.length
      field.fireFocusLost(temporary = true)
      val temporary = field.caretPosition
      field.fireFocusLost(temporary = false)
      temporary to field.caretPosition
    }
    assertEquals("C:/Program Files/Docker/Docker/resources/bin/docker.exe".length, temporary)
    assertEquals(0, permanent)
  }
}

private fun JTextField.fireFocusLost(temporary: Boolean) {
  focusListeners.forEach { it.focusLost(FocusEvent(this, FocusEvent.FOCUS_LOST, temporary)) }
}

private fun layoutRecursively(component: Component) {
  component.doLayout()
  (component as? Container)?.components?.forEach(::layoutRecursively)
}
