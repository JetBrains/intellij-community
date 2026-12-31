// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.markdown.frontend.editor.livepreview.CodeFenceRenderingService
import com.intellij.markdown.frontend.editor.livepreview.CodeFenceView
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.colors.EditorColors
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LargeFileWriteRequestor
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.EditorMouseFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.JBUI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.intellij.plugins.markdown.MarkdownBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.util.Base64
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.SwingUtilities

@TestApplication
class MarkdownLivePreviewImageTest : MarkdownLivePreviewTestBase() {
  @Test
  fun testStandaloneLocalImageRendersAndRevealsItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "![alt](image.png)"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)

    val inlay = waitForImageInlay()
    assertEquals(imageSource.length, inlay.offset, "The image sits below its line")
    assertEquals(listOf(imageSource to "alt"), concealedWithPlaceholders())
    assertEquals("alt\n\ntail", visibleText(), "The concealed line shows the alt text")
    assertTrue(concealedLivePreviewRegions(myFixture.editor).all { it.getUserData(FoldingKeys.PLACEHOLDER_ATTRIBUTES) == EditorColors.FOLDED_TEXT_ATTRIBUTES })
    myFixture.checkResult(content)

    moveCaretTo(0)
    assertThat(concealed()).describedAs("The caret on the line reveals the source").isEmpty()
    assertSame(inlay, imageInlays().single(), "The image stays while the source is revealed")
    myFixture.checkResult(content)

    moveCaretTo(content.length)
    assertEquals(listOf(imageSource), concealed())
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testInlineImageConcealsOnlyItsElement(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "![alt](image.png)"
    val content = "Text $imageSource here\n\ntail"
    configureProjectFile(content)

    val inlay = waitForImageInlay()
    assertEquals(content.indexOf('\n'), inlay.offset)
    assertEquals(listOf(imageSource), concealed())
    assertEquals("Text alt here\n\ntail", visibleText())

    moveCaretTo(2)
    assertEquals(listOf(imageSource), concealed(), "The caret on the text next to the image keeps it concealed")

    moveCaretTo(content.indexOf("alt"))
    assertThat(concealed()).describedAs("The caret on the element reveals it").isEmpty()
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testTwoLineHtmlImageParagraphConcealsOverTheParagraphFold(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val imageSource = "<img src=\"image.png\" alt=\"alt\"\nheight=\"30\" />"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)
    val editor = myFixture.editor
    waitForImageInlay()

    moveCaretTo(0)
    EditorTestUtil.buildInitialFoldingsInBackground(editor, null)
    val paragraphFold = editor.foldingModel.getFoldRegion(0, imageSource.length)!!
    assertTrue(paragraphFold.isExpanded, "The code folding builder adds an expanded fold of the paragraph")

    moveCaretTo(content.length)
    assertEquals(listOf(imageSource.dropLast(1) to "alt", ">" to ""), concealedWithPlaceholders(), "No image fold has the paragraph range")
    assertTrue(paragraphFold.isValid && paragraphFold.isExpanded)
    myFixture.checkResult(content)
  }

  @Test
  fun testImagesInListItemBlockQuoteAndHeaderRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val content = "- ![a](image.png)\n\n> ![b](image.png)\n\n# ![c](image.png)\n\ntail"
    configureProjectFile(content)

    waitForImageInlays(3)
    assertEquals(listOf("![a](image.png)", "![b](image.png)", "![c](image.png)"), concealed().filter { it.startsWith("![") })
    assertEquals(content.indexOf("# "), headingFolds().single().startOffset)
    assertTrue(visibleText().startsWith("• a\n\n b\n\n"))
    assertEquals(
      listOf(0, 2, 4),
      imageInlays().map { myFixture.editor.document.getLineNumber(it.offset) }.sorted(),
    )
  }

  @Test
  fun testImageWithoutAltTextShowsTheGenericPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![](image.png)\n\ntail")

    waitForImageInlay()
    assertEquals("${MarkdownBundle.message("markdown.live.preview.image.placeholder")}\n\ntail", visibleText())
  }

  @Test
  fun testTwoImagesOnOneLineConcealEachElementAndProduceTwoInlays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    addBinaryFile("docs/image2.png", pngBytes(80, 40))
    val first = "![one](image.png)"
    val second = "![two](image2.png)"
    val line = "$first $second"
    configureProjectFile("$line\n\ntail")

    waitForImageInlays(2)
    assertEquals(listOf(first, second), concealed())
    assertEquals("one two\n\ntail", visibleText())
    assertEquals(setOf(line.length), imageInlays().mapTo(HashSet()) { it.offset })
    assertEquals(setOf("image.png", "image2.png"), imageInlays().mapTo(HashSet()) { it.renderer.destination })

    moveCaretTo(3)
    assertEquals(listOf(second), concealed(), "The caret in the first image reveals that image alone")
    assertEquals(2, imageInlays().size)
  }

  @Test
  fun testImagesBetweenHeadersBothRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val content = "# Markdown WYSIWYG Demo\n\n![logo](image.png)\n\n![logo](image.png)\n\n# Markdown WYSIWYG Demo"
    configureProjectFile(content)

    assertEquals(2, computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration).elements
      .filterIsInstance<MarkdownLivePreviewSpec.Image>().size)
    waitForImageInlays(2)
  }

  @Test
  fun testAdjacentImagesBothRender(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![logo](image.png)\n![logo](image.png)\n\ntail")

    waitForImageInlays(2)
  }

  @Test
  fun testMovingCaretBetweenImagesKeepsBothInlays(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    val first = "![first](image.png)"
    val second = "![second](image.png)"
    val content = "$first\n\n$second\n\ntail"
    configureProjectFile(content)
    waitForImageInlays(2)
    val inlays = imageInlays()

    moveCaretTo(first.length)
    assertEquals(listOf(second), concealed())
    assertEquals(inlays, imageInlays())

    moveCaretTo(content.indexOf(second) + second.length)
    assertEquals(listOf(first), concealed())
    assertEquals(inlays, imageInlays())
  }

  @Test
  fun testSelectionOverImageYieldsMarkdownSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(80, 40)
    val imageSource = "![alt](image.png)"
    val content = "$imageSource\n\ntail"
    configureProjectFile(content)
    val inlay = waitForImageInlay()

    select(0, imageSource.length)

    assertThat(concealed()).isEmpty()
    assertEquals(imageSource, myFixture.editor.selectionModel.selectedText)
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testSvgImageUsesItsIntrinsicSize(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile(
      "docs/image.svg",
      "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"45\"><rect width=\"90\" height=\"45\"/></svg>".toByteArray(),
    )
    configureProjectFile("![alt](image.svg)\n\ntail")

    (val width, val height) = waitForImageInlay().renderer.source!!
    assertEquals(90, width)
    assertEquals(45, height)
  }

  @Test
  fun testDataUriImageRendersWithTheSizeFromTheImageEngine(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val svg = "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"90\" height=\"45\"><rect width=\"90\" height=\"45\"/></svg>"
    val imageSource = "![alt](data:image/svg+xml;base64,${Base64.getEncoder().encodeToString(svg.toByteArray())})"
    configureProjectFile("$imageSource\n\ntail")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)

    val inlay = waitForImageInlay()
    assertNull(inlay.renderer.source, "The backend loads no browser-owned image")
    assertEquals(listOf(imageSource to "alt"), concealedWithPlaceholders())
    PlatformTestUtil.waitWithEventsDispatching(
      "The inlay did not take the size of the loaded image",
      { inlay.heightInPixels == 45 + 2 * JBUI.scale(2) },
      10,
    )
    assertSame(inlay, imageInlays().single())
  }

  @Test
  fun testCachedAttachmentImageRendersFromProjectRoot(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile(".attachments/image.png", pngBytes(70, 35))
    configureProjectFile("![alt](/.attachments/image.png)\n\ntail")

    waitForImageInlay()
  }

  @Test
  fun testEncodedLocalImagePathUsesSharedResolver(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile("docs/image with space.png", pngBytes(70, 35))
    configureProjectFile("![alt](image%20with%20space.png)\n\ntail")

    waitForImageInlay()
  }

  @Test
  fun testSiblingPrefixPathOutsideProjectShowsAPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    // The sibling `<root>-other` of the content root shares its name prefix and lies outside it.
    // The fixture cleans the content root only, so the test deletes the sibling itself.
    val sibling = myFixture.tempDirFixture.getFile("")!!.name + "-other"
    val image = addBinaryFile("../$sibling/image.png", pngBytes(60, 30))
    Disposer.register(disposable) { VfsTestUtil.deleteFile(image.parent) }
    configureProjectFile("![alt](../../$sibling/image.png)\n\ntail")

    assertEquals(1, computeLivePreviewSpecs(myFixture.file, myFixture.editor, configuration).elements
      .filterIsInstance<MarkdownLivePreviewSpec.Image>().size)
    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.outside.project", "../../$sibling/image.png"))
  }

  @Test
  fun testFileUriOutsideProjectRestoresItsSource(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = myFixture.addFileToProject("project-other/outside.png", "").virtualFile
    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(60, 30)) }
    val source = myFixture.addFileToProject("project/docs/test.md", "![alt](<${image.url}>)\n\ntail").virtualFile
    PsiTestUtil.addContentRoot(myFixture.module, source.parent!!.parent!!)
    myFixture.configureFromExistingVirtualFile(source)
    myFixture.editor.caretModel.moveToOffset(source.contentsToByteArray().size)
    highlight()
    waitForNoImageInlay()
  }

  @Test
  fun testBrokenAndMissingImagesShowPlaceholders(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addBinaryFile("docs/broken.png", "not an image".toByteArray())
    configureProjectFile("![broken](broken.png)\n\n![missing](missing.png)\n\ntail")

    waitForPlaceholders(
      MarkdownBundle.message("markdown.live.preview.image.unreadable", "broken.png"),
      MarkdownBundle.message("markdown.live.preview.image.not.found", "missing.png"),
    )
    assertEquals(
      listOf("![broken](broken.png)" to "broken", "![missing](missing.png)" to "missing"),
      concealedWithPlaceholders(),
    )
  }

  @Test
  fun testMissingImagePlaceholderBecomesTheImageWhenTheFileAppears(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.not.found", "image.png"))

    addPng(60, 30)

    waitForLoadedImage()
  }

  @Test
  fun testUntrustedProjectShowsPlaceholderUntilTheProjectIsTrusted(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(60, 30)
    val trustCheck = Disposer.newDisposable()
    try {
      TrustedProjectsTestUtil.enableTrustedProjectsCheck(trustCheck)
      TrustedProjects.setProjectTrusted(myFixture.project, false)
      configureProjectFile("![alt](image.png)\n\ntail")
      waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.untrusted"))
      assertEquals(listOf("![alt](image.png)" to "alt"), concealedWithPlaceholders())

      TrustedProjects.setProjectTrusted(myFixture.project, true)

      waitForLoadedImage()
    }
    finally {
      TrustedProjects.setProjectTrusted(myFixture.project, true)
      Disposer.dispose(trustCheck)
    }
  }

  @Test
  fun testBrokenDataUriShowsTheLoadFailedPlaceholder(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val destination = "data:image/png;base64,${Base64.getEncoder().encodeToString("not an image".toByteArray())}"
    configureProjectFile("![alt]($destination)\n\ntail")
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 12)

    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.load.failed", destination))
  }

  @Test
  fun testMermaidFenceShowsItsDiagramBelowTheFence(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val service = FixedCodeFenceRenderingService()
    CodeFenceRenderingService.EP_NAME.point.registerExtension(service, disposable)
    val fence = "```mermaid\ngraph LR\n  A --> B\n```"
    configure("$fence\n\ntail<caret>")

    PlatformTestUtil.waitWithEventsDispatching("The diagram did not arrive", { (mermaidInlays().singleOrNull()?.heightInPixels ?: 0) > 0 }, 10)
    val inlay = mermaidInlays().single()
    assertEquals(fence.length, inlay.offset)
    assertEquals("mermaid\ngraph LR\n  A --> B\n\n\ntail", visibleText())
    assertTrue(SwingUtilities.isDescendingFrom(service.views.single().component, myFixture.editor.contentComponent), "The editor hosts the view")
    assertEquals(20 * myFixture.editor.lineHeight + 2 * JBUI.scale(2), inlay.heightInPixels, "A tall diagram is capped at 20 lines")

    myFixture.type("!")
    highlight()
    waitForCurrentSpecs()
    assertSame(inlay, mermaidInlays().single())
    assertEquals(1, service.renders.get())

    ApplicationManager.getApplication().messageBus.syncPublisher(LafManagerListener.TOPIC).lookAndFeelChanged(LafManager.getInstance())
    PlatformTestUtil.waitWithEventsDispatching("A new theme did not render the diagram again", { service.renders.get() == 2 }, 10)
  }

  @Test
  fun testProhibitedElementsShowTheirSourceAndCaretRevealsNothing(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val service = FixedCodeFenceRenderingService()
    CodeFenceRenderingService.EP_NAME.point.registerExtension(service, disposable)
    addPng(120, 60)
    configuration = MarkdownLivePreviewConfiguration(
      prohibited = setOf(
        MarkdownLivePreviewConfiguration.IMAGES,
        MarkdownLivePreviewConfiguration.MERMAID,
        MarkdownLivePreviewConfiguration.HEADINGS,
        MarkdownLivePreviewConfiguration.BLOCK_QUOTES,
      ),
    )
    val content = "![alt](image.png)\n\n# title\n\n> [!NOTE]\n> text\n\n```mermaid\ngraph LR\n```\n\ntail"
    configureProjectFile(content)

    val fenceMarkers = listOf("```", "```")
    assertEquals(fenceMarkers, concealed())
    assertThat(imageInlays()).isEmpty()
    assertThat(headingFolds()).isEmpty()
    assertThat(blockQuoteRules()).isEmpty()
    assertThat(mermaidInlays()).isEmpty()
    for (element in listOf("alt", "title", "NOTE", "text")) {
      moveCaretTo(content.indexOf(element))
      assertEquals(fenceMarkers, concealed(), "The caret on $element must not reveal anything")
      assertThat(mermaidInlays()).isEmpty()
    }
    assertEquals(0, service.renders.get())
  }

  @Test
  fun testNewConfigurationRendersPreviouslyProhibitedElements(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    configuration = MarkdownLivePreviewConfiguration.DEFAULT_LIVE_PREVIEW_CONFIGURATION.copy(
      prohibited = setOf(MarkdownLivePreviewConfiguration.HEADINGS)
    )
    configure("# title\n\ntail<caret>")
    assertThat(headingFolds()).isEmpty()

    myFixture.editor.setLivePreviewEnabledness(true)

    PlatformTestUtil.waitWithEventsDispatching("The heading did not render", { headingFolds().size == 1 }, 10)
  }

  @Test
  fun testImageRefreshesAfterVfsChange(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(100, 40)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val initialHeight = inlay.heightInPixels
    val initialStamp = image.modificationStamp

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(100, 90)) }
    assertTrue(initialStamp != image.modificationStamp, "The image modification stamp must change")

    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlay was not refreshed",
      { imageInlays().single().heightInPixels > initialHeight },
      10,
    )
    val refreshed = imageInlays().single()
    assertNotSame(inlay, refreshed, "A refresh replaces the inlay, because its renderer is immutable")
    assertFalse(inlay.isValid)
    assertEquals(image.modificationStamp, refreshed.renderer.source!!.stamp)
    assertEquals(90, refreshed.renderer.source!!.height)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    assertEquals(listOf("![alt](image.png)"), concealed(), "The source stays concealed across the refresh")
  }

  @Test
  fun testTypingAfterImageKeepsTheImageInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    myFixture.type("x")
    highlight()
    waitForCurrentSpecs()
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertSame(inlay, imageInlays().single(), "A keystroke outside the image must not recreate its inlay")
    assertSame(renderer, inlay.renderer, "A keystroke outside the image must not replace its renderer")
  }

  @Test
  fun testAddingAnImageKeepsTheExistingInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(120, 60)
    addBinaryFile("docs/image2.png", pngBytes(80, 40))
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    myFixture.type("\n\n![alt2](image2.png)\n")
    highlight()
    waitForCurrentSpecs()
    waitForImageInlays(2)

    assertSame(inlay, imageInlays().minByOrNull { it.offset })
    assertSame(renderer, inlay.renderer, "Adding an image must not replace the renderer of an existing image")
  }

  @Test
  fun testImageOverByteLimitIsRejectedAfterVfsRefresh(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(2, 2)
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForImageInlay()

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(ByteArray(FileSizeLimit.getContentLoadLimit("png") + 1)) }
    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.too.large", "image.png"))

    val requestor = object : LargeFileWriteRequestor {}
    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(3, 3), -1, -1, requestor) }
    waitForLoadedImage()
  }

  @Test
  fun testImageOverPixelLimitIsRejectedAfterVfsRefresh(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    val image = addPng(2, 2)
    configureProjectFile("![alt](image.png)\n\ntail")
    waitForImageInlay()
    Registry.get("markdown.live.preview.image.max.megapixels").setValue(0, disposable)

    ApplicationManager.getApplication().runWriteAction { image.setBinaryContent(pngBytes(3, 3)) }

    waitForPlaceholders(MarkdownBundle.message("markdown.live.preview.image.too.large", "image.png"))
  }

  @Test
  fun testResizingEditorDoesNotRecreateImageInlay(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(100, 40)
    configureProjectFile("![alt](image.png)\n\ntail")
    val inlay = waitForImageInlay()
    val renderer = inlay.renderer

    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 40, 20)
    EditorTestUtil.setEditorVisibleSize(myFixture.editor, 80, 20)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertSame(inlay, imageInlays().single())
    assertSame(renderer, inlay.renderer)
  }

  @Test
  fun testClickingImagePreservesViewportPosition(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(240, 120)
    val content = (1..4).joinToString("\n\n") { "![logo](image.png)" } + "\n\n- tail"
    configureProjectFile(content)
    waitForImageInlays(4)
    val editor = myFixture.editor
    EditorTestUtil.setEditorVisibleSize(editor, 80, 12)
    val target = imageInlays().sortedBy { it.offset }[1]
    val targetLine = editor.offsetToVisualPosition(target.offset).line
    editor.scrollingModel.scrollVertically((editor.visualLineToY(targetLine) - editor.lineHeight).coerceAtLeast(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val verticalOffset = editor.scrollingModel.verticalScrollOffset

    EditorMouseFixture(editor as EditorImpl).clickAt(targetLine, 1)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    assertEquals(verticalOffset, editor.scrollingModel.verticalScrollOffset)
    assertEquals(4, imageInlays().size)
  }

  @Test
  fun testMovingCaretAcrossSmallImageDoesNotJumpViewport(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(40, 20)
    val image = "![logo](image.png)"
    val content = (1..8).joinToString("\n") { "before$it" } + "\n\n$image\n\n" +
                  (1..8).joinToString("\n") { "after$it" }
    configureProjectFile(content)
    val editor = myFixture.editor
    waitForImageInlay()
    EditorTestUtil.setEditorVisibleSize(editor, 400, editor.lineHeight * 8)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    val imageLine = editor.document.getLineNumber(content.indexOf(image))
    editor.scrollingModel.scrollVertically(editor.visualLineToY(imageLine - 3))
    moveCaretTo(editor.document.getLineStartOffset(imageLine - 1))
    val verticalOffset = editor.scrollingModel.verticalScrollOffset

    moveCaretDown()
    moveCaretDown()

    assertEquals(verticalOffset, editor.scrollingModel.verticalScrollOffset)
  }

  @Test
  fun testMovingPastLargeImageUsesMinimumScroll(): Unit = timeoutRunBlocking(context = Dispatchers.EDT) {
    addPng(100, 1_000)
    val image = "![logo](image.png)"
    val content = (1..6).joinToString("\n") { "before$it" } + "\n\n$image\n\n" +
                  (1..12).joinToString("\n") { "after$it" }
    configureProjectFile(content)
    val editor = myFixture.editor
    val inlay = waitForImageInlay()
    assertEquals(20 * editor.lineHeight + 2 * JBUI.scale(2), inlay.heightInPixels, "A tall image is capped at 20 lines")
    // The platform scrolls by the minimum only when the caret line and one line of context on each side fit into
    // the viewport. The context line above the caret carries the image, so the viewport holds 24 lines.
    EditorTestUtil.setEditorVisibleSizeInPixels(editor, 300, editor.lineHeight * 24)
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

    val imageLine = editor.document.getLineNumber(content.indexOf(image))
    moveCaretTo(editor.document.getLineStartOffset(imageLine))
    assertThat(concealed()).isEmpty()
    assertEquals(1, imageInlays().size)
    editor.scrollingModel.scrollVertically((editor.visualLineToY(imageLine) - editor.lineHeight * 2).coerceAtLeast(0))
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    val visibleArea = editor.scrollingModel.visibleArea

    moveCaretDown()

    val expected = expectedRelativeScroll(editor, visibleArea.y, visibleArea.height)
    assertEquals(expected, editor.scrollingModel.verticalScrollOffset)
    assertEquals(listOf(image), concealed())
    assertEquals(1, imageInlays().size)
  }

  /** Waits until the image inlays, in document order, show the placeholders with [texts]. */
  private fun waitForPlaceholders(vararg texts: String) {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image placeholders were not shown",
      { imageInlays().sortedBy { it.offset }.map { it.renderer.inlayText } == texts.toList() },
      10,
    )
  }

  private fun waitForLoadedImage() {
    PlatformTestUtil.waitWithEventsDispatching(
      "The image did not replace the placeholder",
      { imageInlays().singleOrNull()?.renderer?.source != null },
      10,
    )
    assertNull(imageInlays().single().renderer.inlayText)
  }

  private fun waitForNoImageInlay() {
    PlatformTestUtil.waitWithEventsDispatching(
      "Image inlay was not removed",
      { imageInlays().isEmpty() },
      10,
    )
    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
  }

  private fun expectedRelativeScroll(editor: Editor, viewportY: Int, viewportHeight: Int): Int {
    val caretY = editor.visualLineToY(editor.caretModel.visualPosition.line)
    val lineHeight = editor.lineHeight
    val scrollOffset = editor.settings.verticalScrollOffset * lineHeight
    val topBound = caretY - scrollOffset
    val bottomBound = caretY + scrollOffset + lineHeight
    return when {
      viewportY > topBound -> topBound
      viewportY + viewportHeight < bottomBound -> bottomBound - viewportHeight
      else -> viewportY
    }.coerceAtLeast(0)
  }

  private fun mermaidInlays(): List<Inlay<*>> =
    myFixture.editor.inlayModel.getBlockElementsInRange(0, myFixture.editor.document.textLength).filter { it.isValid }
}

/** Renders every source as the same empty [TallCodeFenceView]. */
private class FixedCodeFenceRenderingService : CodeFenceRenderingService {
  val renders = AtomicInteger()
  val views: MutableList<TallCodeFenceView> = Collections.synchronizedList(ArrayList())

  override suspend fun render(language: String, source: String, scope: CoroutineScope): CodeFenceView {
    renders.incrementAndGet()
    return TallCodeFenceView().also(views::add)
  }
}

/** An empty view that needs more height than the editor gives a code fence. */
private class TallCodeFenceView : CodeFenceView {
  override val component: JComponent = JPanel().apply { preferredSize = Dimension(0, 10_000) }
}
