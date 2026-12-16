// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.tree.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.treeStructure.Tree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.junit.jupiter.api.Test
import java.awt.AWTEvent
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Container
import java.awt.Dimension
import java.awt.GraphicsConfiguration
import java.awt.GraphicsDevice
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.geom.AffineTransform
import java.awt.image.ColorModel
import javax.swing.CellRendererPane
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeCellRenderer

private const val ROW_COUNT = 100

@TestApplication
internal class DefaultTreeUIRendererRemovalTest {
  @Test
  fun `rows that share a renderer measure it in a pane of the tree without addNotify or removeNotify`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val renderer = NotifyCountingRenderer()
      val tree = createTree(renderer, Tree())
      tree.addNotify()
      try {
        for (row in 0 until tree.rowCount) {
          tree.getRowBounds(row)
          assertThat(renderer.parent).isNull()
        }
        val pane = renderer.parentWhenMeasured
        assertThat(pane).isInstanceOf(CellRendererPane::class.java)
        assertThat(pane?.parent).isSameAs(tree)
        assertThat(renderer.addNotifies).isZero()
        assertThat(renderer.removeNotifies).isZero()
      }
      finally {
        tree.removeNotify()
      }
    }
  }

  @Test
  fun `a tree that measures its rows while it is added keeps the descendant count of the parent`(): Unit = timeoutRunBlocking {
    val renderer = NotifyCountingRenderer()
    val tree = withContext(Dispatchers.UI) { createTree(renderer, MeasuringTree()) }
    // A tool window shows its tree in a later event, when the renderer is in no pane.
    while (withContext(Dispatchers.UI) { renderer.parent } != null) {
      delay(10)
    }
    withContext(Dispatchers.UI) {
      val parent = StubScreenPanel()
      // A global hierarchy listener makes the next add read the descendant count of the parent.
      val listener = AWTEventListener { }
      Toolkit.getDefaultToolkit().addAWTEventListener(listener, AWTEvent.HIERARCHY_EVENT_MASK)
      try {
        val measurements = renderer.measurements
        parent.add(tree)
        assertThat(renderer.measurements).isGreaterThan(measurements)
        assertThatCode { JPanel().add(parent) }.doesNotThrowAnyException()
      }
      finally {
        Toolkit.getDefaultToolkit().removeAWTEventListener(listener)
      }
    }
  }

  private fun createTree(renderer: TreeCellRenderer, tree: JTree): JTree {
    val root = DefaultMutableTreeNode()
    repeat(ROW_COUNT) { root.add(DefaultMutableTreeNode("Node $it")) }
    tree.model = DefaultTreeModel(root)
    tree.setUI(DefaultTreeUI())
    tree.isRootVisible = false
    tree.rowHeight = 0
    tree.cellRenderer = renderer
    return tree
  }
}

/** One renderer component with one child, which all rows share. */
private class NotifyCountingRenderer : JPanel(BorderLayout()), TreeCellRenderer {
  private val label = JLabel()

  var addNotifies: Int = 0
    private set

  var removeNotifies: Int = 0
    private set

  var measurements: Int = 0
    private set

  var parentWhenMeasured: Container? = null
    private set

  init {
    add(label, BorderLayout.CENTER)
  }

  override fun getTreeCellRendererComponent(
    tree: JTree,
    value: Any?,
    selected: Boolean,
    expanded: Boolean,
    leaf: Boolean,
    row: Int,
    hasFocus: Boolean,
  ): Component {
    label.text = value.toString()
    return this
  }

  override fun getPreferredSize(): Dimension {
    measurements++
    parentWhenMeasured = parent
    return super.getPreferredSize()
  }

  override fun addNotify() {
    addNotifies++
    super.addNotify()
  }

  override fun removeNotify() {
    removeNotifies++
    super.removeNotify()
  }
}

/** Measures its rows in [treeDidChange], as the tree of `TimelinePanel` in the profiler does. */
private class MeasuringTree : Tree() {
  override fun treeDidChange() {
    ui?.getPreferredSize(this)
    super.treeDidChange()
  }
}

/**
 * A panel on a screen that does not exist.
 * An add to it changes the graphics configuration of the added component, also in a headless test.
 */
private class StubScreenPanel : JPanel(BorderLayout()) {
  override fun getGraphicsConfiguration(): GraphicsConfiguration = StubGraphicsConfiguration
}

private object StubGraphicsConfiguration : GraphicsConfiguration() {
  private val device = object : GraphicsDevice() {
    override fun getType(): Int = TYPE_RASTER_SCREEN
    override fun getIDstring(): String = "stub"
    override fun getConfigurations(): Array<GraphicsConfiguration> = arrayOf(StubGraphicsConfiguration)
    override fun getDefaultConfiguration(): GraphicsConfiguration = StubGraphicsConfiguration
  }

  override fun getDevice(): GraphicsDevice = device
  override fun getColorModel(): ColorModel = ColorModel.getRGBdefault()
  override fun getColorModel(transparency: Int): ColorModel = ColorModel.getRGBdefault()
  override fun getDefaultTransform(): AffineTransform = AffineTransform()
  override fun getNormalizingTransform(): AffineTransform = AffineTransform()
  override fun getBounds(): Rectangle = Rectangle(0, 0, 1000, 1000)
}
