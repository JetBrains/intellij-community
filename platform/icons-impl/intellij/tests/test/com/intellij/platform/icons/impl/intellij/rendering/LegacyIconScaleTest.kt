// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.UI
import com.intellij.openapi.util.IconLoader
import com.intellij.platform.icons.design.BlendMode
import com.intellij.platform.icons.design.px
import com.intellij.platform.icons.design.sRGB
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.intellij.IntelliJIconManagerExtension
import com.intellij.platform.icons.impl.intellij.rendering.images.AwtImageResource
import com.intellij.platform.icons.impl.intellij.rendering.images.IntelliJImageResource
import com.intellij.platform.icons.impl.intellij.rendering.images.LegacyIconImageResourceHolder
import com.intellij.platform.icons.impl.layers.SwingIconLayer
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.tintColor
import com.intellij.platform.icons.rendering.ThemeContext
import com.intellij.platform.icons.scale.factor
import com.intellij.platform.icons.scale.fitArea
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.BadgeRectProvider
import com.intellij.ui.DeferredIcon
import com.intellij.ui.DeferredIconListener
import com.intellij.ui.IconDeferrer
import com.intellij.ui.JreHiDpiUtil
import com.intellij.ui.LayeredIcon
import com.intellij.ui.RetrievableIcon
import com.intellij.ui.RowIcon
import com.intellij.ui.icons.IconReplacer
import com.intellij.ui.icons.IconWrapperWithToolTipComposite
import com.intellij.ui.icons.TextHoledIcon
import com.intellij.ui.icons.TextIcon
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.ImageUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.awt.Color
import java.awt.Component
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.geom.Ellipse2D
import java.awt.image.BufferedImage
import java.lang.ref.Reference
import javax.swing.Icon
import javax.swing.JComponent
import javax.swing.JLabel
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * A legacy icon that is no `CachedImageIcon` paints at the pixel scale of the renderer, as the scaled legacy icon paints.
 * The renderer does not stretch the image of the icon at its own size.
 *
 * Test artwork (iconsTest/scale): `circle.svg` 16x16 with a red circle of the radius 5 at the middle. Its edge has
 * pixels with a partial alpha, so a stretched image is different from a sharp one.
 */
@TestApplication
class LegacyIconScaleTest {
  @JvmField
  @RegisterExtension
  val iconManagers: IntelliJIconManagerExtension = IntelliJIconManagerExtension(legacyIconLoader = true)

  private var previousJreHiDpi: Boolean? = null
  private val classLoader: ClassLoader = LegacyIconScaleTest::class.java.classLoader

  @BeforeEach
  fun setUp() {
    previousJreHiDpi = JreHiDpiUtil.test_jreHiDPI().get()
  }

  @AfterEach
  fun tearDown() {
    JreHiDpiUtil.test_jreHiDPI().set(previousJreHiDpi)
  }

  /**
   * A factor of the whole icon scales a `LayeredIcon` as `LayeredIcon.scale` does. At the density 1 the device scale is 1
   * in both JRE HiDPI modes, so one mode covers both.
   */
  @Test
  fun `a layered icon with a factor paints as the scaled layered icon`() {
    val layered = layered()
    val icon = SwingIcon(legacyDescriptor(layered), factor(1.5f))

    assertEquals(24 to 24, icon.iconWidth to icon.iconHeight)
    assertSameImage(paint(layered.scale(1.5f), 1.0), paint(icon, 1.0), "the layered icon")
  }

  /** A graphics with the scale 1.5 paints a `LayeredIcon` as `LayeredIcon.scale` does, without the JRE HiDPI mode. */
  @Test
  fun `a layered icon at the density 1_5 without the JRE HiDPI mode paints as the scaled layered icon`() {
    assertLayeredIconAtDensity1_5(jreHiDpi = false)
  }

  /** A graphics with the scale 1.5 paints a `LayeredIcon` as `LayeredIcon.scale` does, in the JRE HiDPI mode. */
  @Test
  fun `a layered icon at the density 1_5 in the JRE HiDPI mode paints as the scaled layered icon`() {
    assertLayeredIconAtDensity1_5(jreHiDpi = true)
  }

  /**
   * The density 2, the factor 1.25 and the IDE zoom 1.5 multiply. The `LayeredIcon` is 24x24 at the zoom, so it paints
   * 30x30 logical pixels, that is 60x60 pixels, as the scaled layered icon does.
   */
  @Test
  fun `a layered icon at the density 2 with a factor and the IDE zoom paints as the scaled layered icon`() {
    JreHiDpiUtil.test_jreHiDPI().set(false)
    withZoom(1.5f) {
      val layered = layered()
      val icon = SwingIcon(legacyDescriptor(layered), factor(1.25f))

      assertEquals(30 to 30, icon.iconWidth to icon.iconHeight)
      assertSameImage(paint(layered.scale(1.25f), 2.0), paint(icon, 2.0), "the layered icon at the zoom 1.5")
    }
  }

  /** An icon that is not scalable paints its vector content in a scaled graphics, as Swing paints it at that scale. */
  @Test
  fun `a custom icon with a factor paints its content at the scale`() {
    JreHiDpiUtil.test_jreHiDPI().set(false)
    val icon = SwingIcon(legacyDescriptor(CIRCLE_ICON), factor(1.5f))

    assertEquals(24 to 24, icon.iconWidth to icon.iconHeight)
    assertSameImage(paint(CIRCLE_ICON, 1.5), paint(icon, 1.0), "the custom icon")
  }

  /**
   * `TextIcon.scale` changes the icon in place. So the renderer does not scale it: each paint has the same size, and the
   * shared icon keeps its scale.
   */
  @Test
  fun `a text icon keeps its size and its scale over repaints`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      JreHiDpiUtil.test_jreHiDPI().set(false)
      val text = TextIcon("42", JLabel(), 11f)
      val width = text.iconWidth
      val height = text.iconHeight
      val icon = SwingIcon(legacyDescriptor(text), factor(1.5f))

      val first = paint(icon, 1.0)
      val second = paint(icon, 1.0)
      val third = paint(icon, 1.0)

      assertEquals(1f, text.scale, "the scale of the text icon")
      assertEquals(width to height, text.iconWidth to text.iconHeight, "the size of the text icon")
      assertSameImage(first, second, "the second paint")
      assertSameImage(first, third, "the third paint")
    }
  }

  /** `TextHoledIcon.scale` throws, because its copy is not implemented. The renderer paints it without a scale. */
  @Test
  fun `a text holed icon with a factor paints`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      JreHiDpiUtil.test_jreHiDPI().set(false)
      val holed = TextHoledIcon(CIRCLE_ICON, "2", 8f, Color.BLUE, BadgeRectProvider(top = 0.45, left = 0.75, right = 1.2, bottom = 1.2))
      val icon = SwingIcon(legacyDescriptor(holed), factor(1.5f))

      val image = paint(icon, 1.0)

      assertEquals((holed.iconWidth * 1.5).roundToInt() to (holed.iconHeight * 1.5).roundToInt(), image.width to image.height)
      assertTrue(countOpaque(image) > 0, "the text holed icon paints nothing")
    }
  }

  /**
   * `DeferredIconImpl.scale` gives a copy with the placeholder. So the renderer paints a finished deferred icon without a
   * scale, and the layered icon that it evaluated to stays.
   */
  @Test
  fun `a finished deferred icon with a layered icon paints as the scaled layered icon`(): Unit = timeoutRunBlocking {
    val layered = layered()
    val deferred = IconDeferrer.getInstance().deferAsync(OvalIcon(16, Color.BLUE), Any()) { layered } as DeferredIcon
    // the paint starts the evaluation
    withContext(Dispatchers.UI) { paint(deferred, 1.0) }
    while (!withContext(Dispatchers.UI) { deferred.isDone }) {
      delay(10.milliseconds)
    }

    withContext(Dispatchers.UI) {
      JreHiDpiUtil.test_jreHiDPI().set(false)
      val icon = SwingIcon(legacyDescriptor(deferred), factor(1.5f))

      assertSameImage(paint(layered.scale(1.5f), 1.0), paint(icon, 1.0), "the finished deferred icon")
      assertTrue(deferred.isDone, "the deferred icon is done")
    }
  }

  /**
   * A color filter applies to the image at the pixel scale. A filtered icon ignores the scale of the graphics, so the
   * filter does not apply to the icon.
   */
  @Test
  fun `a tinted custom icon with a factor paints its content at the scale`() {
    JreHiDpiUtil.test_jreHiDPI().set(false)
    val modifier = IconModifier.tintColor(sRGB("#0000FF"), BlendMode.SrcIn)
    val icon = SwingIcon(DefaultLayeredIconDescriptor(listOf(SwingIconLayer(CIRCLE_ICON, modifier))), factor(1.5f))

    assertSameImage(paint(OvalIcon(16, Color.BLUE), 1.5), paint(icon, 1.0), "the tinted custom icon")
  }

  /**
   * A 9x9 icon in 16x16 pixels at the density 1.5 in the JRE HiDPI mode: the image has the 16x16 pixels that the renderer
   * draws, so the renderer does not resample it. The icon paints at the scale 16 / 9.
   */
  @Test
  fun `a 9x9 icon fit to 16x16 pixels has an image of 16x16 pixels`() {
    JreHiDpiUtil.test_jreHiDPI().set(true)
    val oval = OvalIcon(9)

    val image = image(oval, density = 1.5f, pixels = 16)

    assertEquals(16 to 16, image.width to image.height)
    assertSameImage(rasterize(oval, 16), image, "the 9x9 icon")
  }

  /**
   * A 17x17 icon at the density 1.5 measures 25.5 pixels, and the layout rounds that to 26. The icon paints 26x26 pixels
   * at the scale 26 / 17.
   */
  @Test
  fun `a 17x17 icon at the density 1_5 paints the pixels of its layout`() {
    JreHiDpiUtil.test_jreHiDPI().set(true)
    val oval = OvalIcon(17)
    val icon = SwingIcon(legacyDescriptor(oval))

    assertEquals(17 to 17, icon.iconWidth to icon.iconHeight)
    assertSameImage(rasterize(oval, 26), paint(icon, 1.5), "the 17x17 icon")
  }

  /**
   * `IconUtil.tooltipOnlyIfComposite` wraps an icon in an `IconWrapperWithToolTipComposite`, which adds a tooltip only.
   * The renderer finds the deferred icon in it. So the icon takes the size of the evaluated icon.
   */
  @Test
  fun `a deferred icon in a composite tooltip wrapper takes the size of its result`(): Unit = timeoutRunBlocking {
    val deferred = IconDeferrer.getInstance().deferAsync(OvalIcon(16), Any()) { OvalIcon(24) }
    val icon = SwingIcon(legacyDescriptor(IconWrapperWithToolTipComposite(deferred)))
    // the paint starts the evaluation
    withContext(Dispatchers.UI) {
      assertEquals(16, icon.iconWidth, "the size of the placeholder")
      paint(icon, 1.0)
    }
    while (withContext(Dispatchers.UI) { icon.iconWidth } != 24) {
      delay(10.milliseconds)
    }
  }

  /**
   * A `LayeredIcon` reads its size again when a deferred icon in it is done. The renderer finds the deferred icon in
   * the layered icon, so the icon takes the size of the evaluated icon.
   */
  @Test
  fun `a deferred icon in a layered icon takes the size of its result`(): Unit = timeoutRunBlocking {
    val deferred = IconDeferrer.getInstance().deferAsync(OvalIcon(16), Any()) { OvalIcon(24) }
    val icon = SwingIcon(legacyDescriptor(LayeredIcon.layeredIcon(arrayOf(deferred))))
    withContext(Dispatchers.UI) {
      assertEquals(16, icon.iconWidth, "the size of the placeholder")
      paint(icon, 1.0)
    }
    while (withContext(Dispatchers.UI) { icon.iconWidth } != 24) {
      delay(10.milliseconds)
    }
  }

  /**
   * A deferred icon can give a result that contains another deferred icon. The renderer finds the inner icon after the
   * evaluation of the outer icon, and waits for it too. So the icon takes the size of the last result.
   */
  @Test
  fun `a deferred icon in the result of a deferred icon takes the size of its result`(): Unit = timeoutRunBlocking {
    val inner = ManualDeferredIcon(OvalIcon(16))
    val outer = ManualDeferredIcon(OvalIcon(16))
    val icon = SwingIcon(legacyDescriptor(outer))
    val component = repaintingComponent(icon)
    withContext(Dispatchers.UI) { paint(icon, 1.0, component) }
    withContext(Dispatchers.UI) { outer.finish(LayeredIcon.layeredIcon(arrayOf(inner)), notify = true) }
    withContext(Dispatchers.UI) { inner.finish(OvalIcon(20), notify = true) }
    while (withContext(Dispatchers.UI) { icon.iconWidth } != 20) {
      delay(10.milliseconds)
    }
    // `SwingIcon` keeps its components by weak references, so the component must stay reachable until here
    Reference.reachabilityFence(component)
  }

  /**
   * A `RowIcon` reads its size again also when a deferred icon in the result of a deferred icon in it is done. So the
   * legacy row icon and the icon take the size of the last result.
   */
  @Test
  fun `a deferred icon in the result of a deferred icon in a row icon takes the size of its result`(): Unit = timeoutRunBlocking {
    val inner = ManualDeferredIcon(OvalIcon(16))
    val outer = ManualDeferredIcon(OvalIcon(16))
    val row = RowIcon(outer, OvalIcon(8))
    val icon = SwingIcon(legacyDescriptor(row))
    val component = repaintingComponent(icon)
    withContext(Dispatchers.UI) {
      assertEquals(24, icon.iconWidth, "the size of the placeholder")
      paint(icon, 1.0, component)
    }
    withContext(Dispatchers.UI) { outer.finish(LayeredIcon.layeredIcon(arrayOf(inner)), notify = true) }
    withContext(Dispatchers.UI) { inner.finish(OvalIcon(20), notify = true) }
    withContext(Dispatchers.UI) { assertEquals(28, row.iconWidth, "the size of the legacy row icon") }
    while (withContext(Dispatchers.UI) { icon.iconWidth } != 28) {
      delay(10.milliseconds)
    }
    Reference.reachabilityFence(component)
  }

  /**
   * The icon reads its size off the EDT first, where the walk cannot go into the result of an evaluated deferred icon.
   * The renderer walks again on the EDT, so it finds the deferred icon in that result and takes the size of its result.
   */
  @Test
  fun `a deferred icon in an evaluated result found after a size read off the EDT takes the size of its result`(): Unit =
    timeoutRunBlocking {
      val inner = ManualDeferredIcon(OvalIcon(16))
      val outer = ManualDeferredIcon(OvalIcon(16))
      withContext(Dispatchers.UI) { outer.finish(LayeredIcon.layeredIcon(arrayOf(inner))) }
      val icon = SwingIcon(legacyDescriptor(outer))
      assertEquals(16, icon.iconWidth, "the size read off the EDT")
      val component = repaintingComponent(icon)
      withContext(Dispatchers.UI) { paint(icon, 1.0, component) }
      withContext(Dispatchers.UI) { inner.finish(OvalIcon(20), notify = true) }
      while (withContext(Dispatchers.UI) { icon.iconWidth } != 20) {
        delay(10.milliseconds)
      }
      Reference.reachabilityFence(component)
    }

  /**
   * An evaluated deferred icon can give another deferred icon, also through a tooltip wrapper. A `RowIcon` reads its
   * size again when that icon is evaluated.
   */
  @Test
  fun `a row icon reads its size again when the deferred result of a deferred icon is evaluated`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val direct = ManualDeferredIcon(OvalIcon(16))
      val directOuter = ManualDeferredIcon(OvalIcon(16))
      val wrapped = ManualDeferredIcon(OvalIcon(16))
      val wrappedOuter = ManualDeferredIcon(OvalIcon(16))
      val row = RowIcon(directOuter, wrappedOuter)
      assertEquals(32, row.iconWidth, "the size of the placeholders")
      directOuter.finish(direct)
      wrappedOuter.finish(IconWrapperWithToolTipComposite(wrapped))
      assertEquals(32, row.iconWidth, "the size before the inner icons are evaluated")
      direct.finish(OvalIcon(20))
      wrapped.finish(OvalIcon(24))
      assertEquals(44, row.iconWidth, "the size of the results")
    }
  }

  /**
   * A custom icon whose logical size follows the IDE zoom, painted off the EDT after the zoom changes from 2 to 1. The
   * image and the layout of a paint off the EDT come from one read of the icon. So the icon paints 16x16 pixels of the
   * oval at the zoom 1, not a 32x32 image of the zoom 2 scaled down.
   */
  @Test
  fun `a paint off the EDT after a zoom change takes the image and the layout of the new zoom`(): Unit = timeoutRunBlocking {
    val previousZoom = JBUIScale.scale(1f)
    try {
      JBUIScale.setUserScaleFactorForTest(2f)
      val custom = ZoomedOvalIcon(16)
      val icon = SwingIcon(legacyDescriptor(custom))
      withContext(Dispatchers.UI) { paint(icon, 1.0) }
      JBUIScale.setUserScaleFactorForTest(1f)

      assertSameImage(paint(custom, 1.0), paint(icon, 1.0), "the icon painted off the EDT at the zoom 1")
    }
    finally {
      JBUIScale.setUserScaleFactorForTest(previousZoom)
    }
  }

  /**
   * An evaluated deferred icon can give a pending deferred icon with a placeholder of another size. The pending inner
   * icon has its own bit in the deferred mask, so the `RowIcon` reads its size again when the outer icon is evaluated.
   */
  @Test
  fun `a row icon reads its size again when a deferred icon gives a pending deferred icon`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val inner = ManualDeferredIcon(OvalIcon(24))
      val outer = ManualDeferredIcon(OvalIcon(16))
      val row = RowIcon(outer)
      assertEquals(16, row.iconWidth, "the size of the outer placeholder")
      outer.finish(inner)
      assertEquals(24, row.iconWidth, "the size of the inner placeholder")
    }
  }

  /**
   * The deferred mask of a `RowIcon` counts the deferred icons in each evaluated result from 0. So six evaluated
   * results do not overflow the 32 bits of the mask, and the last deferred icon still changes the size.
   */
  @Test
  fun `a row icon with six evaluated deferred results reads its size again for the last one`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.UI) {
      val inners = List(6) { ManualDeferredIcon(OvalIcon(16)) }
      val outers = inners.map { inner -> ManualDeferredIcon(OvalIcon(16)).also { it.finish(LayeredIcon.layeredIcon(arrayOf(inner))) } }
      val row = RowIcon(*outers.toTypedArray())
      assertEquals(96, row.iconWidth, "the size of the placeholders")
      inners.last().finish(OvalIcon(20))
      assertEquals(100, row.iconWidth, "the size after the last inner icon")
    }
  }

  /**
   * The renderer waits on the UI thread for the evaluation of a deferred icon. The icon can get done before the wait
   * subscribes to the notification. The wait then sees that the icon is done, and the icon takes the size of the result.
   */
  @Test
  fun `a deferred icon that gets done before the wait subscribes takes the size of its result`(): Unit = timeoutRunBlocking {
    val deferred = ManualDeferredIcon(OvalIcon(16))
    val icon = SwingIcon(legacyDescriptor(deferred))
    withContext(Dispatchers.UI) {
      // the paint starts the wait, which subscribes in a later event of the UI thread
      paint(icon, 1.0)
      // the icon gets done before that event, and the wait does not get the notification
      deferred.finish(OvalIcon(24))
    }
    while (withContext(Dispatchers.UI) { icon.iconWidth } != 24) {
      delay(10.milliseconds)
    }
  }

  private fun assertLayeredIconAtDensity1_5(jreHiDpi: Boolean) {
    JreHiDpiUtil.test_jreHiDPI().set(jreHiDpi)
    val layered = layered()
    val icon = SwingIcon(legacyDescriptor(layered))

    assertEquals(16 to 16, icon.iconWidth to icon.iconHeight)
    assertSameImage(paint(layered.scale(1.5f), 1.0), paint(icon, 1.5), "the layered icon")
  }

  private fun layered(): LayeredIcon = LayeredIcon.layeredIcon(arrayOf(IconLoader.getIcon(CIRCLE, classLoader)))

  private fun legacyDescriptor(icon: Icon) = DefaultLayeredIconDescriptor(listOf(SwingIconLayer(icon, IconModifier)))

  /** The image of [icon] that the renderer draws into [pixels] x [pixels] at [density], as `SwingLayerPaintingContext` gets it. */
  private fun image(icon: Icon, density: Float, pixels: Int): BufferedImage {
    val resource = IntelliJImageResource(LegacyIconImageResourceHolder(icon), theme = ThemeContext.None).scale(density, fitArea(pixels.px, pixels.px))
    return ImageUtil.toBufferedImage((resource as AwtImageResource).image)
  }

  /** [icon] painted in a graphics with the scale of [pixels] over its size, into an image of [pixels] x [pixels]. */
  private fun rasterize(icon: Icon, pixels: Int): BufferedImage {
    val image = BufferedImage(pixels, pixels, BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.scale(pixels.toDouble() / icon.iconWidth, pixels.toDouble() / icon.iconHeight)
      icon.paintIcon(null, g, 0, 0)
    }
    finally {
      g.dispose()
    }
    return image
  }

  /**
   * A component that paints [icon] on each repaint, as a shown component paints it in its next frame. An update of a
   * `SwingIcon` repaints the components that painted it, so the next render of the icon runs.
   */
  private fun repaintingComponent(icon: Icon): JComponent = object : JComponent() {
    override fun repaint(tm: Long, x: Int, y: Int, width: Int, height: Int) {
      paint(icon, 1.0, this)
    }
  }

  /** [icon] painted in a graphics with the scale [scale], into an image of the scaled size of the icon. */
  private fun paint(icon: Icon, scale: Double, component: Component? = null): BufferedImage {
    // the device pixels are rounded, as the layout of an icon rounds them
    val image = BufferedImage((icon.iconWidth * scale).roundToInt(), (icon.iconHeight * scale).roundToInt(), BufferedImage.TYPE_INT_ARGB)
    val g = image.createGraphics()
    try {
      g.scale(scale, scale)
      icon.paintIcon(component, g, 0, 0)
    }
    finally {
      g.dispose()
    }
    return image
  }

  private fun countOpaque(image: BufferedImage): Int =
    (0 until image.height).sumOf { y -> (0 until image.width).count { x -> (image.getRGB(x, y) ushr 24) != 0 } }

  /**
   * [actual] has the size of [expected], and each channel of each pixel differs by [TOLERANCE] at most. [expected] must
   * have pixels with a partial alpha, else a stretched image can be equal to it.
   */
  private fun assertSameImage(expected: BufferedImage, actual: BufferedImage, label: String) {
    assertEquals(expected.width to expected.height, actual.width to actual.height, "$label: the size of the image")
    var partial = 0
    var maxDifference = 0
    for (y in 0 until expected.height) {
      for (x in 0 until expected.width) {
        val e = expected.getRGB(x, y)
        val a = actual.getRGB(x, y)
        if ((e ushr 24) in 1..254) partial++
        for (shift in listOf(0, 8, 16, 24)) {
          maxDifference = maxOf(maxDifference, abs(((e ushr shift) and 0xFF) - ((a ushr shift) and 0xFF)))
        }
      }
    }
    assertTrue(partial > 0, "$label: the expected image has no pixel with a partial alpha")
    assertTrue(maxDifference <= TOLERANCE, "$label: a channel differs by $maxDifference")
  }

  /**
   * A [size] x [size] icon that paints an oval of [color] at the middle, with antialiasing. At the size 16, it is a circle
   * of the radius 5.
   */
  private class OvalIcon(private val size: Int, private val color: Color = Color.RED) : Icon {
    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
      val g2d = g.create() as Graphics2D
      try {
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2d.color = color
        g2d.fill(Ellipse2D.Double(x + size * 3.0 / 16, y + size * 3.0 / 16, size * 10.0 / 16, size * 10.0 / 16))
      }
      finally {
        g2d.dispose()
      }
    }

    override fun getIconWidth(): Int = size

    override fun getIconHeight(): Int = size
  }

  /** An oval of [size] logical pixels at the zoom 1, which grows with the IDE zoom, as a custom icon of a plugin can. */
  private class ZoomedOvalIcon(private val size: Int) : Icon {
    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) {
      val g2d = g.create() as Graphics2D
      try {
        g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2d.color = Color.RED
        g2d.fill(Ellipse2D.Double(x.toDouble(), y.toDouble(), iconWidth.toDouble(), iconHeight.toDouble()))
      }
      finally {
        g2d.dispose()
      }
    }

    override fun getIconWidth(): Int = JBUIScale.scale(size)

    override fun getIconHeight(): Int = JBUIScale.scale(size)
  }

  /**
   * A deferred icon that paints [current]. [finish] makes it done with a result. It sends the notification only if
   * `notify` is `true`, as `DeferredIconImpl` sends it.
   */
  private class ManualDeferredIcon(override val baseIcon: Icon) : DeferredIcon, RetrievableIcon {
    private var current: Icon = baseIcon

    override var isDone: Boolean = false
      private set

    fun finish(result: Icon, notify: Boolean = false) {
      current = result
      isDone = true
      if (notify) {
        ApplicationManager.getApplication().messageBus.syncPublisher(DeferredIconListener.TOPIC).evaluated(this, result)
      }
    }

    override fun retrieveIcon(): Icon = current

    override fun replaceBy(replacer: IconReplacer): Icon = this

    override fun evaluate(): Icon = current

    override fun notifyPaint(c: Component, x: Int, y: Int) = Unit

    override fun getModificationCount(): Long = if (isDone) 1 else 0

    override fun paintIcon(c: Component?, g: Graphics, x: Int, y: Int) = current.paintIcon(c, g, x, y)

    override fun getIconWidth(): Int = current.iconWidth

    override fun getIconHeight(): Int = current.iconHeight
  }

  private companion object {
    const val CIRCLE = "iconsTest/scale/circle.svg"
    const val TOLERANCE = 2
    val CIRCLE_ICON: Icon = OvalIcon(16)
  }
}
