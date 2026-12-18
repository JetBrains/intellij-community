// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.markdown.frontend.editor.livepreview

import com.intellij.ide.IdeBundle
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.UISettingsListener
import com.intellij.ide.ui.UISettingsUtils
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.DefaultLanguageHighlighterColors
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.editor.actions.ChangeEditorFontSizeStrategy
import com.intellij.openapi.editor.colors.EditorColorsListener
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.colors.impl.DelegateColorScheme
import com.intellij.openapi.editor.event.BulkAwareDocumentListener
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.SoftWrapChangeListener
import com.intellij.openapi.editor.ex.util.EditorUtil
import com.intellij.openapi.editor.impl.EditorHighlightingPredicate
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.EditorSettingsState
import com.intellij.openapi.editor.impl.SettingsImpl
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.impl.softwrap.CompositeSoftWrapPainter
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType
import com.intellij.openapi.editor.impl.softwrap.SoftWrapPainter
import com.intellij.openapi.editor.markup.RangeHighlighter
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.zoomIndicator.ZoomIndicatorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.openapi.vfs.limits.FileSizeLimit.Companion.getIntellisenseLimit
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.text.CharArrayUtil
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.livepreview.isLivePreviewEnabled
import org.intellij.plugins.markdown.highlighting.MarkdownHighlighterColors
import org.intellij.plugins.markdown.lang.MarkdownFileType
import org.intellij.plugins.markdown.lang.MarkdownTokenTypes
import org.intellij.plugins.markdown.lang.isAirPrompt
import org.intellij.plugins.markdown.lang.psi.impl.MarkdownAlertTitle
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.intellij.plugins.markdown.ui.preview.PreviewLAFThemeStyles
import java.awt.Font
import java.awt.Graphics
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.util.function.IntUnaryOperator
import javax.swing.BorderFactory
import javax.swing.border.Border
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.reflect.KMutableProperty1

/** Live preview shows these keys of a code fence gray and plain. The annotator gives them by key, so the scheme of the editor applies. */
internal val LIVE_PREVIEW_GRAY_FENCE_KEYS: Set<TextAttributesKey> =
  setOf(MarkdownHighlighterColors.CODE_FENCE_MARKER, MarkdownHighlighterColors.CODE_FENCE_LANGUAGE)

/**
 * Shows one editor in the UI font at the `Preview font size` and with soft wraps while live preview is on.
 * Changes the font size without the zoom indicator when live preview turns on or off.
 * While live preview is on, a reset of the font size goes back to the `Preview font size`.
 * Hides line numbers, indent guides, the right margin and the line between the gutter and the text while live preview is on.
 * While live preview is on, hides the gutter icon of an alert title.
 * Adds a padding of two times the font size above the first line while live preview is on, except in a diff.
 * Adds 0.75 font sizes of padding between the gutter markers and the text, except in a diff.
 * The gutter paints the caret row through this padding.
 * A change of the font size updates the paddings.
 * Shows a gray placeholder in an empty document of a main editor while live preview is on. A placeholder of the editor stays.
 * A viewer and a document that is read-only when live preview turns on get no placeholder.
 * Keeps the caret out of the virtual space after the end of a line while live preview is on.
 * Restores the font of the global scheme and the saved settings from before live preview when live preview turns off.
 * A setting without an override before live preview follows the global settings again after live preview.
 * While live preview is on, keeps soft wraps on. Only a document above the IntelliSense size limit keeps its soft-wrap flag.
 * A wrapped line starts at the first non-blank character of its first line, with no soft-wrap sign before it.
 * A wrapped list item line starts under the item text.
 * A wrapped block quote line starts under the quote text.
 * A wrapped code line starts under the code, after the padding of the code fence.
 * While live preview is on, the markers and the language of a code fence are gray and plain, so the header of the block stays quiet.
 * The gray is the color of a line comment.
 * While live preview is on, the text takes a centered column of 55 font sizes, or the full width of a narrower editor.
 * The column is centered in the full editor width, so the gutter is a part of the left margin.
 */
internal class MarkdownLivePreviewEditorAppearance private constructor(
  private val editor: EditorEx,
  private val settings: SettingsImpl,
) : Disposable {
  private val settingsState: EditorSettingsState = settings.getState()

  /** The editor settings before live preview. Null while live preview is off. */
  private var preLivePreviewSettings: List<SavedSetting>? = null

  /** The gutter background flag before live preview. */
  private var preLivePreviewGutterBackground = true

  /**
   * True after live preview has set the attributes of the fence markers and language in the scheme of this editor.
   * The scheme of one editor cannot drop an attribute that it sets, so after live preview it holds the attributes of the global scheme.
   */
  private var fenceAttributesSet = false

  /** The content border before live preview. */
  private var preLivePreviewContentBorder: Border? = null

  /** The gutter border before live preview. */
  private var preLivePreviewGutterBorder: Border? = null

  /** The flag that shows the placeholder in a focused editor, before live preview. Null while the placeholder is not from live preview. */
  private var preLivePreviewShowPlaceholderWhenFocused: Boolean? = null

  /** A setting before live preview. A null [override] means that the setting had no override. */
  private class SavedSetting(
    val property: KMutableProperty1<EditorSettingsState, Boolean>,
    val override: Boolean?,
  )

  private val fontSizeStrategy = object : ChangeEditorFontSizeStrategy {
    override var fontSize: Float
      get() = editor.colorsScheme.editorFontSize2D
      set(value) = (editor as EditorImpl).setFontSize(value, zoomPoint(), false)

    override val defaultFontSize: Float
      get() = previewFontSize()

    override val defaultFontSizeText: String
      get() = IdeBundle.message("action.reset.font.size", defaultFontSize)

    override val overridesChangeFontSizeActions: Boolean = false

    override fun preferredZoomPointRelative(editor: EditorImpl): Point = zoomPoint() ?: Point()
  }

  init {
    val connection = ApplicationManager.getApplication().messageBus.connect(this)
    connection.subscribe(MarkdownSettings.ChangeListener.TOPIC, object : MarkdownSettings.ChangeListener {
      override fun settingsChanged(settings: MarkdownSettings) = onFontSettingsChanged()
    })
    connection.subscribe(UISettingsListener.TOPIC, UISettingsListener { onFontSettingsChanged() })
    connection.subscribe(LafManagerListener.TOPIC, LafManagerListener { onFontSettingsChanged() })
    connection.subscribe(EditorColorsManager.TOPIC, EditorColorsListener { onSchemeChanged() })
    editor.softWrapModel.addSoftWrapChangeListener(object : SoftWrapChangeListener {
      override fun softWrapsChanged() = onSoftWrapsChanged()
      override fun recalculationEnds() = Unit
    })
    editor.scrollPane.viewport.addComponentListener(object : ComponentAdapter() {
      override fun componentResized(e: ComponentEvent) = centerText()
    })
    editor.addPropertyChangeListener({ event ->
      if (event.propertyName == EditorEx.PROP_FONT_SIZE_2D && preLivePreviewSettings != null) {
        applyPaddings()
        centerText()
      }
    }, this)
    installSoftWrapPainter()
  }

  @RequiresEdt
  fun change(isLivePreviewEnabled: Boolean) = if (isLivePreviewEnabled) apply() else restore()

  // The deferred refresh refreshes the editor once for all changed settings.
  private fun apply() = settings.runWithDeferredEditorRefresh {
    if (preLivePreviewSettings == null) {
      preLivePreviewSettings = SAVED_SETTINGS.map { property ->
        SavedSetting(property, if (settingsState.isOverridden(property)) property.get(settingsState) else null)
      }
      preLivePreviewGutterBackground = editor.gutterComponentEx.isPaintBackground
      preLivePreviewContentBorder = editor.contentComponent.border
      preLivePreviewGutterBorder = editor.gutterComponentEx.border
      applyPlaceholder()
    }
    applyFont()
    if (editor is EditorImpl) editor.putUserData(ChangeEditorFontSizeStrategy.KEY, fontSizeStrategy)
    // The gutter padding is a part of the gutter width that centering reads.
    applyPaddings()
    centerText()
    applyFenceAttributes()
    if (editor.editorKind != EditorKind.DIFF) editor.gutterComponentEx.isPaintBackground = false
    (editor as? EditorImpl)?.addHighlightingPredicate(ALERT_GUTTER_ICON_FILTER_KEY, ALERT_GUTTER_ICON_FILTER)
    settings.isLineNumbersShown = false
    settings.isIndentGuidesShown = false
    // The UI font puts the margin column in the middle of the text.
    settings.isRightMarginShown = false
    settings.isVirtualSpace = false
    forceSoftWraps()
    settings.isUseCustomSoftWrapIndent = true
  }

  private fun restore() {
    // A null font name restores the font of the global scheme.
    editor.colorsScheme.editorFontName = null
    editor.putUserData(ChangeEditorFontSizeStrategy.KEY, null)
    // The zoomed global size clears the font size of this editor.
    setFontSizeWithoutZoomIndicator(UISettingsUtils.getInstance().scaledEditorFontSize)
    val savedSettings = preLivePreviewSettings ?: return
    preLivePreviewSettings = null
    setTextColumnMargins(0, 0)
    applyFenceAttributes()
    restorePlaceholder()
    settings.runWithDeferredEditorRefresh {
      for (setting in savedSettings) {
        val override = setting.override
        if (override == null) settingsState.clearOverriding(setting.property) else setting.property.set(settingsState, override)
      }
      editor.gutterComponentEx.isPaintBackground = preLivePreviewGutterBackground
      editor.contentComponent.border = preLivePreviewContentBorder
      editor.gutterComponentEx.border = preLivePreviewGutterBorder
      (editor as? EditorImpl)?.removeHighlightingPredicate(ALERT_GUTTER_ICON_FILTER_KEY)
    }
  }

  override fun dispose() = Unit

  private fun applyPlaceholder() {
    if (editor !is EditorImpl || editor.editorKind != EditorKind.MAIN_EDITOR || editor.placeholder != null) return
    if (editor.isViewer || !editor.document.isWritable) return
    preLivePreviewShowPlaceholderWhenFocused = editor.showPlaceholderWhenFocused
    editor.placeholder = MarkdownBundle.message("markdown.live.preview.empty.placeholder")
    // A new file opens with the focus in the editor.
    editor.showPlaceholderWhenFocused = true
  }

  private fun restorePlaceholder() {
    val showWhenFocused = preLivePreviewShowPlaceholderWhenFocused ?: return
    preLivePreviewShowPlaceholderWhenFocused = null
    editor.setPlaceholder(null)
    editor.setShowPlaceholderWhenFocused(showWhenFocused)
  }

  private fun installSoftWrapPainter() {
    if (!editor.document.isInBulkUpdate) {
      (editor.softWrapModel as? SoftWrapModelImpl)?.setSoftWrapPainter(MarkdownLivePreviewSoftWrapPainter(editor))
      return
    }
    val bulkUpdate = Disposer.newDisposable(this)
    editor.document.addDocumentListener(object : BulkAwareDocumentListener {
      override fun bulkUpdateFinished(document: Document) {
        Disposer.dispose(bulkUpdate)
        installSoftWrapPainter()
      }
    }, bulkUpdate)
  }

  private fun onFontSettingsChanged() {
    val update = Runnable {
      // Null saved settings mean that live preview is off, so the editor keeps the font of the global scheme.
      if (!editor.isDisposed && preLivePreviewSettings != null) applyFont()
    }
    val application = ApplicationManager.getApplication()
    if (application.isDispatchThread) update.run() else application.invokeLater(update, ModalityState.any())
  }

  private fun onSchemeChanged() {
    // The scheme of this editor takes the new global scheme in its own listener, so the update runs after it.
    ApplicationManager.getApplication().invokeLater({
      if (!editor.isDisposed && fenceAttributesSet) applyFenceAttributes()
    }, ModalityState.stateForComponent(editor.component))
  }

  /** Sets the gray plain fence keys while live preview is on, and the fence keys of the global scheme after live preview. */
  private fun applyFenceAttributes() {
    val scheme = editor.colorsScheme
    val global = (scheme as? DelegateColorScheme)?.delegate ?: return
    for (key in LIVE_PREVIEW_GRAY_FENCE_KEYS) {
      val attributes = global.getAttributes(key)?.clone() ?: TextAttributes()
      if (preLivePreviewSettings != null) {
        attributes.foregroundColor = global.getAttributes(DefaultLanguageHighlighterColors.LINE_COMMENT)?.foregroundColor ?: global.defaultForeground
        attributes.fontType = Font.PLAIN
      }
      scheme.setAttributes(key, attributes)
    }
    fenceAttributesSet = true
    // The editor highlighter keeps the attributes of each token until it gets the scheme again.
    editor.highlighter.setColorScheme(scheme)
    editor.contentComponent.repaint()
  }

  private fun onSoftWrapsChanged() {
    // Null saved settings mean that live preview is off, so the editor keeps the soft wraps that the user chose.
    if (preLivePreviewSettings == null || editor.settings.isUseSoftWraps) return
    ApplicationManager.getApplication().invokeLater({
      if (!editor.isDisposed && preLivePreviewSettings != null) forceSoftWraps()
    }, ModalityState.any())
  }

  /** Turns soft wraps on, unless the document is above the IntelliSense size limit. */
  private fun forceSoftWraps() {
    if (!settings.isUseSoftWraps && editor.document.textLength <= getIntellisenseLimit(MarkdownFileType.INSTANCE.defaultExtension)) {
      settings.isUseSoftWraps = true
    }
  }

  private fun applyFont() {
    val scheme = editor.colorsScheme
    val fontName = StartupUiUtil.labelFont.fontName
    val fontNameChanged = scheme.editorFontName != fontName
    if (fontNameChanged) {
      scheme.editorFontName = fontName
    }
    val fontSize = previewFontSize()
    if (scheme.editorFontSize2D != fontSize) {
      setFontSizeWithoutZoomIndicator(fontSize)
    }
  }

  private fun previewFontSize(): Float = UISettingsUtils.getInstance().scaleFontSize(PreviewLAFThemeStyles.defaultFontSize.toFloat())

  private fun setFontSizeWithoutZoomIndicator(fontSize: Float) {
    val suppressed = editor.getUserData(ZoomIndicatorManager.SUPPRESS_ZOOM_INDICATOR)
    editor.putUserData(ZoomIndicatorManager.SUPPRESS_ZOOM_INDICATOR, true)
    try {
      editor.setFontSize(fontSize)
    }
    finally {
      editor.putUserData(ZoomIndicatorManager.SUPPRESS_ZOOM_INDICATOR, suppressed)
    }
  }

  private fun zoomPoint(): Point? = if (GraphicsEnvironment.isHeadless()) null else editor.scrollPane.viewport.mousePosition

  /** Adds padding above the first line and between the gutter markers and the text. */
  private fun applyPaddings() {
    if (editor.editorKind == EditorKind.DIFF) return
    val fontSize = editor.colorsScheme.editorFontSize2D
    val topPadding = (fontSize * TOP_PADDING_HEIGHT_EM).roundToInt()
    val gutterPadding = (fontSize * GUTTER_PADDING_WIDTH_EM).roundToInt()
    val contentBorder = BorderFactory.createEmptyBorder(topPadding, 0, 0, 0)
    val gutterBorder = BorderFactory.createEmptyBorder(0, 0, 0, gutterPadding)
    editor.contentComponent.border = JBUI.Borders.merge(preLivePreviewContentBorder, contentBorder, false)
    editor.gutterComponentEx.border = JBUI.Borders.merge(preLivePreviewGutterBorder, gutterBorder, false)
  }

  /** Gives the same margin to both sides of the text column. The left margin includes the base gutter. */
  private fun centerText() {
    if (editor.isDisposed || preLivePreviewSettings == null) return
    val scrollPane = editor.scrollPane
    val insets = scrollPane.insets
    val viewportInsets = scrollPane.viewportBorder?.getBorderInsets(scrollPane) ?: JBUI.emptyInsets()
    val gutter = editor.gutterComponentEx
    val baseGutterWidth = gutter.preferredSize.width - gutter.extraGutterWidth
    val textWidth = (TEXT_COLUMN_WIDTH_EM * editor.colorsScheme.editorFontSize2D).roundToInt()
    val margin = (scrollPane.width - insets.left - insets.right - viewportInsets.left - viewportInsets.right - textWidth) / 2
    if (margin <= 0 || (editor as? EditorImpl)?.isInDistractionFreeMode == true) {
      setTextColumnMargins(0, 0)
    }
    else {
      setTextColumnMargins(maxOf(0, margin - baseGutterWidth), margin)
    }
  }

  private fun setTextColumnMargins(left: Int, right: Int) {
    editor.gutterComponentEx.setExtraGutterWidth(left)
    (editor.scrollPane as? JBScrollPane)?.extraViewportRightInset = right
  }

  companion object {
    private val KEY = Key.create<MarkdownLivePreviewEditorAppearance>("markdown.live.preview.appearance")

    private const val TOP_PADDING_HEIGHT_EM = 2f
    private const val GUTTER_PADDING_WIDTH_EM = 0.75f
    private const val TEXT_COLUMN_WIDTH_EM = 55

    private val ALERT_GUTTER_ICON_FILTER_KEY = Key.create<EditorHighlightingPredicate>("markdown.live.preview.alert.gutter.icon.filter")
    private val ALERT_GUTTER_ICON_FILTER = EditorHighlightingPredicate { it.gutterIconRenderer == null || !it.isAlertTitle() }

    /** The settings that live preview changes and restores. */
    private val SAVED_SETTINGS: List<KMutableProperty1<EditorSettingsState, Boolean>> = listOf(
      EditorSettingsState::myUseSoftWraps,
      EditorSettingsState::myUseCustomSoftWrapIndent,
      EditorSettingsState::myAreLineNumbersShown,
      EditorSettingsState::myIndentGuidesShown,
      EditorSettingsState::myIsRightMarginShown,
      EditorSettingsState::myIsVirtualSpace,
    )

    /** Returns null for a disposed editor, and for an editor whose settings are not [SettingsImpl]. Air keeps its own look as well. */
    @RequiresEdt
    fun getOrCreate(editor: EditorEx): MarkdownLivePreviewEditorAppearance? {
      if (editor.isDisposed) return null
      val file = FileDocumentManager.getInstance().getFile(editor.document)
      if (file != null && file.isAirPrompt()) return null
      editor.getUserData(KEY)?.let { return it }
      val settings = editor.settings as? SettingsImpl ?: return null
      return MarkdownLivePreviewEditorAppearance(editor, settings).also {
        editor.putUserData(KEY, it)
        EditorUtil.disposeWithEditor(editor, it)
      }
    }
  }
}

private fun RangeHighlighter.isAlertTitle(): Boolean {
  if (!isValid) return false
  val text = document.immutableCharSequence.subSequence(startOffset, endOffset)
  return text.startsWith("[!") && MarkdownAlertTitle.AlertType.fromTitleText(text) != null
}

private class MarkdownLivePreviewSoftWrapPainter(
  private val editor: EditorEx,
  private val delegate: SoftWrapPainter = CompositeSoftWrapPainter(editor),
) : SoftWrapPainter by delegate {
  override fun paint(g: Graphics, drawingType: SoftWrapDrawingType, x: Int, y: Int, lineHeight: Int): Int =
    if (hidesSign(drawingType)) 0 else delegate.paint(g, drawingType, x, y, lineHeight)

  override fun getMinDrawingWidth(drawingType: SoftWrapDrawingType): Int =
    if (hidesSign(drawingType)) 0 else delegate.getMinDrawingWidth(drawingType)

  private fun hidesSign(drawingType: SoftWrapDrawingType): Boolean =
    drawingType == SoftWrapDrawingType.AFTER_SOFT_WRAP && editor.isLivePreviewEnabled()

  /**
   * Returns the x of the text after the list item and block quote markers from the line start.
   * The x of a code line is after the padding of its code fence.
   * Returns -1 while live preview is off, and on a line without markers and padding.
   */
  override fun getIndentOffset(lineStartOffset: Int, offsetToX: IntUnaryOperator): Int {
    if (!editor.isLivePreviewEnabled()) return -1
    val document = editor.document
    val lineEnd = document.getLineEndOffset(document.getLineNumber(lineStartOffset))
    val iterator = editor.highlighter.createIterator(lineStartOffset)
    var markerEnd = -1
    while (!iterator.atEnd() && iterator.start < lineEnd) {
      when (iterator.tokenType) {
        MarkdownTokenTypes.LIST_BULLET, MarkdownTokenTypes.LIST_NUMBER, MarkdownTokenTypes.CHECK_BOX,
        MarkdownTokenTypes.BLOCK_QUOTE -> markerEnd = iterator.end
        MarkdownTokenTypes.WHITE_SPACE -> Unit
        else -> break
      }
      iterator.advance()
    }
    val textStart = CharArrayUtil.shiftForward(document.immutableCharSequence, max(markerEnd, lineStartOffset), " \t")
    if (textStart >= lineEnd) return -1
    val paddings = editor.inlayModel.getInlineElementsInRange(textStart, textStart, MarkdownLivePreviewCodePaddingInlayRenderer::class.java)
    if (markerEnd < 0 && paddings.isEmpty()) return -1
    return offsetToX.applyAsInt(textStart) + paddings.sumOf { it.widthInPixels }
  }
}
