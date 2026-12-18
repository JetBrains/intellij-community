// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.ui.preview

import com.intellij.icons.AllIcons
import com.intellij.ide.IdeBundle
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.ide.ui.UISettingsUtils
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys
import com.intellij.openapi.actionSystem.ToggleAction
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.actions.AbstractToggleUseSoftWrapsAction
import com.intellij.openapi.editor.actions.ChangeEditorFontSizeStrategy
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.EditorSettingsExternalizable
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.markup.GutterIconRenderer
import com.intellij.openapi.editor.markup.HighlighterLayer
import com.intellij.openapi.editor.markup.HighlighterTargetArea
import com.intellij.openapi.editor.impl.SoftWrapModelImpl
import com.intellij.openapi.editor.impl.softwrap.SoftWrapDrawingType
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.fileEditor.TextEditorWithPreview.Layout
import com.intellij.openapi.fileEditor.TextEditorWithPreview.MyFileEditorState
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.fileEditor.impl.zoomIndicator.ZoomIndicatorManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.PersistentFSConstants
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.UIUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.plugins.markdown.MarkdownBundle
import org.intellij.plugins.markdown.editor.livepreview.isLivePreviewEnabled
import org.intellij.plugins.markdown.settings.MarkdownPreviewMode
import org.intellij.plugins.markdown.settings.MarkdownPreviewSettings
import org.intellij.plugins.markdown.settings.MarkdownSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Insets
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.math.roundToInt

@TestApplication
class MarkdownEditorWithPreviewLivePreviewTest {
  private val myFixture by codeInsightModuleFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private val panelProvider = StubHtmlPanelProvider()

  /** The parent of the settings restores. The editors close before it is disposed. */
  private lateinit var settingsRestore: Disposable

  @BeforeEach
  fun setUp() {
    val properties = PropertiesComponent.getInstance()
    Disposer.register(disposable) { properties.unsetValue(MarkdownEditorWithPreview.LIVE_PREVIEW_PROPERTY) }
    ExtensionTestUtil.maskExtensions(MarkdownHtmlPanelProvider.EP_NAME, listOf(panelProvider), myFixture.testRootDisposable)
    settingsRestore = Disposer.newDisposable(myFixture.testRootDisposable, "settings restore")
    val settings = MarkdownSettings.getInstance()
    val previousRenderer = settings.previewMode
    Disposer.register(settingsRestore) { settings.update { it.previewMode = previousRenderer } }
    settings.update { it.previewMode = MarkdownPreviewMode.JCEF }
    myFixture.configureByText("test.md", "# Heading\n\ntext\n")
  }

  @Test
  fun testLivePreviewLayoutMarksOnlyTheTextEditor(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      assertFalse(editorWithPreview.editor.isLivePreviewEnabled())

      editorWithPreview.setLivePreviewLayout()
      assertEquals(Layout.SHOW_EDITOR, editorWithPreview.getLayout())
      assertTrue(editorWithPreview.isLivePreviewLayout)
      assertTrue(editorWithPreview.editor.isLivePreviewEnabled())

      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)
      assertFalse(editorWithPreview.isLivePreviewLayout)
      assertFalse(editorWithPreview.editor.isLivePreviewEnabled())

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      assertFalse(editorWithPreview.editor.isLivePreviewEnabled(), "Editor Only must turn live preview off")
    }
  }

  @Test
  fun testNewEditorStartsInTheLastChosenLivePreviewLayout(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.EDITOR }
      createEditor().setLivePreviewLayout()
      assertTrue(createEditor().editor.isLivePreviewEnabled())
    }
  }

  @Test
  fun testEmptyMarkdownOpensInEditorAndPreviewAfterPreviewOnlyWasChosen(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      createEditor().setLayout(Layout.SHOW_PREVIEW)

      myFixture.configureByText("empty.md", "")
      assertEquals(Layout.SHOW_EDITOR_AND_PREVIEW, createEditor().getLayout())

      myFixture.configureByText("filled.md", "# Heading")
      assertEquals(Layout.SHOW_PREVIEW, createEditor().getLayout())
    }
  }

  @Test
  fun testEmptyMarkdownOpensInDefaultLayout(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      PropertiesComponent.getInstance().unsetValue(LAST_USED_LAYOUT_PROPERTY)

      myFixture.configureByText("empty.md", "")
      assertEquals(Layout.SHOW_EDITOR_AND_PREVIEW, createEditor().getLayout())
    }
  }

  @Test
  fun testRestoredLayoutWithPreviewTurnsLivePreviewOff(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLivePreviewLayout()

      editorWithPreview.setState(MyFileEditorState(Layout.SHOW_PREVIEW, null, null, false))

      assertEquals(Layout.SHOW_PREVIEW, editorWithPreview.getLayout())
      assertFalse(editorWithPreview.editor.isLivePreviewEnabled())
    }
  }

  @Test
  fun testLivePreviewLayoutShowsTheTextInTheUiFont(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val editorFont = editorWithPreview.editor.colorsScheme.editorFontName
      val uiFont = StartupUiUtil.labelFont.fontName
      assertFalse(uiFont == editorFont, "The UI font must differ from the editor font")

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(uiFont)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(editorFont)
    }
  }

  @Test
  fun testRestoredLayoutWithPreviewShowsTheEditorFont(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)

      editorWithPreview.setState(MyFileEditorState(Layout.SHOW_PREVIEW, null, null, false))

      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
    }
  }

  @Test
  fun testLivePreviewLayoutShowsTheTextInThePreviewFontSize(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val previewFontSize = changePreviewFontSize()
      val editorWithPreview = createEditor()

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFontSize(UISettingsUtils.getInstance().scaleFontSize(previewFontSize.toFloat()))

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFontSize(UISettingsUtils.getInstance().scaledEditorFontSize)
    }
  }

  @Test
  fun testPreviewFontSizeChangeUpdatesTheLivePreviewFont(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)

      val previewFontSize = changePreviewFontSize()

      editorWithPreview.waitForFontSize(UISettingsUtils.getInstance().scaleFontSize(previewFontSize.toFloat()))
    }
  }

  @Test
  fun testZoomIndicatorShowsOnlyForTheUserFontSizeChangeInLivePreview(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val previewFontSize = UISettingsUtils.getInstance().scaleFontSize(changePreviewFontSize().toFloat())
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor as EditorImpl
      val zoomIndicatorShown = ArrayList<Boolean>()
      editor.addPropertyChangeListener({ event ->
        if (event.propertyName == EditorEx.PROP_FONT_SIZE) {
          zoomIndicatorShown.add(editor.getUserData(ZoomIndicatorManager.SUPPRESS_ZOOM_INDICATOR) != true)
        }
      }, disposable)

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFontSize(previewFontSize)
      editor.getUserData(ChangeEditorFontSizeStrategy.KEY)!!.fontSize = previewFontSize + 2

      val resetAction = ActionManager.getInstance().getAction("EditorResetFontSize")
      val context = SimpleDataContext.getSimpleContext(CommonDataKeys.EDITOR, editor)
      val event = AnActionEvent.createEvent(context, null, ActionPlaces.POPUP, ActionUiKind.NONE, null)
      ActionUtil.updateAction(resetAction, event)
      assertEquals(IdeBundle.message("action.reset.font.size", previewFontSize), event.presentation.text)
      ActionUtil.performAction(resetAction, event)
      assertEquals(previewFontSize, editor.colorsScheme.editorFontSize2D)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFontSize(UISettingsUtils.getInstance().scaledEditorFontSize)
      assertNull(editor.getUserData(ChangeEditorFontSizeStrategy.KEY))
      assertEquals(listOf(false, true, true, false), zoomIndicatorShown)
    }
  }

  @Test
  fun testLivePreviewLayoutTurnsSoftWrapsOn(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      assertFalse(editorWithPreview.editor.settings.isUseSoftWraps, "The unit-test mode turns soft wraps off")

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForSoftWraps(true)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForSoftWraps(false)
    }
  }

  @Test
  fun testLivePreviewLayoutTurnsTheCustomSoftWrapIndentOnAndEditorOnlyRestoresIt(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.editor.settings.isUseCustomSoftWrapIndent = false

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForCustomSoftWrapIndent(true)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForCustomSoftWrapIndent(false)
    }
  }

  @Test
  fun testSoftWrapToggleDoesNotTurnSoftWrapsOffInLivePreview(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForSoftWraps(true)

      // View | Active Editor | Soft-Wrap calls this for the active editor.
      AbstractToggleUseSoftWrapsAction.toggleSoftWraps(editorWithPreview.editor, null, false)
      editorWithPreview.waitForSoftWraps(true)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForSoftWraps(false)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertFalse(editorWithPreview.editor.settings.isUseSoftWraps, "Editor Only must not force soft wraps")
    }
  }

  @Test
  fun testEditorOnlyLayoutKeepsSoftWrapsThatWereOn(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.editor.settings.isUseSoftWraps = true

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)

      assertTrue(editorWithPreview.editor.settings.isUseSoftWraps, "Editor Only must keep the soft wraps from before live preview")
    }
  }

  @Test
  fun testEditorOnlyLayoutRestoresTheSoftWrapSign(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val softWrapModel = editorWithPreview.editor.softWrapModel as SoftWrapModelImpl
      val signWidth = softWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP)
      assertTrue(signWidth > 0, "The test needs a soft-wrap sign")

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      assertEquals(0, softWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP))

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
      assertEquals(signWidth, softWrapModel.getMinDrawingWidthInPixels(SoftWrapDrawingType.AFTER_SOFT_WRAP))
    }
  }

  @Test
  fun testLivePreviewLayoutKeepsSoftWrapsOffAboveTheIntellisenseLimit(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val originalLimit = FileSizeLimit.getDefaultIntellisenseLimit()
      Disposer.register(disposable) { PersistentFSConstants.setMaxIntellisenseFileSize(originalLimit) }
      PersistentFSConstants.setMaxIntellisenseFileSize(editorWithPreview.editor.document.textLength - 1)

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)

      assertFalse(editorWithPreview.editor.settings.isUseSoftWraps, "A document above the IntelliSense limit must stay unwrapped")

      AbstractToggleUseSoftWrapsAction.toggleSoftWraps(editorWithPreview.editor, null, true)
      AbstractToggleUseSoftWrapsAction.toggleSoftWraps(editorWithPreview.editor, null, false)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      assertFalse(editorWithPreview.editor.settings.isUseSoftWraps, "The soft-wrap toggle must work above the IntelliSense limit")
    }
  }

  @Test
  fun testLivePreviewLayoutHidesAndRestoresTheGutterLine(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val gutter = (editorWithPreview.editor as EditorEx).gutterComponentEx

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      assertFalse(gutter.isPaintBackground, "Live preview must hide the gutter line")

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
      assertTrue(gutter.isPaintBackground, "Editor Only must restore the gutter line")
    }
  }

  @Test
  fun testLivePreviewLayoutAddsAndRemovesThePaddings(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val contentComponent = editorWithPreview.editor.contentComponent
      val gutter = (editorWithPreview.editor as EditorEx).gutterComponentEx
      val originalBorder = JBUI.Borders.emptyRight(3)
      gutter.border = originalBorder
      val originalPadding = gutter.insets.right

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      assertEquals(Insets(editorWithPreview.topPadding(), 0, 0, 0), contentComponent.insets, "Live preview must add the top padding")
      assertEquals(originalPadding + editorWithPreview.gutterPadding(), gutter.insets.right, "Live preview must add the gutter padding")

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
      assertEquals(Insets(0, 0, 0, 0), contentComponent.insets, "Editor Only must remove the top padding")
      assertSame(originalBorder, gutter.border, "Editor Only must restore the gutter border")
    }
  }

  @Test
  fun testLivePreviewLayoutAddsAndRemovesThePlaceholder(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.configureByText("empty.md", "")
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor as EditorImpl

      for (showWhenFocused in listOf(false, true)) {
        editor.showPlaceholderWhenFocused = showWhenFocused

        editorWithPreview.setLivePreviewLayout()
        editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
        assertEquals(MarkdownBundle.message("markdown.live.preview.empty.placeholder"), editor.placeholder?.toString(),
                     "Live preview must set the placeholder")
        assertTrue(editor.showPlaceholderWhenFocused, "Live preview must show the placeholder in a focused editor")

        editorWithPreview.setLayout(Layout.SHOW_EDITOR)
        editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
        assertNull(editor.placeholder, "Editor Only must remove the placeholder")
        assertEquals(showWhenFocused, editor.showPlaceholderWhenFocused, "Editor Only must restore the focus flag of the placeholder")
      }
    }
  }

  @Test
  fun testLivePreviewLayoutSetsNoPlaceholderInAReadOnlyDocument(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.configureByText("empty.md", "")
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor as EditorImpl
      editor.document.setReadOnly(true)
      try {
        editorWithPreview.setLivePreviewLayout()
        editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
        assertNull(editor.placeholder, "Live preview must set no placeholder in a read-only document")
      }
      finally {
        editor.document.setReadOnly(false)
      }
    }
  }

  @Test
  fun testPreviewFontSizeChangeUpdatesThePaddings(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      val oldPadding = editorWithPreview.editor.contentComponent.insets.top
      val gutter = (editorWithPreview.editor as EditorEx).gutterComponentEx
      val oldGutterPadding = gutter.insets.right

      val previewFontSize = changePreviewFontSize()
      editorWithPreview.waitForFontSize(UISettingsUtils.getInstance().scaleFontSize(previewFontSize.toFloat()))

      val newPadding = editorWithPreview.editor.contentComponent.insets.top
      assertEquals(editorWithPreview.topPadding(), newPadding, "A font size change must update the top padding")
      assertTrue(newPadding > oldPadding, "A larger font size must make the top padding larger")
      val newGutterPadding = gutter.insets.right
      assertEquals(editorWithPreview.gutterPadding(), newGutterPadding, "A font size change must update the gutter padding")
      assertTrue(newGutterPadding > oldGutterPadding, "A larger font size must make the gutter padding larger")
    }
  }

  @Test
  fun testLivePreviewLayoutCentersTheTextColumn(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor as EditorEx
      val gutter = editor.gutterComponentEx

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      val textWidth = (55 * editor.colorsScheme.editorFontSize2D).roundToInt()

      editor.layOutScrollPane(textWidth / 2)
      assertEquals(0, gutter.extraGutterWidth, "A narrow editor must show the text across its full width")
      assertEquals(0, editor.extraViewportRightInset(), "A narrow editor must show the text across its full width")

      editor.layOutScrollPane(textWidth + 400)
      val right = editor.extraViewportRightInset()
      assertTrue(right > 0, "A wide editor must reserve the width on the right of the text column")
      assertEquals(right, gutter.preferredSize.width, "The gutter must be as wide as the right margin")
      val visibleWidth = editor.scrollingModel.visibleArea.width
      assertTrue(visibleWidth - textWidth in 0..1, "The visible area must be 55 font sizes wide ($visibleWidth and $textWidth)")

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(EditorColorsManager.getInstance().globalScheme.editorFontName)
      assertEquals(0, gutter.extraGutterWidth, "Editor Only must remove the extra gutter width")
      assertEquals(0, editor.extraViewportRightInset(), "Editor Only must remove the extra viewport inset")
    }
  }

  @Test
  fun testLivePreviewLayoutHidesAndRestoresGuides(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor
      val editorFont = editor.colorsScheme.editorFontName
      val otherEditor = createEditor().editor
      otherEditor.settings.isLineNumbersShown = true
      otherEditor.settings.isIndentGuidesShown = true
      otherEditor.settings.isRightMarginShown = true
      otherEditor.settings.isVirtualSpace = true

      for (lineNumbersShown in listOf(true, false)) {
        editor.settings.isLineNumbersShown = lineNumbersShown
        editor.settings.isIndentGuidesShown = !lineNumbersShown
        editor.settings.isRightMarginShown = lineNumbersShown
        editor.settings.isVirtualSpace = lineNumbersShown
        repeat(2) {
          editorWithPreview.setLivePreviewLayout()
          editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)

          assertFalse(editor.settings.isLineNumbersShown)
          assertFalse(editor.settings.isIndentGuidesShown)
          assertFalse(editor.settings.isRightMarginShown)
          assertFalse(editor.settings.isVirtualSpace)
          assertTrue(otherEditor.settings.isLineNumbersShown)
          assertTrue(otherEditor.settings.isIndentGuidesShown)
          assertTrue(otherEditor.settings.isRightMarginShown)
          assertTrue(otherEditor.settings.isVirtualSpace)

          editorWithPreview.setLayout(Layout.SHOW_EDITOR)
          editorWithPreview.waitForFont(editorFont)

          assertEquals(lineNumbersShown, editor.settings.isLineNumbersShown)
          assertEquals(!lineNumbersShown, editor.settings.isIndentGuidesShown)
          assertEquals(lineNumbersShown, editor.settings.isRightMarginShown)
          assertEquals(lineNumbersShown, editor.settings.isVirtualSpace)
        }
      }
    }
  }

  @Test
  fun testLivePreviewHidesOnlyTheAlertGutterIcon() {
    myFixture.configureByText("alert.md", "> [!NOTE]\n> Content\n")
    myFixture.doHighlighting()
    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        DocumentMarkupModel.forDocument(myFixture.editor.document, myFixture.project, true)
          .addRangeHighlighter(0, 0, HighlighterLayer.ADDITIONAL_SYNTAX, null, HighlighterTargetArea.LINES_IN_RANGE)
          .gutterIconRenderer = OtherGutterIcon
        val editorWithPreview = createEditor()
        val allIcons = setOf(AllIcons.General.BalloonInformation, OtherGutterIcon.icon)
        assertEquals(allIcons, editorWithPreview.gutterIcons())

        editorWithPreview.setLivePreviewLayout()
        waitFor({ "The gutter shows ${editorWithPreview.gutterIcons()} in live preview" }) {
          editorWithPreview.gutterIcons() == setOf(OtherGutterIcon.icon)
        }

        editorWithPreview.setLayout(Layout.SHOW_EDITOR)
        waitFor({ "The gutter shows ${editorWithPreview.gutterIcons()} after live preview" }) {
          editorWithPreview.gutterIcons() == allIcons
        }
      }
    }
  }

  @Test
  fun testSettingsWithoutOverrideFollowTheGlobalSettingsAfterLivePreview(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val globalSettings = EditorSettingsExternalizable.getInstance()
      val lineNumbersShown = globalSettings.isLineNumbersShown
      val virtualSpace = globalSettings.isVirtualSpace
      Disposer.register(settingsRestore) {
        globalSettings.isLineNumbersShown = lineNumbersShown
        globalSettings.isVirtualSpace = virtualSpace
      }
      globalSettings.isLineNumbersShown = true
      globalSettings.isVirtualSpace = true
      val editorWithPreview = createEditor()
      val editor = editorWithPreview.editor
      val editorFont = editor.colorsScheme.editorFontName

      editorWithPreview.setLivePreviewLayout()
      editorWithPreview.waitForFont(StartupUiUtil.labelFont.fontName)
      assertFalse(editor.settings.isLineNumbersShown)
      assertFalse(editor.settings.isVirtualSpace)

      editorWithPreview.setLayout(Layout.SHOW_EDITOR)
      editorWithPreview.waitForFont(editorFont)
      assertTrue(editor.settings.isLineNumbersShown)
      assertTrue(editor.settings.isVirtualSpace)

      globalSettings.isLineNumbersShown = false
      globalSettings.isVirtualSpace = false
      assertFalse(editor.settings.isLineNumbersShown, "The editor must follow the global settings after live preview")
      assertFalse(editor.settings.isVirtualSpace, "The editor must follow the global settings after live preview")
    }
  }

  @Test
  fun testJcefRendererHidesLivePreview(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()

      assertEquals(listOf(EDITOR_ONLY_ACTION_ID, EDITOR_AND_PREVIEW_ACTION_ID, PREVIEW_ONLY_ACTION_ID), editorWithPreview.viewActionIds())
    }
  }

  @Test
  fun testWithoutPreviewOnlyEditorAndLivePreviewAreOffered(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      panelProvider.available = false
      val editorWithPreview = createEditor()

      assertEquals(listOf(EDITOR_ONLY_ACTION_ID, LIVE_PREVIEW_ACTION_ID), editorWithPreview.viewActionIds())
      assertEquals(listOf(LIVE_PREVIEW_ACTION_ID), editorWithPreview.selectedViewActionIds())

      editorWithPreview.setState(MyFileEditorState(Layout.SHOW_EDITOR_AND_PREVIEW, null, null, false))
      assertEquals(Layout.SHOW_EDITOR, editorWithPreview.getLayout())

      editorWithPreview.setLayout(Layout.SHOW_PREVIEW)
      assertEquals(Layout.SHOW_EDITOR, editorWithPreview.getLayout())

      editorWithPreview.setLivePreviewLayout()
      assertEquals(listOf(LIVE_PREVIEW_ACTION_ID), editorWithPreview.selectedViewActionIds())
    }
  }

  @Test
  fun testThemeChangeReloadsTheStylesOfAPreviewThatIsNotShowing(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      val editorWithPreview = createEditor()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)
      val preview = editorWithPreview.previewEditor
      waitFor({ "The preview must attach its HTML panel" }) { preview.htmlPanel() != null }
      val panel = preview.htmlPanel()!!
      assertFalse(preview.component.isShowing, "The preview must not be showing, as in a background tab")

      ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())

      waitFor({ "The preview must reload its styles" }) { panel.stylesReloaded }
    }
  }

  private fun FileEditor.htmlPanel(): StubHtmlPanel? = getUserData(MarkdownPreviewFileEditor.PREVIEW_BROWSER)?.get() as StubHtmlPanel?

  @Test
  fun testEditorRendererOffersOnlyEditorAndLivePreview(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.EDITOR }
      val editorWithPreview = createEditor()

      assertEquals(listOf(EDITOR_ONLY_ACTION_ID, LIVE_PREVIEW_ACTION_ID), editorWithPreview.viewActionIds())
      assertEquals(Layout.SHOW_EDITOR, editorWithPreview.getLayout())
    }
  }

  @Test
  fun testFirstEditorOpensInLivePreviewOnce(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.EDITOR }
      val properties = PropertiesComponent.getInstance()
      properties.unsetValue(MarkdownEditorWithPreview.LIVE_PREVIEW_PROPERTY)

      val firstEditor = createEditor()
      assertTrue(firstEditor.isLivePreviewLayout, "The first editor must open in the live preview")

      firstEditor.setLayout(Layout.SHOW_EDITOR)
      assertFalse(createEditor().isLivePreviewLayout, "The next editor must open in the chosen layout")
    }
  }

  @Test
  fun testEditorRendererKeepsTheChosenEditorOnlyLayout(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.EDITOR }
      createEditor().setLayout(Layout.SHOW_EDITOR)

      assertFalse(createEditor().isLivePreviewLayout)
    }
  }

  @Test
  fun testEditorRendererSwitchesAnOpenEditor(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val editorWithPreview = createEditor()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)

      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.EDITOR }
      assertTrue(editorWithPreview.isLivePreviewLayout)
      assertEquals(listOf(EDITOR_ONLY_ACTION_ID, LIVE_PREVIEW_ACTION_ID), editorWithPreview.viewActionIds())

      MarkdownSettings.getInstance().update { it.previewMode = MarkdownPreviewMode.JCEF }
      assertFalse(editorWithPreview.isLivePreviewLayout)
      assertEquals(Layout.SHOW_EDITOR_AND_PREVIEW, editorWithPreview.getLayout())
      assertEquals(listOf(EDITOR_ONLY_ACTION_ID, EDITOR_AND_PREVIEW_ACTION_ID, PREVIEW_ONLY_ACTION_ID), editorWithPreview.viewActionIds())
    }
  }

  @Test
  fun testStoredProportionOfOneKeepsThePreviewAtTheMinimumSize(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      restorePropertyAfterTest(SPLITTER_PROPORTION_PROPERTY)
      val editorWithPreview = createEditor()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)

      val splitter = editorWithPreview.layOutSplitter(proportion = 1f)

      assertEquals(minimumPanelSize, splitter.sizeAlongSplit(splitter.secondComponent.size), "The layout must keep the preview at the minimum size")
      assertTrue(splitter.getMinProportion(false) > 0f, "A divider drag must stop at the minimum size of the preview")
    }
  }

  @Test
  fun testStoredProportionOfZeroKeepsTheEditorAtTheMinimumSize(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      restorePropertyAfterTest(SPLITTER_PROPORTION_PROPERTY)
      val editorWithPreview = createEditor()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)

      val splitter = editorWithPreview.layOutSplitter(proportion = 0f)

      assertEquals(minimumPanelSize, splitter.sizeAlongSplit(splitter.firstComponent.size), "The layout must keep the editor at the minimum size")
      assertTrue(splitter.getMinProportion(true) > 0f, "A divider drag must stop at the minimum size of the editor")
    }
  }

  @Test
  fun testSmallPreviewKeepsItsProportion(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      restoreLastUsedLayoutAfterTest()
      restorePropertyAfterTest(SPLITTER_PROPORTION_PROPERTY)
      val editorWithPreview = createEditor()
      editorWithPreview.setLayout(Layout.SHOW_EDITOR_AND_PREVIEW)

      val splitter = editorWithPreview.layOutSplitter(proportion = 0.9f)

      assertEquals(0.9f, splitter.proportion)
      assertEquals(100.0, splitter.sizeAlongSplit(splitter.secondComponent.size).toDouble(), 2.0, "The layout must keep a small preview small")
    }
  }

  /** The test root disposable restores the last used layout of the Markdown editors. */
  private fun restoreLastUsedLayoutAfterTest() {
    restorePropertyAfterTest(LAST_USED_LAYOUT_PROPERTY)
  }

  private fun restorePropertyAfterTest(property: String) {
    val properties = PropertiesComponent.getInstance()
    val previousValue = properties.getValue(property)
    Disposer.register(disposable) {
      if (previousValue == null) properties.unsetValue(property)
      else properties.setValue(property, previousValue)
    }
  }

  private fun MarkdownEditorWithPreview.layOutSplitter(proportion: Float): JBSplitter {
    val splitter = UIUtil.findComponentOfType(component, JBSplitter::class.java)!!
    splitter.setSize(1000, 1000)
    splitter.proportion = proportion
    splitter.doLayout()
    return splitter
  }

  private fun JBSplitter.sizeAlongSplit(size: Dimension): Int = if (isVertical) size.height else size.width

  private val minimumPanelSize: Int
    get() = JBUI.scale(MarkdownEditorWithPreview.MINIMUM_PANEL_SIZE)

  private fun createEditor(): MarkdownEditorWithPreview {
    val file = myFixture.file.virtualFile
    val textEditor = TextEditorProvider.getInstance().createEditor(myFixture.project, file) as TextEditor
    val preview = MarkdownPreviewFileEditor(myFixture.project, file, textEditor.editor.document)
    val editorWithPreview = MarkdownEditorWithPreview(textEditor, preview, myFixture.project, MarkdownSettings.getInstance())
    Disposer.register(myFixture.testRootDisposable, editorWithPreview)
    // The UI resolves the initial layout.
    editorWithPreview.component
    return editorWithPreview
  }

  /** Sets a `Preview font size` that differs from the editor font size. [settingsRestore] restores the old value. */
  private fun changePreviewFontSize(): Int {
    val settings = service<MarkdownPreviewSettings>()
    val originalFontSize = settings.state.fontSize
    Disposer.register(settingsRestore) { settings.update { it.state.fontSize = originalFontSize } }
    val fontSize = EditorColorsManager.getInstance().globalScheme.editorFontSize2D.roundToInt() + 6
    settings.update { it.state.fontSize = fontSize }
    return fontSize
  }

  private fun MarkdownEditorWithPreview.waitForFont(fontName: String) {
    waitFor({ "The editor shows ${editor.colorsScheme.editorFontName} instead of $fontName" }) {
      editor.colorsScheme.editorFontName == fontName
    }
  }

  private fun MarkdownEditorWithPreview.waitForFontSize(fontSize: Float) {
    waitFor({ "The editor font size is ${editor.colorsScheme.editorFontSize2D} instead of $fontSize" }) {
      editor.colorsScheme.editorFontSize2D == fontSize
    }
  }

  private fun MarkdownEditorWithPreview.gutterIcons(): Set<Icon> {
    val editor = editor as EditorEx
    return (0..editor.offsetToVisualLine(editor.document.textLength, false))
      .flatMap { editor.gutterComponentEx.getGutterRenderers(it) }
      .mapTo(HashSet()) { it.icon }
  }

  private fun MarkdownEditorWithPreview.topPadding(): Int = (editor.colorsScheme.editorFontSize2D * 2).roundToInt()

  private fun MarkdownEditorWithPreview.gutterPadding(): Int = (editor.colorsScheme.editorFontSize2D * 0.75f).roundToInt()

  private fun MarkdownEditorWithPreview.waitForSoftWraps(enabled: Boolean) {
    waitFor({ "The editor soft wraps are ${editor.settings.isUseSoftWraps} instead of $enabled" }) {
      editor.settings.isUseSoftWraps == enabled
    }
  }

  private fun MarkdownEditorWithPreview.waitForCustomSoftWrapIndent(enabled: Boolean) {
    waitFor({ "The custom soft-wrap indent is ${editor.settings.isUseCustomSoftWrapIndent} instead of $enabled" }) {
      editor.settings.isUseCustomSoftWrapIndent == enabled
    }
  }

  /** Lays out the scroll pane at [width] until the extra gutter width that the layout causes is laid out too. */
  private fun EditorEx.layOutScrollPane(width: Int) {
    scrollPane.setSize(width, 500)
    repeat(4) {
      scrollPane.doLayout()
      PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }
  }

  private fun EditorEx.extraViewportRightInset(): Int = (scrollPane as JBScrollPane).extraViewportRightInset

  private fun waitFor(message: () -> String, condition: () -> Boolean) {
    PlatformTestUtil.waitWithEventsDispatching(message, condition, TIMEOUT_SECONDS)
  }

  private fun MarkdownEditorWithPreview.viewActions(): List<AnAction> {
    val context = SimpleDataContext.getSimpleContext(PlatformCoreDataKeys.FILE_EDITOR, this)
    val event = TestActionEvent.createTestEvent(context)
    val actions = tabActions.getChildren(event)
      .flatMap { (it as? ActionGroup)?.getChildren(event)?.asList() ?: listOf(it) }
      .filter { isVisible(it, context) }
    assertFalse(actions.isEmpty(), "The tab header must show the view actions")
    return actions
  }

  private fun MarkdownEditorWithPreview.viewActionIds(): List<String> {
    return viewActions().map { ActionManager.getInstance().getId(it) ?: it.javaClass.name }
  }

  private fun MarkdownEditorWithPreview.selectedViewActionIds(): List<String> {
    val context = SimpleDataContext.getSimpleContext(PlatformCoreDataKeys.FILE_EDITOR, this)
    return viewActions()
      .filter { it is ToggleAction && it.isSelected(TestActionEvent.createTestEvent(it, context)) }
      .map { ActionManager.getInstance().getId(it) ?: it.javaClass.name }
  }

  private fun isVisible(action: AnAction, context: DataContext): Boolean {
    val event = TestActionEvent.createTestEvent(action, context)
    ActionUtil.updateAction(action, event)
    return event.presentation.isVisible
  }

  private object OtherGutterIcon : GutterIconRenderer() {
    override fun getIcon(): Icon = AllIcons.General.Add
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = 0
  }

  private class StubHtmlPanelProvider : MarkdownHtmlPanelProvider() {
    var available = true

    override fun createHtmlPanel(): MarkdownHtmlPanel = StubHtmlPanel()

    override fun isAvailable(): AvailabilityInfo = if (available) AvailabilityInfo.AVAILABLE else AvailabilityInfo.UNAVAILABLE

    override fun getProviderInfo(): ProviderInfo = ProviderInfo("Stub", StubHtmlPanelProvider::class.java.name)
  }

  private class StubHtmlPanel : MarkdownHtmlPanel {
    private val component = JPanel()
    var stylesReloaded = false

    override fun getComponent(): JComponent = component
    override fun reloadStyles() {
      stylesReloaded = true
    }
    override fun setHtml(html: String, initialScrollOffset: Int, document: VirtualFile?) = Unit
    override fun reloadWithOffset(offset: Int) = Unit
    override fun addScrollListener(listener: MarkdownHtmlPanel.ScrollListener) = Unit
    override fun removeScrollListener(listener: MarkdownHtmlPanel.ScrollListener) = Unit
    override fun dispose() = Unit
  }

  private companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    const val EDITOR_ONLY_ACTION_ID = "Markdown.Layout.EditorOnly"
    const val EDITOR_AND_PREVIEW_ACTION_ID = "TextEditorWithPreview.Layout.EditorAndPreview"
    const val LIVE_PREVIEW_ACTION_ID = "org.intellij.plugins.markdown.ui.actions.MarkdownLivePreviewLayoutAction"
    const val PREVIEW_ONLY_ACTION_ID = "TextEditorWithPreview.Layout.PreviewOnly"
    const val SPLITTER_PROPORTION_PROPERTY = "TextEditorWithPreview.SplitterProportionKey"
    const val TIMEOUT_SECONDS = 10

    val LAST_USED_LAYOUT_PROPERTY: String
      get() = MarkdownBundle.message("markdown.editor.name") + "Layout"
  }
}
