// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.html

import com.intellij.collaboration.ui.HtmlEditorPaneUtil
import com.intellij.collaboration.ui.SimpleHtmlPane
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ui.HTMLEditorKitBuilder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Dimension
import java.awt.Image
import java.awt.Rectangle
import java.awt.Shape
import java.awt.Toolkit
import java.awt.image.BufferedImage
import java.awt.image.ColorModel
import java.awt.image.ImageConsumer
import java.awt.image.ImageObserver
import java.awt.image.ImageProducer
import java.awt.image.MemoryImageSource
import java.util.Hashtable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.RepaintManager
import javax.swing.text.GlyphView
import javax.swing.text.SimpleAttributeSet
import javax.swing.text.View
import javax.swing.text.html.CSS
import javax.swing.text.html.HTMLDocument
import javax.swing.text.html.StyleSheet
import kotlin.math.roundToInt

@TestApplication
internal class ResizingHtmlImageViewTest {
  @Test
  fun `small image stays inline on the text baseline`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(16, 16))

    assertThat(layout.textBaselines).hasSize(2).containsOnly(layout.image.y + layout.image.height)
    assertThat(layout.image.size).isEqualTo(Dimension(16, 16))
  }

  @Test
  fun `image wraps without shrinking when it fits the next line`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(90, 30), paneWidth = 120)

    assertThat(layout.image.size).isEqualTo(Dimension(90, 30))
    assertThat(layout.textBaselines.first()).isLessThan(layout.image.y + layout.image.height)
  }

  @Test
  fun `wide image fits the paragraph`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(1000, 500), paneWidth = 120)

    assertThat(layout.image.width).isBetween(1, 120)
    assertThat(layout.image.height).isBetween(1, 500)
    assertThat(layout.image.width).isBetween(layout.image.height * 2 - 1, layout.image.height * 2 + 1)
  }

  @Test
  fun `wide image after text fits the full width of the next row`(): Unit = timeoutRunBlocking {
    val first = renderImage(Dimension(1000, 500), paneWidth = 200, body = { "<p>$it after</p>" })
    val afterText = renderImage(Dimension(1000, 500), paneWidth = 200)

    assertThat(afterText.image.size).isEqualTo(first.image.size)
    assertThat(afterText.image.y).isGreaterThan(afterText.textTops.first())
  }

  @Test
  fun `wide image fits the paragraph after the pane becomes narrower`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(1600, 200), paneWidth = 2000, afterFirstLayout = { it.size = Dimension(300, 1000) })

    assertThat(layout.image.width).isBetween(1, 300)
    assertThat(layout.image.width).isBetween(layout.image.height * 8 - 8, layout.image.height * 8 + 8)
  }

  @Test
  fun `wide image fits the paragraph after the pane without word wrap becomes narrower`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(1600, 200), paneWidth = 2000, afterFirstLayout = { it.size = Dimension(300, 1000) },
                             createPane = ::createPaneWithoutWordWrap)

    assertThat(layout.image.width).isBetween(1, 300)
    assertThat(layout.image.width).isBetween(layout.image.height * 8 - 8, layout.image.height * 8 + 8)
  }

  @Test
  fun `tall image keeps the height limit`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(200, 2000), paneWidth = 400)

    assertThat(layout.image.height).isEqualTo(500)
    assertThat(layout.image.width).isEqualTo(50)
  }

  @Test
  fun `width attribute sets the image width and keeps the aspect ratio`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(100, 40), attributes = "width='300'")

    assertThat(layout.image.size).isEqualTo(Dimension(300, 120))
  }

  @Test
  fun `height attribute sets the image height and keeps the aspect ratio`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(100, 40), attributes = "height='80'")

    assertThat(layout.image.size).isEqualTo(Dimension(200, 80))
  }

  @Test
  fun `width and height attributes set the image size`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(100, 40), attributes = "width='50' height='60'")

    assertThat(layout.image.size).isEqualTo(Dimension(50, 60))
  }

  @Test
  fun `percentage width attribute keeps the image size`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(100, 40), attributes = "width='50%'")

    assertThat(layout.image.size).isEqualTo(Dimension(100, 40))
  }

  @Test
  fun `image wider than the paragraph by its width attribute fits the paragraph`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(100, 40), paneWidth = 200, attributes = "width='1000'")

    assertThat(layout.image.width).isBetween(1, 200)
    assertThat(layout.image.width).isBetween(layout.image.height * 5 / 2 - 1, layout.image.height * 5 / 2 + 1)
  }

  @Test
  fun `middle image sits above the text baseline`(): Unit = timeoutRunBlocking {
    for (attributes in listOf("align='absmiddle'", "style='vertical-align: middle'", "class='badge'")) {
      val layout = renderImage(Dimension(16, 16), attributes = attributes)

      assertThat(layout.textBaselines).hasSize(2).containsOnly(layout.textBaselines.first())
      assertThat(layout.image.centerY).isLessThan(layout.textBaselines.first().toDouble())
      assertThat(layout.image.maxY).isGreaterThan(layout.textBaselines.first().toDouble())
    }
  }

  @Test
  fun `legacy middle aligns the image centre with the text baseline`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(16, 16), attributes = "align='middle'")

    assertThat(layout.textBaselines).containsOnly(layout.image.centerY.toInt())
  }

  @Test
  fun `middle alignment follows a font change after the first layout`(): Unit = timeoutRunBlocking {
    val initial = renderImage(Dimension(40, 80), attributes = "class='badge'")
    val updated = renderImage(Dimension(40, 80), attributes = "class='badge'", afterFirstLayout = { pane ->
      val document = pane.document as HTMLDocument
      val attributes = SimpleAttributeSet()
      document.styleSheet.addCSSAttribute(attributes, CSS.Attribute.FONT_SIZE, "32pt")
      document.setParagraphAttributes(0, document.length, attributes, false)
    })

    val initialOffset = initial.textBaselines.first() - initial.image.centerY
    val updatedOffset = updated.textBaselines.first() - updated.image.centerY
    assertThat(updatedOffset).isGreaterThan(initialOffset)
  }

  @Test
  fun `image alignment stays local to the image`(): Unit = timeoutRunBlocking {
    for (attributes in listOf("style='vertical-align: top'", "style='vertical-align: middle'", "align='middle'")) {
      val layout = renderImage(Dimension(16, 16), body = { "<table><tr><td $attributes>before $it after</td></tr></table>" })

      assertThat(layout.textBaselines).hasSize(2).containsOnly(layout.image.y + layout.image.height)
    }
  }

  @Test
  fun `CSS top aligns short and tall images with the row top`(): Unit = timeoutRunBlocking {
    for (height in listOf(8, 24)) {
      val layout = renderImage(Dimension(16, height), attributes = "style='vertical-align: top'")

      assertThat(layout.image.height).isEqualTo(height)
      assertThat(layout.image.y).isEqualTo(layout.imageRowTop)
    }
  }

  @Test
  fun `CSS text-top aligns short and tall images with the text top`(): Unit = timeoutRunBlocking {
    for (height in listOf(8, 24)) {
      val layout = renderImage(Dimension(16, height), attributes = "style='vertical-align: text-top'")

      assertThat(layout.image.height).isEqualTo(height)
      assertThat(layout.textTops).hasSize(2).containsOnly(layout.image.y)
    }
  }

  @Test
  fun `CSS top aligns a resized image with the text top`(): Unit = timeoutRunBlocking {
    val layout = renderImage(Dimension(200, 2000), attributes = "style='vertical-align: top'")

    assertThat(layout.image.height).isEqualTo(500)
    assertThat(layout.textTops).hasSize(2)
    assertThat(layout.image.y).isEqualTo(layout.textTops.first())
  }

  @Test
  fun `buffered raster uses image coordinates for layout`(): Unit = timeoutRunBlocking {
    for (scale in listOf(1.0, 1.5, 2.0)) {
      val raster = BufferedImage((17 * scale).roundToInt(), (13 * scale).roundToInt(), BufferedImage.TYPE_INT_ARGB)
      val image = BufferedImage(raster.colorModel, raster.raster, false, Hashtable<String, Any>().apply {
        put("JBImageToolkit.scale", scale)
      })
      val layout = renderImage(Dimension(17, 13), image = image)

      assertThat(layout.image.size).isEqualTo(Dimension(17, 13))
    }
  }

  @Test
  fun `toolkit raster uses image coordinates for layout`(): Unit = timeoutRunBlocking {
    for (scale in listOf(1.0, 1.5, 2.0)) {
      val width = (17 * scale).roundToInt()
      val height = (13 * scale).roundToInt()
      val properties = Hashtable<String, Any>().apply { put("JBImageToolkit.scale", scale) }
      val source = MemoryImageSource(width, height, IntArray(width * height), 0, width, properties)
      val layout = renderImage(Dimension(17, 13), image = Toolkit.getDefaultToolkit().createImage(source))

      assertThat(layout.image.size).isEqualTo(Dimension(17, 13))
    }
  }

  @Test
  fun `toolkit image that is already loaded takes its size`(): Unit = timeoutRunBlocking {
    val image = Toolkit.getDefaultToolkit().createImage(MemoryImageSource(40, 30, IntArray(40 * 30), 0, 40))
    assertThat(Toolkit.getDefaultToolkit().prepareImage(image, -1, -1, null)).isTrue()

    val layout = renderImage(Dimension(40, 30), image = image)

    assertThat(layout.image.size).isEqualTo(Dimension(40, 30))
  }

  @Test
  fun `loading image with a known size takes the size of the loading icon`(): Unit = timeoutRunBlocking {
    // The producer sends no pixels, so the image stays in the loading state.
    val producer = object : ImageProducer {
      override fun addConsumer(ic: ImageConsumer) {}
      override fun isConsumer(ic: ImageConsumer): Boolean = false
      override fun removeConsumer(ic: ImageConsumer) {}
      override fun requestTopDownLeftRightResend(ic: ImageConsumer) {}
      override fun startProduction(ic: ImageConsumer) {
        ic.setDimensions(1600, 200)
      }
    }
    val layout = renderImage(Dimension(1600, 200), image = Toolkit.getDefaultToolkit().createImage(producer))

    val loadingIcon = AllIcons.Process.Step_passive
    assertThat(layout.image.size).isEqualTo(Dimension(loadingIcon.iconWidth, loadingIcon.iconHeight))
  }

  @Test
  fun `toolkit image lays out the document once when all its rows arrive`(): Unit = timeoutRunBlocking {
    val consumer = CompletableDeferred<ImageConsumer>()
    val producer = object : ImageProducer {
      override fun addConsumer(ic: ImageConsumer) {}
      override fun isConsumer(ic: ImageConsumer): Boolean = false
      override fun removeConsumer(ic: ImageConsumer) {}
      override fun requestTopDownLeftRightResend(ic: ImageConsumer) {}
      override fun startProduction(ic: ImageConsumer) {
        consumer.complete(ic)
      }
    }
    var pane: JEditorPane? = null
    renderImage(Dimension(16, 200), image = Toolkit.getDefaultToolkit().createImage(producer), createPane = { loader ->
      // A component without a parent ignores revalidation
      createSimpleHtmlPane(loader).also { pane = it; JPanel().add(it) }
    })

    val invalidations = AtomicInteger()
    val originalManager = withContext(Dispatchers.UI) {
      RepaintManager.currentManager(pane).also {
        RepaintManager.setCurrentManager(object : RepaintManager() {
          override fun addInvalidComponent(invalidComponent: JComponent) {
            if (invalidComponent === pane) invalidations.incrementAndGet()
          }
        })
      }
    }
    try {
      // The updates block until the view handles them on the EDT.
      withContext(Dispatchers.Default) {
        val ic = consumer.await()
        val colorModel = ColorModel.getRGBdefault()
        ic.setDimensions(16, 200)
        ic.setColorModel(colorModel)
        repeat(200) { row -> ic.setPixels(0, row, 16, 1, colorModel, IntArray(16), 0, 16) }
        ic.imageComplete(ImageConsumer.STATICIMAGEDONE)
      }
    }
    finally {
      withContext(Dispatchers.UI) { RepaintManager.setCurrentManager(originalManager) }
    }

    assertThat(invalidations.get()).isEqualTo(1)
  }

  @Test
  fun `animation frame of an inline image repaints only the image`(): Unit = timeoutRunBlocking {
    val source = MemoryImageSource(16, 16, IntArray(16 * 16), 0, 16).apply { setAnimated(true) }
    val image = Toolkit.getDefaultToolkit().createImage(source)
    val layout = renderImage(Dimension(16, 16), image = image)
    awaitFirstFrame(image)
    // The frame updates block until the view handles them on the EDT.
    withContext(Dispatchers.Default) { source.newPixels() }

    val regions = ArrayList<Rectangle>()
    val originalManager = withContext(Dispatchers.UI) {
      layout.pane.render()
      RepaintManager.currentManager(layout.pane).also {
        RepaintManager.setCurrentManager(object : RepaintManager() {
          override fun addDirtyRegion(c: JComponent, x: Int, y: Int, w: Int, h: Int) {
            if (c === layout.pane) regions.add(Rectangle(x, y, w, h))
          }
        })
      }
    }
    try {
      withContext(Dispatchers.Default) { source.newPixels() }
    }
    finally {
      withContext(Dispatchers.UI) { RepaintManager.setCurrentManager(originalManager) }
    }

    assertThat(regions).containsExactly(layout.image)
  }

  @Test
  fun `animation of an image stops when the image leaves the pane`(): Unit = timeoutRunBlocking {
    val source = AnimatedImageSource(16, 16)
    val layout = renderImage(Dimension(16, 16), image = Toolkit.getDefaultToolkit().createImage(source))

    withContext(Dispatchers.UI) { layout.pane.text = "<html><body>no image</body></html>" }
    // The frame updates block until the view handles them on the EDT.
    withContext(Dispatchers.Default) { source.newPixels() }

    assertThat(source.consumers).isEmpty()
  }

  @Test
  fun `resized fragment of an image that left the pane does not restart the animation`(): Unit = timeoutRunBlocking {
    val source = AnimatedImageSource(400, 200)
    val layout = renderImage(Dimension(400, 200), paneWidth = 120, image = Toolkit.getDefaultToolkit().createImage(source))
    assertThat(layout.imageView).isNotInstanceOf(ResizingHtmlImageView::class.java)
    withContext(Dispatchers.UI) { layout.pane.text = "<html><body>no image</body></html>" }
    withContext(Dispatchers.Default) { source.newPixels() }
    assertThat(source.consumers).isEmpty()

    withContext(Dispatchers.UI) {
      val graphics = BufferedImage(layout.pane.width, layout.pane.height, BufferedImage.TYPE_INT_ARGB).createGraphics()
      try {
        layout.imageView.paint(graphics, layout.image)
      }
      finally {
        graphics.dispose()
      }
    }

    assertThat(source.consumers).isEmpty()
  }

  private suspend fun awaitFirstFrame(image: Image) {
    val frame = CompletableDeferred<Unit>()
    val toolkit = Toolkit.getDefaultToolkit()
    val observer = ImageObserver { _, flags, _, _, _, _ ->
      if (flags and ImageObserver.FRAMEBITS != 0) frame.complete(Unit)
      !frame.isCompleted
    }
    toolkit.prepareImage(image, -1, -1, observer)
    if (toolkit.checkImage(image, -1, -1, null) and ImageObserver.FRAMEBITS != 0) frame.complete(Unit)
    frame.await()
  }

  private suspend fun renderImage(
    imageSize: Dimension, paneWidth: Int = 400, attributes: String = "", image: Image? = null,
    afterFirstLayout: ((JEditorPane) -> Unit)? = null,
    body: (String) -> String = { "<p>before $it after</p>" },
    createPane: (AsyncHtmlImageLoader) -> JEditorPane = ::createSimpleHtmlPane,
  ): Layout {
    val requested = CompletableDeferred<Unit>()
    val imageLoader = AsyncHtmlImageLoader { _, _ ->
      requested.complete(Unit)
      image ?: BufferedImage(imageSize.width, imageSize.height, BufferedImage.TYPE_INT_ARGB)
    }
    val pane = withContext(Dispatchers.UI) {
      createPane(imageLoader).apply {
        text = "<html><body>${body("<img src='https://example.invalid/image.png' $attributes>")}</body></html>"
        size = Dimension(paneWidth, 1000)
        render()
      }
    }
    requested.await()

    return withContext(Dispatchers.UI) {
      pane.render()
      afterFirstLayout?.let {
        it(pane)
        pane.render()
      }
      var imageView: View? = null
      var imageBounds: Rectangle? = null
      var imageRowTop = 0
      val baselines = ArrayList<Int>()
      val textTops = ArrayList<Int>()
      fun visit(view: View, allocation: Shape, parentTop: Int) {
        if (view.element.name == "img") {
          imageView = view
          imageBounds = allocation.bounds
          imageRowTop = parentTop
        }
        if (view is GlyphView) {
          val text = view.document.getText(view.startOffset, minOf(view.endOffset, view.document.length) - view.startOffset)
          if (text.contains("before") || text.contains("after")) {
            baselines.add(allocation.bounds.y + pane.getFontMetrics(view.font).ascent)
            textTops.add(allocation.bounds.y)
          }
        }
        for (index in 0 until view.viewCount) {
          view.getChildAllocation(index, allocation)?.let { visit(view.getView(index), it, allocation.bounds.y) }
        }
      }
      visit(pane.ui.getRootView(pane), Rectangle(pane.width, pane.height), 0)
      Layout(pane, checkNotNull(imageView), checkNotNull(imageBounds), imageRowTop, baselines, textTops)
    }
  }

  private fun createSimpleHtmlPane(imageLoader: AsyncHtmlImageLoader): JEditorPane =
    SimpleHtmlPane(
      additionalStyleSheet = StyleSheet().apply { addRule("img.badge { vertical-align: middle; }") },
      addBrowserListener = false,
      customImageLoader = imageLoader,
    )

  private fun createPaneWithoutWordWrap(imageLoader: AsyncHtmlImageLoader): JEditorPane =
    JEditorPane().apply {
      editorKit = HTMLEditorKitBuilder().withViewFactoryExtensions(HtmlEditorPaneUtil.IMAGES_EXTENSION).build()
      document.putProperty(AsyncHtmlImageLoader.KEY, imageLoader)
    }

  private fun JEditorPane.render() {
    val graphics = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).createGraphics()
    try {
      ui.getRootView(this).setSize(width.toFloat(), height.toFloat())
      paint(graphics)
    }
    finally {
      graphics.dispose()
    }
  }

  private data class Layout(
    val pane: JEditorPane, val imageView: View, val image: Rectangle, val imageRowTop: Int, val textBaselines: List<Int>,
    val textTops: List<Int>,
  )

  /**
   * An image animates while it consumes the frames of its source
   */
  private class AnimatedImageSource(width: Int, height: Int) : MemoryImageSource(width, height, IntArray(width * height), 0, width) {
    val consumers: MutableSet<ImageConsumer> = ConcurrentHashMap.newKeySet()

    init {
      setAnimated(true)
    }

    override fun addConsumer(ic: ImageConsumer) {
      consumers.add(ic)
      super.addConsumer(ic)
    }

    override fun removeConsumer(ic: ImageConsumer) {
      super.removeConsumer(ic)
      consumers.remove(ic)
    }
  }
}
