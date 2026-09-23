// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.compose.swing

import androidx.compose.runtime.Composable
import com.intellij.internal.inspector.UiInspectorUtil
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.ClientProperty
import com.intellij.ui.JBColor
import com.intellij.ui.WidthBasedLayout
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.compose.swing.annotations.InternalSwingUiApi
import org.jetbrains.compose.swing.core.SwingRecomposer
import org.jetbrains.compose.swing.foundation.layout.Alignment
import org.jetbrains.compose.swing.foundation.layout.ConstrainedPanel
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasurable
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasureScope
import org.jetbrains.compose.swing.foundation.layout.Measurable
import org.jetbrains.compose.swing.foundation.layout.MeasurePolicy
import org.jetbrains.compose.swing.foundation.layout.MeasureResult
import org.jetbrains.compose.swing.foundation.layout.MeasureScope
import org.jetbrains.compose.swing.foundation.layout.Placeable
import org.jetbrains.compose.swing.foundation.layout.setContent
import java.awt.ComponentOrientation
import java.awt.Dimension
import javax.swing.JComponent
import javax.swing.SwingUtilities

/**
 * Creates a Swing [JComponent] hosting the given Compose [content].
 *
 * The content joins the composition the host's own place in the Swing hierarchy resolves to: an enclosing
 * composition when the host is nested under one, otherwise the one its window shares. Every island in a
 * window then recomposes on that window's single recomposer and frame clock, and the clock is paced to the
 * display the window is on. The content is mounted once the host reaches a window, and a host disposed before
 * that mounts nothing.
 *
 * The composition belongs to [parentDisposable] and to nothing else. It is torn down when that is
 * disposed, and never by the host leaving the Swing hierarchy, so a host that is taken out of one
 * container and put into another - a tool window whose tab is switched away and back - keeps the state it
 * remembered and the effects it had running. A host whose disposable is never disposed keeps its
 * composition for the lifetime of the process.
 *
 * Composable code and effects run on the EDT with no read or write lock held and `ModalityState.any()`
 * semantics. They may read and write Swing and snapshot state freely, and must not touch PSI, VFS,
 * documents or the project model directly: reach the model from a `LaunchedEffect` through `readAction`, a
 * suspending service, or a flow collected into snapshot state.
 *
 * Must be called on the EDT, and [parentDisposable] must be disposed on the EDT.
 *
 * The host is the root of the content's layout, as the root of an androidx Compose window is: each top-level
 * composable is measured under the host's size and placed at its top-start corner, so layout modifiers such as
 * `fillMaxWidth` or `width` apply at the top level. The host implements [WidthBasedLayout], so an IDE layout that
 * asks for the height at a given width gets the content's height at that width.
 *
 * This is the Swing-Compose analogue of the Jewel `JewelComposePanel`.
 *
 * @see org.jetbrains.jewel.bridge.JewelComposePanel
 */
@ApiStatus.Experimental
public fun composeSwingPanel(
  parentDisposable: Disposable,
  dataProvider: UiDataProvider? = null,
  content: @Composable ConstrainedScope.() -> Unit,
): JComponent {
  val panel = ComposeSwingPanel()
  panel.dataProvider = dataProvider
  val handle = panel.setContent(content = content)
  Disposer.register(parentDisposable, Disposable { handle.dispose() })
  return panel
}

/**
 * Creates a Swing [JComponent] that hosts the given Compose [content] at its intrinsic size.
 *
 * Each top-level composable takes its own size instead of stretching to the host bounds. The host reports that size as
 * its preferred size at every width. When validation observes a new preferred size, the host calls [JComponent.revalidate]
 * and [JComponent.repaint]. Compact containers such as toolbars and status bars then resize the host automatically.
 *
 * The host is transparent by default. Lifetime, EDT, and model access rules match [composeSwingPanel].
 */
@ApiStatus.Experimental
public fun composeIntrinsicSwingPanel(
  parentDisposable: Disposable,
  content: @Composable ConstrainedScope.() -> Unit,
): JComponent {
  val panel = ComposeIntrinsicSwingPanel()
  val handle = panel.setContent(content = content)
  Disposer.register(parentDisposable, Disposable { handle.dispose() })
  return panel
}

/**
 * Sets [content] as [setContent] does, on a recomposer of this panel's own, so the content composes on this call and
 * needs no window: a host whose size or components are read before it shows, such as a Settings page that settings
 * search walks, or a popup that reads its size before it opens. Disposing the result ends the content and the
 * recomposer.
 */
@OptIn(InternalSwingUiApi::class)
internal fun ConstrainedPanel.setContentWithOwnRecomposer(content: @Composable ConstrainedScope.() -> Unit): Disposable {
  val recomposer = SwingRecomposer.create(this)
  val composition = try {
    setContent(recomposer.compositionContext, content)
  }
  catch (e: Throwable) {
    recomposer.dispose()
    throw e
  }
  return Disposable {
    composition.dispose()
    recomposer.dispose()
  }
}

@ApiStatus.Internal
public open class ComposeSwingPanel : ConstrainedPanel, WidthBasedLayout, UiDataProvider {
  internal var dataProvider: UiDataProvider? = null

  public constructor() : super()

  /** A host whose top-level composables [measurePolicy] measures and places. */
  internal constructor(measurePolicy: MeasurePolicy) : super(measurePolicy)

  init {
    // The panel paints the panel background, as the JPanel the host replaces did.
    isOpaque = true
    background = JBColor.PanelBackground
    registerCreationStacktrace()
  }

  override fun uiDataSnapshot(sink: DataSink) {
    dataProvider?.let { sink.uiDataSnapshot(it) }
  }

  override fun getPreferredWidth(): Int = maxIntrinsicWidth(Constraints.Infinity)

  override fun getPreferredHeight(width: Int): Int = maxIntrinsicHeight(width)

  private fun registerCreationStacktrace() {
    if (ApplicationManager.getApplication()?.isInternal == true && UiInspectorUtil.isSaveStacktraces()) {
      ClientProperty.put(this, CREATION_STACKTRACE, Throwable())
    }
  }

  @ApiStatus.Internal
  public companion object {
    @JvmStatic
    public val CREATION_STACKTRACE: Key<Throwable> = Key.create("compose.swing.panel.creation.stacktrace")
  }
}

internal class ComposeIntrinsicSwingPanel : ComposeSwingPanel(IntrinsicContentMeasurePolicy(Alignment.CenterStart)) {
  private var lastPreferredSize: Dimension? = null
  private var revalidatingAfterValidate = false

  init {
    isOpaque = false
  }

  override fun getPreferredHeight(width: Int): Int = preferredSize.height

  override fun getMaximumSize(): Dimension {
    if (isMaximumSizeSet) return super.getMaximumSize()
    return Dimension(preferredSize.width, Int.MAX_VALUE)
  }

  override fun getPreferredSize(): Dimension {
    val size = super.getPreferredSize()
    lastPreferredSize = Dimension(size)
    return size
  }

  override fun validateTree() {
    super.validateTree()
    val current = super.getPreferredSize()
    if (current != lastPreferredSize) {
      lastPreferredSize = Dimension(current)
      scheduleParentRevalidation()
    }
  }

  private fun scheduleParentRevalidation() {
    if (revalidatingAfterValidate || parent == null) return
    revalidatingAfterValidate = true
    SwingUtilities.invokeLater {
      revalidatingAfterValidate = false
      if (parent != null) {
        revalidate()
        repaint()
      }
    }
  }
}

/**
 * Measures top-level composables at their own size instead of the host size, and places them by [alignment].
 * Reports the intrinsic size of the content at every width.
 */
internal class IntrinsicContentMeasurePolicy(
  private val alignment: Alignment = Alignment.TopStart,
) : MeasurePolicy {
  override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
    val placeables = measurables.map { it.measure(constraints) }
    val width = (placeables.maxOfOrNull { it.width } ?: 0).coerceIn(constraints.minWidth, constraints.maxWidth)
    val height = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
    return placeAll(placeables, width, height)
  }

  override fun MeasureScope.measureAtAssignedSize(measurables: List<Measurable>, width: Int, height: Int): MeasureResult {
    val placeables = measurables.map { it.measure(Constraints()) }
    return placeAll(placeables, width, height)
  }

  override fun IntrinsicMeasureScope.preferredSize(measurables: List<IntrinsicMeasurable>, assignedWidth: Int?): Dimension {
    val width = measurables.maxOfOrNull { it.maxIntrinsicWidth(Constraints.Infinity) } ?: 0
    return Dimension(width, measurables.maxOfOrNull { it.maxIntrinsicHeight(width) } ?: 0)
  }

  private fun MeasureScope.placeAll(placeables: List<Placeable>, width: Int, height: Int): MeasureResult {
    val hostSize = Dimension(width, height)
    return layout(width, height) {
      val orientation = if (isLeftToRight) ComponentOrientation.LEFT_TO_RIGHT else ComponentOrientation.RIGHT_TO_LEFT
      for (placeable in placeables) {
        val position = alignment.align(Dimension(placeable.width, placeable.height), hostSize, orientation)
        placeable.place(position.x, position.y)
      }
    }
  }
}
