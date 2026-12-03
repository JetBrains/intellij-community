// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.intention.impl.preview

import com.intellij.codeInsight.CodeInsightBundle
import com.intellij.codeInsight.hint.LineTooltipRenderer
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.contents.DocumentContent
import com.intellij.diff.tools.intentions.CreatedPreviewUI
import com.intellij.diff.tools.intentions.IntentionDiffUtil
import com.intellij.icons.AllIcons
import com.intellij.lang.LangBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.CombinedPopupLayout
import com.intellij.openapi.editor.CombinedPopupPanel
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.elf.Elf
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ui.componentsList.components.ScrollablePanel
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.component1
import com.intellij.openapi.util.component2
import com.intellij.ui.AnimatedIcon
import com.intellij.ui.ExperimentalUI
import com.intellij.ui.HintHint
import com.intellij.ui.JBColor
import com.intellij.ui.ScreenUtil
import com.intellij.ui.SeparatorComponent
import com.intellij.ui.SeparatorOrientation
import com.intellij.ui.WidthBasedLayout
import com.intellij.ui.WindowRoundedCornersManager
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBPanelWithEmptyText
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.panels.BackgroundRoundedPanel
import com.intellij.ui.components.panels.ListLayout
import com.intellij.ui.paint.PaintUtil
import com.intellij.ui.scale.JBUIScale
import com.intellij.ui.scale.ScaleContext
import com.intellij.util.ui.JBEmptyBorder
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.components.BorderLayoutPanel
import com.intellij.util.ui.initOnShow
import com.intellij.util.ui.launchOnShow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Area
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JViewport
import javax.swing.ScrollPaneConstants
import javax.swing.SwingConstants
import javax.swing.SwingUtilities
import kotlin.math.floor
import kotlin.math.min

internal class WrapperPanel(content: JComponent) : JPanel(BorderLayout()), WidthBasedLayout {
  init {
    setBorder(null)
    setContent(content)
  }

  fun setContent(content: JComponent) {
    removeAll()
    add(content, BorderLayout.CENTER)
  }

  private val component: JComponent?
    get() = getComponent(0) as JComponent?

  override fun getPreferredWidth(): Int {
    return WidthBasedLayout.getPreferredWidth(this.component)
  }

  override fun getPreferredHeight(width: Int): Int {
    return WidthBasedLayout.getPreferredHeight(this.component, width)
  }
}

internal class MatchedRoundedCornersPanel(component: JComponent): JPanel(BorderLayout()) {
  init {
    add(component, BorderLayout.CENTER)
    background = EditorColorsManager.getInstance().globalScheme.defaultBackground
  }

  override fun isPaintingOrigin(): Boolean {
    return true
  }

  override fun paintChildren(g: Graphics?) {
    super.paintChildren(g)
    if (g !is Graphics2D) return

    // Only mask the corners when the host popup window actually has rounded corners;
    // otherwise (square popup) masking would cut the corners with the background color.
    val window = SwingUtilities.getWindowAncestor(this)
    if (window == null || WindowRoundedCornersManager.getRoundedCornersParams(window) == null) return

    val ctx = ScaleContext.create(g)

    val width = PaintUtil.alignIntToInt(width, ctx, PaintUtil.RoundingMode.CEIL, null)
    val height = PaintUtil.alignIntToInt(height, ctx, PaintUtil.RoundingMode.CEIL, null)
    val arcValue = 8

    val offset = PaintUtil.alignIntToInt(JBUI.scale(1), ctx, PaintUtil.RoundingMode.CEIL, null)
    val offset2 = offset * 2
    val offsetF = offset.toFloat()

    val widthF = width.toFloat()
    val heightF = height.toFloat()

    val arc = PaintUtil.alignIntToInt(arcValue, ctx, PaintUtil.RoundingMode.CEIL, null)
    val arcSizeF = JBUIScale.scale(arc / 2f)

    g.color = JBColor.namedColor("MainWindow.background", JBColor.PanelBackground)

    g.fillRect(0, 0, width, offset)
    g.fillRect(0, height - offset, width, offset)
    g.fillRect(0, offset, offset, height - offset2)
    g.fillRect(width - offset, offset, offset, height - offset2)

    g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
    g.setRenderingHint(RenderingHints.KEY_ALPHA_INTERPOLATION, RenderingHints.VALUE_ALPHA_INTERPOLATION_QUALITY)

    val contentRect = Rectangle2D.Float(offsetF, offsetF, widthF - offset2, heightF - offset2)
    val cornerMask = Area(contentRect).apply {
      subtract(Area(RoundRectangle2D.Float(
        offsetF, offsetF, widthF - offset2, heightF - offset2, arcSizeF * 2, arcSizeF * 2)))
    }
    g.fill(cornerMask)
  }
}

internal class ModernDiffPreviewPanel(
  private val project: Project,
  private val modernDiff: IntentionPreviewInfo.ModernDiff,
  private val popup: JBPopup,
) : JBPanelWithEmptyText(BorderLayout()), Disposable {

  private class DiffUi(val ui: CreatedPreviewUI, val content1: DocumentContent, val content2: DocumentContent)

  private var job: Job? = null

  private val editorsToRelease = ArrayList<Editor>()

  private val diffUis = ArrayList<DiffUi>()

  /** The first [shownDiffCount] entries of [diffUis] are in the Swing hierarchy. */
  private var shownDiffCount = 0

  private val moreFilesLabel by lazy {
    JBLabel(CodeInsightBundle.message("intention.preview.loading.preview")).apply {
      foreground = JBUI.CurrentTheme.Label.disabledForeground(true)
      horizontalTextPosition = SwingConstants.LEADING
      border = JBUI.Borders.empty(UIUtil.getListCellVPadding() + 5, UIUtil.getListCellHPadding() + 5)
    }
  }

  private val filesPanel by lazy {
    object : ScrollablePanel(ListLayout.vertical(0)) {
      override fun getPreferredScrollableViewportSize(): Dimension {
        val size = preferredSize
        val screen = if (isShowing) ScreenUtil.getScreenRectangle(this) else ScreenUtil.getMainScreenBounds()
        return Dimension(size.width, min(size.height, screen.height * 2 / 3))
      }
    }.apply {
      background = EditorColorsManager.getInstance().globalScheme.defaultBackground
    }
  }

  private val filesScrollPane by lazy {
    JBScrollPane(filesPanel, ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED, ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER).apply {
      val background = EditorColorsManager.getInstance().globalScheme.defaultBackground
      border = JBUI.Borders.empty()
      this.background = background
      viewport.background = background
      // MatchedRoundedCornersPanel paints a corner mask over its children, so a blit must not copy it.
      viewport.scrollMode = JViewport.SIMPLE_SCROLL_MODE
    }
  }

  init {
    Disposer.register(popup, this)

    when {
      modernDiff.diffs.isEmpty() -> emptyText.text = "No preview available"
      modernDiff.diffs.size == 1 -> setupSingleDiffViewer()
      else -> setupMultiDiffViewer()
    }
  }

  private fun createPopupParentMatchedRoundedCornersPanel(panel: JComponent): JPanel {
    return MatchedRoundedCornersPanel(panel)
  }

  private fun createTopCaptionComponent(@NlsSafe highlightingHtml: String?): JPanel {
    val layeredPane = popup.content.rootPane.layeredPane
    val hintHint = HintHint().setAwtTooltip(true).setStatus(HintHint.Status.Info)

    val editorPane = LineTooltipRenderer.createEditorPane(
      if (!highlightingHtml.isNullOrBlank())
        highlightingHtml
      else
        LangBundle.message("modern.diff.dummy.preview.text"),
      hintHint, layeredPane, false
    )

    val scrollPane = LineTooltipRenderer.createScrollPane(editorPane, hintHint)
    val layoutingPanel = LineTooltipRenderer.createLayoutingPanel(hintHint, scrollPane, editorPane, true, false)

    return WrapperPanel(layoutingPanel).apply {
      background = hintHint.textBackground
      isOpaque = true
    }
  }

  private fun configureUiPanel(panel: JPanel, omitTopGap: Boolean = true, omitBottomGap: Boolean = false,): JPanel {
    return panel.apply {
      border = JBUI.Borders.empty(if (omitTopGap) 2 else 3, 5, if (omitBottomGap) 2 else 5, 5)
      background = EditorColorsManager.getInstance().globalScheme.defaultBackground
    }
  }

  private fun createSingleDiffPanel(ui: CreatedPreviewUI): JPanel {
    return if (ui.isFileNameTrivial)
      configureUiPanel(ui.panel, omitTopGap = false, omitBottomGap = false)
    else
      JPanel(ListLayout.vertical(0)).apply {
        add(createCaptionedFilePanel(ui, isLastDiff = true))
      }
  }

  private fun createCaptionedFilePanel(ui: CreatedPreviewUI, isLastDiff: Boolean): JComponent {
    (ui.unifiedEditor as? EditorImpl)?.shouldIgnoreViewportInsets = true
    if (!isLastDiff) {
      (ui.unifiedEditor as? EditorImpl)?.additionalSizeForMeasure = 10
    }

    val label = JBLabel().apply {
      text = ui.fileNameForDisplay
      foreground = JBUI.CurrentTheme.Label.disabledForeground(true)
      icon = ui.fileTypeIcon
      border = JBUI.Borders.empty(UIUtil.getListCellVPadding() + 5, UIUtil.getListCellHPadding() + 5)
    }

    return BorderLayoutPanel().apply {
      add(label, BorderLayout.NORTH)
      add(configureUiPanel(ui.panel, omitBottomGap = !isLastDiff), BorderLayout.SOUTH)
    }
  }

  private fun createFileSeparator(ui: CreatedPreviewUI): JComponent {
    val separatorColor = if (ExperimentalUI.isNewUI())
      ui.unifiedEditor.colorsScheme.getColor(EditorColors.INDENT_GUIDE_COLOR)
    else
      ui.unifiedEditor.colorsScheme.getColor(EditorColors.TEARLINE_COLOR)
    return SeparatorComponent(separatorColor, SeparatorOrientation.HORIZONTAL)
  }

  private fun combineWithTopComponentOrBareContent(top: JPanel?, content: JPanel): JPanel {
    return if (top != null) {
      CombinedPopupPanel(CombinedPopupLayout(top, content)).apply {
        add(top)
        add(content)
      }
    } else content
  }

  private fun createDiffUi(diffInfo: IntentionPreviewInfo.ModernDiff.DiffInfo): DiffUi {
    val contentFactory = DiffContentFactory.getInstance()
    val editorFactory = EditorFactory.getInstance()

    // Create documents for original and modified text
    val originalDocument = editorFactory.createDocument(diffInfo.originalText)
    val modifiedDocument = editorFactory.createDocument(diffInfo.modifiedText)

    // Create diff contents
    val content1 = contentFactory.create(project, originalDocument, diffInfo.fileType)
    val content2 = contentFactory.create(project, modifiedDocument, diffInfo.fileType)

    val markup1 = DocumentMarkupModel.forDocument(content1.document, project, true)
    for ((range, attributesKey) in diffInfo.originalHighlighters) {
      markup1.addRangeHighlighter(attributesKey, range.startOffset, range.endOffset, 0, HighlighterTargetArea.EXACT_RANGE)
    }

    val markup2 = DocumentMarkupModel.forDocument(content2.document, project, true)
    for ((range, attributesKey) in diffInfo.modifiedHighlighters) {
      markup2.addRangeHighlighter(attributesKey, range.startOffset, range.endOffset, 0, HighlighterTargetArea.EXACT_RANGE)
    }

    val fileName = diffInfo.fileName ?: diffInfo.fileType.displayName
    val fileIcon = diffInfo.fileType.icon ?: AllIcons.FileTypes.Any_type
    val ui = IntentionDiffUtil.createPreviewUi(project, this, fileName, fileIcon, modernDiff.currentContextDisplayName)
    editorsToRelease.add(ui.unifiedEditor)
    return DiffUi(ui, content1, content2)
  }

  private fun showContent(content: JComponent) {
    val setupPanel = combineWithTopComponentOrBareContent(
      createTopCaptionComponent(modernDiff.highlightingHtml),
      createPopupParentMatchedRoundedCornersPanel(content)
    )

    add(setupPanel, BorderLayout.CENTER)
    border = JBUI.Borders.empty()

    popup.pack(true, true)
  }

  private fun setupSingleDiffViewer() {
    val diffUi = createDiffUi(modernDiff.diffs.single())
    val ui = diffUi.ui
    job = ui.panel.initOnShow("Apply diff to UI") {
      withContext(Dispatchers.Default) {
        IntentionDiffUtil.applyDiffToUi(project, this@ModernDiffPreviewPanel, diffUi.content1, diffUi.content2, ui)
      }

      popup.pack(true, true)
    }
    showContent(createSingleDiffPanel(ui))
  }

  private fun setupMultiDiffViewer() {
    filesPanel.add(moreFilesLabel)
    showContent(filesScrollPane)

    val viewportChanges = Channel<Unit>(Channel.CONFLATED)
    filesScrollPane.viewport.addChangeListener { viewportChanges.trySend(Unit) }

    job = launchOnShow("Modern diff preview batches") {
      val diffs = modernDiff.diffs
      while (shownDiffCount < diffs.size) {
        if (shownDiffCount > 0 && !isMoreFilesLabelInView()) {
          viewportChanges.receive()
          continue
        }
        val batchSize = if (shownDiffCount == 0) INITIAL_DIFF_BATCH_SIZE else NEXT_DIFF_BATCH_SIZE
        val batchEnd = min(diffs.size, shownDiffCount + batchSize)
        moreFilesLabel.icon = AnimatedIcon.Default.INSTANCE
        prepareDiffUis(batchEnd)
        withContext(Dispatchers.EDT) { showPreparedDiffUis(batchEnd) }
      }
    }
  }

  private suspend fun prepareDiffUis(batchEnd: Int) {
    // Each editor gets its own EDT event, so the queue handles input between two editors.
    while (diffUis.size < batchEnd) {
      val diffInfo = modernDiff.diffs[diffUis.size]
      withContext(Dispatchers.EDT) {
        diffUis.add(createDiffUi(diffInfo))
      }
    }

    // A failed diff keeps its loading icon and does not hide the other files.
    supervisorScope {
      for (diffUi in diffUis.subList(shownDiffCount, batchEnd)) {
        if (!diffUi.ui.panel.isGoodContent) {
          launch(Dispatchers.Default) {
            IntentionDiffUtil.applyDiffToUi(project, this@ModernDiffPreviewPanel, diffUi.content1, diffUi.content2, diffUi.ui)
          }
        }
      }
    }
  }

  private fun showPreparedDiffUis(batchEnd: Int) {
    val wasScrollable = filesPanel.height > filesScrollPane.viewport.height

    // The pin group is one batch, so a new batch never changes the gutter width of a shown editor.
    val gutters = diffUis.subList(shownDiffCount, batchEnd).map { it.ui.unifiedEditor.gutterComponentEx }
    for (gutter in gutters) {
      gutter.pinLayoutsTogetherOnMaximalWidth(gutters)
    }

    for (i in shownDiffCount until batchEnd) {
      val ui = diffUis[i].ui
      if (i != 0) {
        filesPanel.add(createFileSeparator(ui), filesPanel.componentCount - 1)
      }
      filesPanel.add(createCaptionedFilePanel(ui, isLastDiff = i == modernDiff.diffs.lastIndex), filesPanel.componentCount - 1)
    }
    shownDiffCount = batchEnd

    val remaining = modernDiff.diffs.size - shownDiffCount
    if (remaining == 0) {
      moreFilesLabel.isVisible = false
    }
    else {
      moreFilesLabel.icon = null
      moreFilesLabel.text = LangBundle.message("modern.diff.preview.more.files", remaining)
    }

    filesPanel.revalidate()
    filesPanel.repaint()

    // The popup keeps its size when the view is already taller than the viewport.
    if (!wasScrollable) {
      popup.pack(true, true)
    }
    // The next label check needs the new bounds.
    SwingUtilities.getWindowAncestor(this)?.validate()
  }

  private fun isMoreFilesLabelInView(): Boolean {
    return moreFilesLabel.isVisible && filesScrollPane.viewport.viewRect.intersects(moreFilesLabel.bounds)
  }

  override fun dispose() {
    // The cancel comes first: a cancelled job starts no EDT block, so no block gets a released editor.
    job?.cancel()

    val editorFactory = EditorFactory.getInstance()
    for (editor in editorsToRelease) {
      if (!editor.isDisposed) {
        Elf.getElf().runReadAction { editorFactory.releaseEditor(editor) }
      }
    }
    editorsToRelease.clear()
  }
}

private const val INITIAL_DIFF_BATCH_SIZE = 10
private const val NEXT_DIFF_BATCH_SIZE = INITIAL_DIFF_BATCH_SIZE / 2
