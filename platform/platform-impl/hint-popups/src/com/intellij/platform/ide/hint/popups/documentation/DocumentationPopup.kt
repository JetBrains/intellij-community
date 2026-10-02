// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ide.hint.popups.documentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import com.intellij.codeInsight.documentation.definitionFadeStops
import com.intellij.codeInsight.hint.PopupLayoutConstraints
import com.intellij.lang.documentation.ide.ui.DefinitionToggle
import com.intellij.lang.documentation.ide.ui.DocumentationPopupComponentFactory
import com.intellij.lang.documentation.ide.ui.DocumentationPopupModel
import com.intellij.lang.documentation.ide.ui.DocumentationPopupParameters
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.compose.swing.composeSwingPopupContent
import com.intellij.platform.compose.swing.components.ActionLink
import com.intellij.platform.compose.swing.components.ActionToolbar
import com.intellij.platform.compose.swing.components.PageSwitcher
import com.intellij.platform.compose.swing.components.style.actionLinkIcon
import com.intellij.platform.compose.swing.components.style.reservePlaceAutoPopupIcon
import com.intellij.platform.ide.hint.popups.HorizontalSeparator
import com.intellij.platform.ide.hint.popups.WrappingScrollPane
import com.intellij.platform.ide.hint.popups.contentBoundedMinSize
import com.intellij.ui.components.JBHtmlPaneStyleConfiguration
import com.intellij.util.ui.JBFont
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.SwingTextTrimmer
import com.intellij.util.ui.UIUtil
import org.jetbrains.compose.swing.components.Label
import org.jetbrains.compose.swing.components.layout.ScrollState
import org.jetbrains.compose.swing.components.layout.rememberScrollState
import org.jetbrains.compose.swing.components.style.icon
import org.jetbrains.compose.swing.components.style.iconTextGap
import org.jetbrains.compose.swing.foundation.graphics.Brush
import org.jetbrains.compose.swing.foundation.graphics.RectangleShape
import org.jetbrains.compose.swing.foundation.graphics.RoundedCornerShape
import org.jetbrains.compose.swing.foundation.graphics.background
import org.jetbrains.compose.swing.foundation.layout.Box
import org.jetbrains.compose.swing.foundation.layout.Column
import org.jetbrains.compose.swing.foundation.layout.ConstrainedScope
import org.jetbrains.compose.swing.foundation.layout.Constraints
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasurable
import org.jetbrains.compose.swing.foundation.layout.IntrinsicMeasureScope
import org.jetbrains.compose.swing.foundation.layout.LayoutModifierNode
import org.jetbrains.compose.swing.foundation.layout.LayoutModifierNodeElement
import org.jetbrains.compose.swing.foundation.layout.Measurable
import org.jetbrains.compose.swing.foundation.layout.MeasureResult
import org.jetbrains.compose.swing.foundation.layout.MeasureScope
import org.jetbrains.compose.swing.foundation.layout.Placeable
import org.jetbrains.compose.swing.foundation.layout.constrainHeight
import org.jetbrains.compose.swing.foundation.layout.constrainWidth
import org.jetbrains.compose.swing.foundation.layout.fillMaxWidth
import org.jetbrains.compose.swing.foundation.layout.height
import org.jetbrains.compose.swing.foundation.layout.heightIn
import org.jetbrains.compose.swing.foundation.layout.layout
import org.jetbrains.compose.swing.foundation.layout.onPlaced
import org.jetbrains.compose.swing.foundation.layout.padding
import org.jetbrains.compose.swing.foundation.layout.widthIn
import org.jetbrains.compose.swing.modifier.SwingModifier
import org.jetbrains.compose.swing.modifier.appearance.clientProperty
import org.jetbrains.compose.swing.modifier.listener.mouseWheelListener
import org.jetbrains.compose.swing.node.SwingNode
import org.jetbrains.compose.swing.style.background
import org.jetbrains.compose.swing.style.border
import org.jetbrains.compose.swing.style.opaque
import org.jetbrains.compose.swing.style.toolTip
import java.awt.Color
import java.awt.Component
import java.awt.Point
import java.awt.Rectangle
import java.awt.event.MouseWheelListener
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel

@Stable
internal class DocumentationPopupModelImpl(override val parameters: DocumentationPopupParameters) : DocumentationPopupModel {
  override var pageIndex: Int by mutableIntStateOf(0)
  override var pageCount: Int by mutableIntStateOf(0)
  override var background: Color by mutableStateOf(UIUtil.getToolTipBackground())
  override var toolbarVisible: Boolean by mutableStateOf(true)
  override var jointHover: Boolean by mutableStateOf(false)
  override var locationText: @NlsContexts.Label String? by mutableStateOf(null)
  override var locationIcon: Icon? by mutableStateOf(null)
  override var locationVisible: Boolean by mutableStateOf(false)
  override var bottomPadding: Int by mutableIntStateOf(0)
  override var contentRevision: Int by mutableIntStateOf(0)
  override var definitionToggle: DefinitionToggle? by mutableStateOf(null)
  override var onVerticalScroll: ((Int) -> Unit)? by mutableStateOf(null)
  internal var overlayPlacementRevision by mutableIntStateOf(0)

  val editorPane: JComponent get() = parameters.editorPane
  val toolbarActions: ActionGroup get() = parameters.toolbarActions
  val mouseWheelListener: MouseWheelListener get() = parameters.mouseWheelListener
  val editorPanePreferredWidth: () -> Int get() = parameters.editorPanePreferredWidth
  val editorPanePreferredHeight: (width: Int) -> Int get() = parameters.editorPanePreferredHeight

  override fun invalidateOverlayPlacement() {
    overlayPlacementRevision++
  }

  fun selectPage(index: Int) {
    parameters.onPageChange(index)
  }

  fun toolbarCenterY(target: Component): Int? {
    overlayPlacementRevision
    return parameters.definitionToggleCenterY(target)
  }

  fun toggleBounds(): Rectangle? {
    overlayPlacementRevision
    return parameters.definitionToggleBounds()
  }

  fun fadeBounds(): Rectangle? {
    overlayPlacementRevision
    return parameters.definitionFadeBounds()
  }

  fun toggleDefinition() {
    parameters.onDefinitionToggle()
  }
}

internal class DocumentationPopupComponentFactoryImpl : DocumentationPopupComponentFactory {
  override fun createModel(parameters: DocumentationPopupParameters): DocumentationPopupModel = DocumentationPopupModelImpl(parameters)

  override fun createComponent(parentDisposable: Disposable, model: DocumentationPopupModel): JComponent =
    composeSwingPopupContent(parentDisposable, model.parameters.dataProvider) {
      DocumentationPopup(model as DocumentationPopupModelImpl)
    }
}

@Composable
internal fun DocumentationPopup(model: DocumentationPopupModelImpl, modifier: SwingModifier = SwingModifier) {
  val scrollState = rememberScrollState()
  var toolbarBounds by remember { mutableStateOf<Rectangle?>(null) }

  LaunchedEffect(scrollState, model) {
    snapshotFlow { scrollState.y }.collect { model.onVerticalScroll?.invoke(it) }
  }

  Column(modifier.background(model.background, RectangleShape)) {
    if (model.jointHover) {
      HorizontalSeparator()
    }

    if (model.pageCount > 1) {
      PageSwitcher(
        pageIndex = model.pageIndex,
        pageCount = model.pageCount,
        onPageChange = model::selectPage,
        modifier = SwingModifier.padding(
          start = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_SWITCHER_INSET),
          top = JBUI.scale(JBHtmlPaneStyleConfiguration.defaultSpaceBeforeParagraph),
          end = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_SWITCHER_INSET),
        ),
      )
    }

    val hasLocation = model.locationVisible

    Box(SwingModifier.fillMaxWidth().weight(1f), propagateMinConstraints = true) {
      WrappingScrollPane(
        modifier = SwingModifier
          .heightIn(max = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_MAX_HEIGHT))
          .contentBoundedMinSize(minHeight = JBUI.scale(PopupLayoutConstraints.DOCUMENTATION_MIN_HEIGHT))
          .mouseWheelListener(model.mouseWheelListener),
        style = {
          border(JBUI.Borders.empty())
          opaque(false)
        },
        viewportStyle = {
          background(model.background)
          opaque(true)
        },
        state = scrollState,
        viewportBorder = JBUI.Borders.empty(),
        reserveVerticalScrollBar = true,
        propagateSizeChanges = true,
        scrollBarsEndBefore = toolbarBounds.takeIf { model.toolbarVisible },
      ) {
        DefinitionOverlay(model) {
          Column {
            key(model.editorPane) {
              SwingNode(
                factory = { model.editorPane },
                modifier = SwingModifier
                  .fillMaxWidth()
                  .editorPaneSize(model.editorPanePreferredWidth, model.editorPanePreferredHeight),
              )
            }

            if (hasLocation) {
              val toolbarWidth = toolbarBounds?.width?.takeIf { model.toolbarVisible } ?: 0

              Box(SwingModifier.weight(1f))
              LocationLabel(
                model.locationText,
                model.locationIcon,
                SwingModifier
                  .padding(
                    start = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
                    top = JBUI.scale(2 + JBHtmlPaneStyleConfiguration.defaultSpaceBeforeParagraph),
                    end = JBUI.scale(PopupLayoutConstraints.TOOLBAR_MARGIN + PopupLayoutConstraints.ITEM_GAP) + toolbarWidth,
                    bottom = JBUI.scale(PopupLayoutConstraints.POPUP_PADDING),
                  )
                  .fillMaxWidth()
                  .widthIn(max = 0),
              )
            }
            else if (model.bottomPadding > 0) {
              Box(SwingModifier.height(model.bottomPadding))
            }
          }
        }
      }

      if (model.toolbarVisible) {
        Box(
          SwingModifier
            .matchParentSize()
            .layout { measurable, constraints ->
              val toolbar = measurable.measure(Constraints())
              layout(constraints.maxWidth, constraints.maxHeight) {
                val position = toolbarPosition(model, scrollState, hasLocation, constraints.maxWidth, constraints.maxHeight, toolbar)
                toolbar.place(position.x, position.y)
              }
            }
            .background(model.background, RoundedCornerShape(JBUI.scale(PopupLayoutConstraints.TOOLBAR_ARC) / 2f))
            .onPlaced { toolbarBounds = it },
        ) {
          ActionManager.getInstance().ActionToolbar(
            group = model.toolbarActions,
            place = ActionPlaces.JAVADOC_TOOLBAR,
            style = {
              border(JBUI.Borders.empty())
              opaque(false)
              reservePlaceAutoPopupIcon(false)
            },
            updateKey = model.contentRevision,
            iconInset = PopupLayoutConstraints.TOOLBAR_BUTTON_ICON_INSET,
          )
        }
      }
    }
  }
}

@Composable
private fun ConstrainedScope.LocationLabel(
  locationText: @NlsContexts.Label String?,
  icon: Icon?,
  modifier: SwingModifier = SwingModifier,
) {
  val text: @NlsSafe String = locationText.orEmpty()
  val trimmer = remember { SwingTextTrimmer.createCenterTrimmer(0.8f) }
  val font = JBFont.label()
  val lineHeight = remember(font) { JLabel().getFontMetrics(font).height }

  Label(
    text,
    modifier = modifier
      .heightIn(min = lineHeight)
      .clientProperty(SwingTextTrimmer.KEY, trimmer),
    style = {
      icon(icon)
      iconTextGap(JBUI.scale(PopupLayoutConstraints.ITEM_GAP))
      toolTip { text.takeIf { trimmer.isTrimmed } }
    },
  )
}

@Composable
private fun DefinitionOverlay(
  model: DocumentationPopupModelImpl,
  modifier: SwingModifier = SwingModifier,
  content: @Composable () -> Unit,
) {
  val toggle = model.definitionToggle

  Box(modifier, propagateMinConstraints = true) {
    content()

    if (toggle != null) {
      Box(
        SwingModifier
          .matchParentSize()
          .layout { measurable, constraints ->
            val bounds = model.fadeBounds()
            val fade = bounds?.let { measurable.measure(Constraints.fixed(it.width.coerceAtLeast(0), it.height.coerceAtLeast(0))) }
            layout(constraints.maxWidth, constraints.maxHeight) {
              if (bounds != null && fade != null) fade.place(bounds.x, bounds.y)
            }
          }
          .background(Brush.verticalGradient(*definitionFadeStops(model.background).toTypedArray())),
      )
      ActionLink(
        text = toggle.text,
        onClick = { model.toggleDefinition() },
        modifier = SwingModifier
          .matchParentSize()
          .layout { measurable, constraints ->
            val bounds = model.toggleBounds()
            val link = bounds?.let { measurable.measure(Constraints()) }
            layout(constraints.maxWidth, constraints.maxHeight) {
              if (bounds != null && link != null) link.place(bounds.x, bounds.y + (bounds.height - link.height) / 2)
            }
          },
        style = { actionLinkIcon(toggle.icon, atRight = true) },
      )
    }
  }
}

private fun toolbarPosition(
  model: DocumentationPopupModelImpl,
  scrollState: ScrollState,
  hasLocation: Boolean,
  width: Int,
  height: Int,
  toolbar: Placeable,
): Point {
  val margin = JBUI.scale(PopupLayoutConstraints.TOOLBAR_MARGIN)
  val bottomY = (height - toolbar.height - margin).coerceAtLeast(0)
  val y = if (hasLocation) bottomY else toggleRowY(model, scrollState, toolbar.height, bottomY) ?: bottomY
  return Point((width - toolbar.width - margin).coerceAtLeast(0), y)
}

private fun toggleRowY(model: DocumentationPopupModelImpl, scrollState: ScrollState, toolbarHeight: Int, bottomY: Int): Int? {
  val scrollY = Snapshot.withoutReadObservation { scrollState.y }

  return model.toolbarCenterY(model.editorPane)
    ?.let { it - scrollY - toolbarHeight / 2 }
    ?.takeIf { it in 0..bottomY }
}

context(scope: ConstrainedScope)
private fun SwingModifier.editorPaneSize(width: () -> Int, height: (width: Int) -> Int): SwingModifier =
  with(scope) { layout(EditorPaneSizeElement(width, height)) }

private data class EditorPaneSizeElement(
  private val width: () -> Int,
  private val height: (width: Int) -> Int,
) : LayoutModifierNodeElement<EditorPaneSizeNode>() {
  override val name: String get() = "editorPaneSize"

  override val declaredValues: Map<String, Any?> get() = mapOf("width" to width, "height" to height)

  override fun create(): EditorPaneSizeNode = EditorPaneSizeNode(width, height)

  override fun update(node: EditorPaneSizeNode) {
    node.preferredWidth = width
    node.preferredHeight = height
  }
}

private class EditorPaneSizeNode(
  var preferredWidth: () -> Int,
  var preferredHeight: (width: Int) -> Int,
) : LayoutModifierNode() {
  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val width = if (constraints.hasFixedWidth) constraints.minWidth else constraints.constrainWidth(preferredWidth())
    val height = if (constraints.maxHeight == 0) 0 else constraints.constrainHeight(preferredHeight(width))
    val placeable = measurable.measure(Constraints.fixed(width, height))
    return layout(width, height) { placeable.place(0, 0) }
  }

  override fun IntrinsicMeasureScope.minIntrinsicWidth(measurable: IntrinsicMeasurable, height: Int): Int =
    measurable.minIntrinsicWidth(height)

  override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int =
    measurable.minIntrinsicHeight(width)
}
