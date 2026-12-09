// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.ide.ui.UISettings
import com.intellij.openapi.application.impl.InternalUICustomization
import com.intellij.openapi.fileEditor.impl.skeleton.EditorSkeletonNew
import com.intellij.openapi.fileEditor.impl.skeleton.rendering.EditorSkeletonFadeIn
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Splitter
import com.intellij.platform.util.coroutines.childScope
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import org.jdom.Element
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.VisibleForTesting
import java.awt.BorderLayout
import java.awt.Insets
import java.awt.Rectangle
import java.util.Locale
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import javax.swing.border.EmptyBorder

/**
 * The startup skeleton of an editor area. It shows the saved editor layout while the frame waits for the startup restore.
 * The restore then puts the editor windows in its place.
 *
 * Each split of the saved state is a splitter with the orientation and the proportion of the split, made by [createEditorsSplitter].
 * The startup restore takes these splitters, see `UiBuilder`, and replaces each [Leaf] with the editor window of the leaf.
 * A leaf keeps the tabs of its window free and shows an editor skeleton in the place of the selected composite.
 * All skeletons share [fadeIn], and the selected composites of the restore continue it.
 *
 * Any thread can call [writeSavedState]. The other members are EDT only.
 */
internal class EditorsSplittersStartupSkeleton private constructor(
  val root: Node,
  val fadeIn: EditorSkeletonFadeIn,
  private val savedState: Element,
  private val scope: CoroutineScope,
) {
  /**
   * A node of the skeleton for one node of the saved state.
   */
  sealed interface Node {
    val state: EditorSplitterState
    val component: JComponent
  }

  /**
   * A split of the saved state. The restore takes [splitter] and puts the windows of the leaves into it.
   */
  class Split(
    override val state: EditorSplitterState,
    val splitter: Splitter,
    val first: Node,
    val second: Node,
  ) : Node {
    override val component: JComponent
      get() = splitter
  }

  /**
   * An editor window of the saved state. The restore replaces [component] with the editor window.
   */
  class Leaf(
    override val state: EditorSplitterState,
    override val component: StartupSkeletonLeafPanel,
  ) : Node

  /**
   * Starts the frames of each leaf. Call it after [root] is in the editor area.
   */
  @RequiresEdt
  fun start() {
    forEachLeaf(root) { it.component.start() }
  }

  /**
   * Adds a copy of the saved state that the skeleton shows to [target], in the form of `FileEditorManagerImpl.getState`.
   */
  fun writeSavedState(target: Element) {
    for (child in savedState.children) {
      target.addContent(child.clone())
    }
  }

  /**
   * Stops the frames of each leaf, and takes each leaf that the restore did not replace out of the editor area.
   * A split that has no child after that also leaves the editor area.
   */
  @RequiresEdt
  fun dispose() {
    scope.cancel()
    forEachLeaf(root) { detach(it.component) }
    detachEmptySplits(root)
  }

  private fun detachEmptySplits(node: Node) {
    when (node) {
      is Split -> {
        detachEmptySplits(node.first)
        detachEmptySplits(node.second)
        if (node.splitter.firstComponent == null && node.splitter.secondComponent == null) {
          detach(node.splitter)
        }
      }
      is Leaf -> {}
    }
  }

  private fun detach(component: JComponent) {
    val parent = component.parent
    if (parent is Splitter) {
      if (parent.firstComponent === component) {
        parent.firstComponent = null
      } else if (parent.secondComponent === component) {
        parent.secondComponent = null
      }
    } else if (parent != null) {
      parent.remove(component)
      parent.revalidate()
      parent.repaint()
    }
  }

  private fun forEachLeaf(node: Node, action: (Leaf) -> Unit) {
    when (node) {
      is Split -> {
        forEachLeaf(node.first, action)
        forEachLeaf(node.second, action)
      }
      is Leaf -> action(node)
    }
  }

  companion object {
    /**
     * Creates the skeleton of [state], which the editor manager read from [savedState]. The frames start with [start].
     */
    @RequiresEdt
    fun create(
      state: EditorSplitterState,
      savedState: Element,
      project: Project,
      parentScope: CoroutineScope,
    ): EditorsSplittersStartupSkeleton {
      val scope = parentScope.childScope("Editor Startup Skeleton")
      val fadeIn = EditorSkeletonFadeIn(EditorSkeletonPolicy.STARTUP_FADE_IN_MS)

      fun createNode(state: EditorSplitterState): Node {
        val split = state.splitters
        if (split == null) {
          val skeleton = EditorSkeletonNew(scope, project, fadeIn)
          val insets = state.leaf?.compositeInsets?.let { scaleCompositeInsets(it, JBUIScale.scale(1f)) } ?: defaultCompositeInsets()
          return Leaf(state, StartupSkeletonLeafPanel(skeleton, insets))
        }
        val first = createNode(split.firstSplitter)
        val second = createNode(split.secondSplitter)
        val splitter = createEditorsSplitter(split)
        splitter.firstComponent = first.component
        splitter.secondComponent = second.component
        return Split(state, splitter, first, second)
      }

      return EditorsSplittersStartupSkeleton(createNode(state), fadeIn, savedState, scope)
    }
  }
}

/**
 * A leaf of the startup skeleton. It paints the background of the editor tabs in [compositeInsets],
 * and the editor skeleton fills the place of the selected composite.
 */
internal class StartupSkeletonLeafPanel(
  private val skeleton: EditorSkeletonNew,
  compositeInsets: Insets,
) : JPanel(BorderLayout()) {
  init {
    isOpaque = true
    background = JBUI.CurrentTheme.EditorTabs.background()
    border = EmptyBorder(compositeInsets)
    add(skeleton, BorderLayout.CENTER)
    InternalUICustomization.getInstance()?.installEditorBackground(this)
  }

  @RequiresEdt
  fun start() {
    skeleton.start()
  }
}

/**
 * The attribute of a saved leaf with the insets of the selected composite in its editor window.
 * The startup skeleton keeps these insets free, so its blocks stay in place when the window replaces it.
 */
internal const val COMPOSITE_INSETS_ATTRIBUTE: @NonNls String = "composite-insets"

/**
 * Returns the insets of the selected composite in [window] in the form of [COMPOSITE_INSETS_ATTRIBUTE].
 * Returns `null` when the window has no selected composite with a size.
 */
internal fun measureCompositeInsets(window: EditorWindow): String? {
  val windowComponent = window.component
  val composite = window.selectedComposite?.component ?: return null
  if (windowComponent.width <= 0 || windowComponent.height <= 0 || composite.width <= 0 || composite.height <= 0) {
    return null
  }
  if (!SwingUtilities.isDescendingFrom(composite, windowComponent)) {
    return null
  }
  val insets = composite.insets
  val content = Rectangle(
    insets.left,
    insets.top,
    composite.width - insets.left - insets.right,
    composite.height - insets.top - insets.bottom,
  )
  val bounds = SwingUtilities.convertRectangle(composite, content, windowComponent)
  @Suppress("UseDPIAwareInsets")
  val compositeInsets = Insets(
    bounds.y,
    bounds.x,
    windowComponent.height - bounds.y - bounds.height,
    windowComponent.width - bounds.x - bounds.width,
  )
  return formatCompositeInsets(compositeInsets, JBUIScale.scale(1f))
}

/**
 * Formats the [insets] in pixels as the unscaled values of [COMPOSITE_INSETS_ATTRIBUTE] for the user [scale].
 */
@VisibleForTesting
internal fun formatCompositeInsets(insets: Insets, scale: Float): String? {
  val values = intArrayOf(insets.top, insets.left, insets.bottom, insets.right)
  if (values.any { it < 0 } || scale <= 0) {
    return null
  }
  return values.joinToString(",") { String.format(Locale.ROOT, "%.2f", it / scale) }
}

/**
 * Parses the unscaled values of [COMPOSITE_INSETS_ATTRIBUTE], or returns `null` for a malformed [value].
 */
@VisibleForTesting
internal fun parseCompositeInsets(value: String?): FloatArray? {
  val values = value?.split(',')?.map { it.trim().toFloatOrNull() ?: return null } ?: return null
  if (values.size != 4 || values.any { it < 0 || !it.isFinite() }) {
    return null
  }
  return values.toFloatArray()
}

/**
 * Scales the unscaled [values] of [parseCompositeInsets] to pixels for the user [scale].
 */
@VisibleForTesting
internal fun scaleCompositeInsets(values: FloatArray, scale: Float): Insets {
  fun scaled(index: Int): Int = Math.round(values[index] * scale)
  @Suppress("UseDPIAwareInsets")
  val insets = Insets(scaled(0), scaled(1), scaled(2), scaled(3))
  return insets
}

/**
 * The insets of the composite for a leaf that has no measured insets: the height of a tab row on the side of the tabs.
 * Tabs on the left or on the right get no place.
 */
private fun defaultCompositeInsets(): Insets {
  val tabRowHeight = JBUI.scale(editorTabRowHeight())
  val placement = UISettings.getInstance().editorTabPlacement
  @Suppress("UseDPIAwareInsets")
  val insets = if (placement == SwingConstants.TOP) {
    Insets(tabRowHeight, 0, 0, 0)
  } else if (placement == SwingConstants.BOTTOM) {
    Insets(0, 0, tabRowHeight, 0)
  } else {
    Insets(0, 0, 0, 0)
  }
  return insets
}
