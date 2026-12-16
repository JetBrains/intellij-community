// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.collaboration.ui.html

import com.intellij.icons.AllIcons
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.JBImageToolkit
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.StartupUiUtil
import com.intellij.util.ui.html.getImageVerticalAlignment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.Container
import java.awt.Dimension
import java.awt.Graphics
import java.awt.Image
import java.awt.Rectangle
import java.awt.Shape
import java.awt.image.BufferedImage
import java.awt.image.ImageObserver
import java.net.URL
import java.util.Base64
import javax.swing.Icon
import javax.swing.event.DocumentEvent
import javax.swing.text.AttributeSet
import javax.swing.text.BadLocationException
import javax.swing.text.Element
import javax.swing.text.FlowView
import javax.swing.text.Position
import javax.swing.text.View
import javax.swing.text.ViewFactory
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLDocument
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.properties.Delegates.observable

private val loadingIcon: Icon
  get() = AllIcons.Process.Step_passive

private val notLoadedIcon: Icon
  get() = AllIcons.FileTypes.Image

private const val MAX_IMAGE_HEIGHT = 500

/**
 * Custom image view to be used with [com.intellij.util.ui.ExtendableHTMLViewFactory]
 *
 * Images are automatically resized to fit the panel width
 *
 * Image loading can be customized via [AsyncHtmlImageLoader.KEY] property in a document
 */
//TODO: handle HTML props - h/vspace, h/valign
//TODO: handle CSS props - max-width/height to control the resize behavior
internal class ResizingHtmlImageView(element: Element) : View(element) {

  private var _loader: ImageLoader? = null
    set(value) {
      field?.cancel()
      field = value
    }
  private val loader: ImageLoader
    get() = _loader ?: run {
      createImageLoader().also {
        _loader = it
      }
    }

  private var cachedContainer: Container? = null
  private var cachedAttributes: AttributeSet? = null
  private var lastPaintedRectangle: Rectangle? = null

  override fun getPreferredSpan(axis: Int): Float =
    when (val state = loader.state) {
      ImageLoader.State.NotLoaded -> notLoadedIcon.getSpan(axis)
      ImageLoader.State.Loading -> loadingIcon.getSpan(axis)
      is ImageLoader.State.Loaded -> state.dimension.getSpan(axis)
    }.toFloat()

  /**
   * An image can always shrink
   */
  override fun getMinimumSpan(axis: Int): Float = 0f

  /**
   * A loaded image forces a break when it is wider than [len] or above the height limit.
   * Then [breakView] scales the image down or moves it to the next row.
   * Otherwise, the image is a potential break spot.
   */
  override fun getBreakWeight(axis: Int, pos: Float, len: Float): Int {
    if (axis != X_AXIS) return BadBreakWeight
    val size = when (val state = loader.state) {
      is ImageLoader.State.Loaded -> state.dimension
      ImageLoader.State.Loading -> null // breakView doesn't break the unloaded image
      ImageLoader.State.NotLoaded -> null
    }
    if (size == null) return BadBreakWeight

    return if (size.width > len || size.height > JBUI.scale(MAX_IMAGE_HEIGHT)) {
      ForcedBreakWeight // always break when the image doesn't fit
    }
    else {
      GoodBreakWeight
    }
  }

  override fun breakView(axis: Int, offset: Int, pos: Float, len: Float): View? {
    val currentLoader = loader
    val state = currentLoader.state
    if (axis == X_AXIS && state is ImageLoader.State.Loaded) {
      val imageWidth = state.dimension.width.toFloat().coerceAtLeast(1f)
      val imageHeight = state.dimension.height.toFloat().coerceAtLeast(1f)

      val maxHeight = JBUI.scale(MAX_IMAGE_HEIGHT).toFloat()
      // Each row is at least as wide as the narrowest row, so a smaller length means that other views come before the image.
      val rowWidth = findFlowView()?.let { flow -> (0 until flow.viewCount).minOfOrNull { flow.getFlowSpan(it) } }?.toFloat() ?: len
      if (len < rowWidth && imageWidth * min(rowWidth / imageWidth, maxHeight / imageHeight).coerceAtMost(1f) > len) {
        // FlowView ends the row before the image, and the image starts the next row.
        return null
      }

      preferenceChanged(null, false, true)
      if (imageWidth <= len && imageHeight <= maxHeight) {
        return SizedImageView(currentLoader, state.image, imageWidth, imageHeight)
      }

      val scale = min(len / imageWidth, maxHeight / imageHeight).coerceAtMost(1f)

      val newWidth = (imageWidth * scale).coerceAtLeast(1f)
      val newHeight = (imageHeight * scale).coerceAtLeast(1f)

      return SizedImageView(currentLoader, state.image, newWidth, newHeight)
    }
    else {
      return this
    }
  }

  override fun getAlignment(axis: Int): Float =
    if (axis == Y_AXIS) getImageVerticalAlignment() else super.getAlignment(axis)

  override fun getAttributes(): AttributeSet =
    cachedAttributes ?: (document as HTMLDocument).styleSheet.getViewAttributes(this).also { cachedAttributes = it }

  override fun paint(g: Graphics, allocation: Shape) {
    val rect = if (allocation is Rectangle) allocation else allocation.bounds
    val currentLoader = loader
    currentLoader.loadImage()
    when (val state = currentLoader.state) {
      ImageLoader.State.NotLoaded -> notLoadedIcon.paintIcon(null, g, rect.x, rect.y)
      ImageLoader.State.Loading -> loadingIcon.paintIcon(null, g, rect.x, rect.y)
      is ImageLoader.State.Loaded -> {
        StartupUiUtil.drawImage(g, state.image, rect, currentLoader)
        lastPaintedRectangle = Rectangle(rect)
      }
    }
  }

  override fun changedUpdate(e: DocumentEvent?, a: Shape?, f: ViewFactory?) {
    cachedAttributes = null
    // ignore if it does not have relevant changes
    if (e?.getChange(element) == null) return
    super.changedUpdate(e, a, f)
    _loader = null
    preferenceChanged(null, true, true)
  }

  override fun setParent(parent: View?) {
    cachedAttributes = null
    super.setParent(parent)
    cachedContainer = parent?.container
    if (parent == null) {
      _loader = null
    }
  }

  override fun modelToView(pos: Int, a: Shape, b: Position.Bias?): Shape {
    if (pos !in startOffset..endOffset) {
      throw BadLocationException(element.toString(), pos)
    }

    val x = a.bounds.x + if (pos == endOffset) a.bounds.width else 0
    return Rectangle(x, a.bounds.y, 0, a.bounds.height)
  }

  override fun viewToModel(x: Float, y: Float, a: Shape, bias: Array<Position.Bias>): Int {
    val right = a.bounds.x + a.bounds.width
    return if (x >= right) {
      bias[0] = Position.Bias.Backward
      endOffset
    }
    else {
      bias[0] = Position.Bias.Forward
      startOffset
    }
  }

  private fun createImageLoader(): ImageLoader {
    val src = element.attributes.getAttribute(HTML.Attribute.SRC) as? String
    val base = (document as HTMLDocument).base
    val asyncLoader = document.getProperty(AsyncHtmlImageLoader.KEY) as? AsyncHtmlImageLoader

    return ImageLoader(
      base, src, asyncLoader,
      attributeWidth = getSizeAttribute(HTML.Attribute.WIDTH),
      attributeHeight = getSizeAttribute(HTML.Attribute.HEIGHT),
    ) { old, new ->
      if (old.layoutKey() != new.layoutKey()) {
        preferenceChanged(null, true, true)
      }
      requestRepaint()
    }
  }

  /**
   * A new frame of a loaded image keeps the layout when the image keeps its size
   */
  private fun ImageLoader.State.layoutKey(): Any = if (this is ImageLoader.State.Loaded) dimension else this

  /**
   * Gives the size in pixels from the `width` or `height` attribute of the image.
   * A percentage or an invalid value gives `null`, so the image keeps its own size on that axis.
   */
  private fun getSizeAttribute(attribute: HTML.Attribute): Int? =
    (element.attributes.getAttribute(attribute) as? String)?.trim()?.removeSuffix("px")?.toIntOrNull()?.takeIf { it > 0 }

  private fun requestRepaint() {
    val rect = lastPaintedRectangle
    if (rect == null) {
      cachedContainer?.repaint(100)
    }
    else {
      cachedContainer?.repaint(rect.x, rect.y, rect.width, rect.height)
    }
  }

  // image should be loaded by this point
  private inner class SizedImageView(
    private val loader: ImageLoader,
    private val image: Image,
    private val width: Float,
    private val height: Float,
  ) : View(element) {

    override fun getPreferredSpan(axis: Int): Float = if (axis == X_AXIS) width else height

    override fun paint(g: Graphics, allocation: Shape) {
      val rect = if (allocation is Rectangle) allocation else allocation.bounds
      StartupUiUtil.drawImage(g, image, rect, loader)
      lastPaintedRectangle = Rectangle(rect)
    }

    override fun getAlignment(axis: Int): Float =
      if (axis == Y_AXIS) getImageVerticalAlignment() else super.getAlignment(axis)

    override fun getAttributes(): AttributeSet = this@ResizingHtmlImageView.attributes

    override fun modelToView(pos: Int, a: Shape, b: Position.Bias?): Shape =
      this@ResizingHtmlImageView.modelToView(pos, a, b)

    override fun viewToModel(x: Float, y: Float, a: Shape, biasReturn: Array<Position.Bias>): Int =
      this@ResizingHtmlImageView.viewToModel(x, y, a, biasReturn)
  }

  private fun findFlowView(): FlowView? {
    var view = parent
    while (view != null && view !is FlowView) view = view.parent
    return view as FlowView?
  }

  private fun Dimension.getSpan(axis: Int): Float = (if (axis == X_AXIS) width else height).toFloat()
  private fun Icon.getSpan(axis: Int): Float = (if (axis == X_AXIS) iconWidth else iconHeight).toFloat()
}

private class ImageLoader(
  private val baseUrl: URL?,
  private val src: String?,
  private val asyncLoader: AsyncHtmlImageLoader?,
  private val attributeWidth: Int?,
  private val attributeHeight: Int?,
  private val onStateChange: (old: State, new: State) -> Unit
) : ImageObserver {

  private var loadingJob: Job? = null

  /**
   * The job of a toolkit image completes when the observer is registered, so the observer cannot check the job
   */
  @Volatile
  private var cancelled = false

  var state: State by observable(State.NotLoaded) { _, old, new ->
    onStateChange(old, new)
  }
    private set

  fun loadImage() {
    if (loadingJob == null) {
      loadingJob = requestImage()
    }
  }

  private fun requestImage(): Job {
    if (src == null) {
      return Job().apply { cancel() }
    }

    try {
      if (src.startsWith("data:image") && src.contains("base64")) {
        val result = Job()
        val base64Image = tryCreateBase64Image(src)
        if (base64Image != null) {
          JBImageToolkit.prepareImage(base64Image, -1, -1, this)
          result.complete()
        }
        else {
          result.cancel()
        }
        return result
      }

      if (asyncLoader != null) {
        return requestImageAsync(asyncLoader, baseUrl, src)
      }
      else {
        val url = baseUrl?.let { URL(it, src) } ?: URL(src)
        return JBImageToolkit.createImage(url).also {
          JBImageToolkit.prepareImage(it, -1, -1, this)
        }.let {
          Job().apply { complete() }
        }
      }
    }
    catch (e: Exception) {
      return Job().apply { completeExceptionally(e) }
    }
  }

  @OptIn(DelicateCoroutinesApi::class)
  private fun requestImageAsync(loader: AsyncHtmlImageLoader, baseUrl: URL?, src: String): Job =
    GlobalScope.launch(Dispatchers.UI + CoroutineName("HTML image requestor")) {
      state = State.Loading
      val image = try {
        loader.load(baseUrl, src)!!
      }
      catch (e: Exception) {
        state = State.NotLoaded
        throw CancellationException("Image loading cancelled", e)
      }
      // A toolkit image that is already loaded does not notify the observer
      if (image is BufferedImage || JBImageToolkit.prepareImage(image, -1, -1, this@ImageLoader)) {
        state = State.Loaded(image, getImageSize(image))
      }
    }

  override fun imageUpdate(img: Image, flags: Int, x: Int, y: Int, width: Int, height: Int): Boolean {
    // A decoder reports each row of a frame, and the view draws only a complete frame
    if (flags and (ImageObserver.WIDTH or ImageObserver.HEIGHT or ImageObserver.FRAMEBITS or ImageObserver.ALLBITS or
                   ImageObserver.ERROR or ImageObserver.ABORT) == 0) {
      return !cancelled
    }
    return invokeAndWaitIfNeeded {
      if (cancelled || loadingJob?.isCancelled != false) false else doUpdate(img, flags)
    }
  }

  private fun doUpdate(img: Image, flags: Int): Boolean {
    if (flags and (ImageObserver.ABORT or ImageObserver.ERROR) != 0) {
      state = State.NotLoaded
      return false
    }

    if (flags and (ImageObserver.FRAMEBITS or ImageObserver.ALLBITS) != 0) {
      val dim = getImageSize(img)
      state = State.Loaded(img, dim)
    }
    else if (state !is State.Loaded) {
      state = State.Loading
    }

    return flags and ImageObserver.ALLBITS == 0
  }

  fun cancel() {
    cancelled = true
    loadingJob?.cancel()
  }

  private fun getImageSize(image: Image): Dimension {
    val scale = image.getProperty(JBImageToolkit.IMAGE_SCALE_PROPERTY, null) as? Double ?: 1.0
    val imageSize = Dimension((ImageUtil.getUserWidth(image) / scale).roundToInt(), (ImageUtil.getUserHeight(image) / scale).roundToInt())
    return applySizeAttributes(imageSize)
  }

  /**
   * Replaces the [imageSize] with the size from the `width` and `height` attributes, as a browser does.
   * With one attribute, the other side keeps the aspect ratio of the image.
   */
  private fun applySizeAttributes(imageSize: Dimension): Dimension {
    val width = attributeWidth
    val height = attributeHeight
    return when {
      width != null && height != null -> Dimension(width, height)
      width != null -> Dimension(width, scaleSide(imageSize.height, imageSize.width, width))
      height != null -> Dimension(scaleSide(imageSize.width, imageSize.height, height), height)
      else -> imageSize
    }
  }

  private fun scaleSide(side: Int, otherSide: Int, newOtherSide: Int): Int =
    if (otherSide > 0) (side.toDouble() * newOtherSide / otherSide).roundToInt() else side

  sealed interface State {
    object NotLoaded : State
    object Loading : State
    class Loaded(val image: Image, val dimension: Dimension) : State
  }
}

// example: "data:image/png;base64,ENCODED_IMAGE_HERE"
private fun tryCreateBase64Image(src: String): Image? {
  val encodedImage = src.split(',').takeIf { it.size == 2 }?.get(1) ?: return null
  val decodedImage = Base64.getDecoder().decode(encodedImage)
  return JBImageToolkit.createImage(decodedImage)
}
