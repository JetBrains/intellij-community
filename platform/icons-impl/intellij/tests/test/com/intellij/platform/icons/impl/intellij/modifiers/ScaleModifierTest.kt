// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.modifiers

import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.ImageResourceLocation
import com.intellij.platform.icons.design.dp
import com.intellij.platform.icons.iconDescriptor
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.design.ScaledIconScale
import com.intellij.platform.icons.impl.intellij.TestIconRendererManager
import com.intellij.platform.icons.impl.intellij.TestPaintingContext
import com.intellij.platform.icons.impl.intellij.TestRenderResult
import com.intellij.platform.icons.impl.intellij.testIcons
import com.intellij.platform.icons.impl.layers.NestedIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.LayerContent
import com.intellij.platform.icons.impl.rendering.layers.LayerLayout
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.impl.rendering.layers.compoundSize
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.scale
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRendererManager
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.scale.factor
import com.intellij.platform.icons.scale.fillArea
import com.intellij.platform.icons.scale.fitArea
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScaleModifierTest {
  @Test
  fun `should properly apply scale modifier with fitArea scale`() {
    testIcons {
      val imgA = testImage(20, 20)

      val result = pretendToRender(
        iconDescriptor {
          row {
            image(imgA, modifier = IconModifier.scale(fitArea(25.dp, 25.dp)))
          }
        }
      )

      result.assertSize(25,25)
      result.assertImage(0, 0, 25, 25, imgA)
    }
  }

  @Test
  fun `should properly apply scale modifier with factor scale`() {
    testIcons {
      val imgA = testImage(20, 20)

      val result = pretendToRender(
        iconDescriptor {
          row {
            image(imgA, modifier = IconModifier.scale(factor(2.0f)))
          }
        }
      )

      result.assertSize(40,40)
      result.assertImage(0, 0, 40, 40, imgA)
    }
  }

  @Test
  fun `a fitArea that may not upscale keeps smaller content at its size and shrinks larger content`() {
    testIcons {
      val small = testImage(16, 16)
      val large = testImage(36, 36)

      val smallResult = pretendToRender(
        iconDescriptor { image(small, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, upscale = false))) }
      )
      smallResult.assertSize(16, 16)
      smallResult.assertImage(0, 0, 16, 16, small)

      val largeResult = pretendToRender(
        iconDescriptor { image(large, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, upscale = false))) }
      )
      largeResult.assertSize(18, 18)
      largeResult.assertImage(0, 0, 18, 18, large)
    }
  }

  @Test
  fun `a fitArea that may not downscale enlarges smaller content and keeps larger content at its size`() {
    testIcons {
      val small = testImage(9, 9)
      val large = testImage(36, 36)

      val smallResult = pretendToRender(
        iconDescriptor { image(small, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, downscale = false))) }
      )
      smallResult.assertSize(18, 18)

      val largeResult = pretendToRender(
        iconDescriptor { image(large, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, downscale = false))) }
      )
      largeResult.assertSize(36, 36)
    }
  }

  @Test
  fun `a fitArea that may not upscale fits the content also inside a nested icon`() {
    testIcons {
      val large = testImage(36, 36)
      val fitted = iconDescriptor { image(large, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, upscale = false))) }

      // e.g. the disabled variant of an action icon, which wraps the icon in a nested layer
      val result = pretendToRender(iconDescriptor { icon(fitted) })

      result.assertSize(18, 18)
      result.assertImage(0, 0, 18, 18, large)
    }
  }

  @Test
  fun `a fitArea that may not upscale fits the content also inside a row`() {
    testIcons {
      val large = testImage(36, 36)
      val small = testImage(16, 16)

      val result = pretendToRender(
        iconDescriptor {
          row {
            image(large, modifier = IconModifier.scale(fitArea(18.dp, 18.dp, upscale = false)))
            image(small)
          }
        }
      )

      result.assertSize(18 + 16, 18)
    }
  }

  @Test
  fun `a row with a fractional factor measures the offsets that it paints`() {
    testIcons {
      val a = testImage(15, 15)
      val b = testImage(15, 15)

      val result = pretendToRender(iconDescriptor { row(IconModifier.scale(factor(1.5f))) { image(a); image(b) } })

      result.assertSize(46, 23)
      result.assertImage(0, 0, 23, 23, a)
      result.assertImage(23, 0, 23, 23, b)
    }
  }

  /** The case of the IDE zoom 1.25, and the case of the density 1.25. */
  @Test
  fun `a row with a factor measures its boxes at a fractional zoom`() {
    testIcons {
      val a = testImage(13, 13)
      val b = testImage(13, 13)
      val descriptor = iconDescriptor { row(IconModifier.scale(factor(2f))) { box { image(a) }; box { image(b) } } }

      val zoomed = pretendToRender(descriptor, zoom = 1.25f)
      zoomed.assertSize(66, 33)
      zoomed.assertImage(0, 0, 33, 33, a)
      zoomed.assertImage(33, 0, 33, 33, b)

      val dense = pretendToRender(descriptor, density = 1.25f)
      dense.assertSize(66, 33)
    }
  }

  @Test
  fun `a limited fit around a fit that is not relative keeps the true size`() {
    testIcons {
      val a = testImage(16, 16)

      val result = pretendToRender(iconDescriptor {
        box(IconModifier.scale(fitArea(8.dp, 8.dp, upscale = false))) {
          image(a, IconModifier.scale(fitArea(16.dp, 16.dp, relative = false)))
        }
      })

      result.assertSize(16, 16)
      result.assertImage(0, 0, 16, 16, a)
      result.assertNoClip()
    }
  }

  @Test
  fun `the fill factor divides the area by the content`() {
    testIcons {
      val fill = fillArea(32.dp, 32.dp)

      assertEquals(2f, fill.toFactor(1f, 16, 16, 1f))
      assertEquals(4f, fill.toFactor(1f, 16, 8, 1f))
      assertEquals(0f, fill.toFactor(1f, 0, 16, 1f))
    }
  }

  /** The fill factor covers the area at the density 2: max(48 / 32, 40 / 32) = 1.5. */
  @Test
  fun `a fill covers its area at the density 2`() {
    testIcons {
      val a = testImage(16, 16)
      val fill = fillArea(24.dp, 20.dp)

      assertEquals(1.5f, fill.toFactor(2f, 32, 32, 1f))
      val result = pretendToRender(iconDescriptor { image(a, IconModifier.scale(fill)) }, density = 2f)

      result.assertSize(48, 40)
      result.assertImage(0, -4, 48, 48, a)
      result.assertClip(0, 0, 48, 40)
    }
  }

  /** A factor below 1 on a row or a column places each layer at its scaled space. */
  @Test
  fun `a row and a column with a factor below 1 place their layers at the scaled space`() {
    testIcons {
      val a = testImage(16, 16)
      val b = testImage(16, 16)

      val row = pretendToRender(iconDescriptor { row(IconModifier.scale(factor(0.5f))) { image(a); image(b) } })
      row.assertSize(16, 8)
      row.assertImage(0, 0, 8, 8, a)
      row.assertImage(8, 0, 8, 8, b)

      val column = pretendToRender(iconDescriptor { column(IconModifier.scale(factor(0.5f))) { image(a); image(b) } })
      column.assertSize(8, 16)
      column.assertImage(0, 0, 8, 8, a)
      column.assertImage(0, 8, 8, 8, b)
    }
  }

  @Test
  fun `a fill enlarges smaller content to its area`() {
    testIcons {
      val a = testImage(16, 16)

      val result = pretendToRender(iconDescriptor { image(a, IconModifier.scale(fillArea(32.dp, 32.dp))) })

      result.assertSize(32, 32)
      result.assertImage(0, 0, 32, 32, a)
    }
  }

  @Test
  fun `a fill centers larger content and clips the overflow`() {
    testIcons {
      val a = testImage(16, 8)

      val result = pretendToRender(iconDescriptor { image(a, IconModifier.scale(fillArea(8.dp, 8.dp))) })

      result.assertSize(8, 8)
      result.assertImage(-4, 0, 16, 8, a)
      result.assertClip(0, 0, 8, 8)
    }
  }

  @Test
  fun `a fill on a nested icon keeps the negative offset of its content`() {
    testIcons {
      val a = testImage(16, 8)

      val result = pretendToRender(iconDescriptor { icon(iconDescriptor { image(a) }, IconModifier.scale(fillArea(8.dp, 8.dp))) })

      result.assertSize(8, 8)
      result.assertImage(-4, 0, 16, 8, a)
      result.assertClip(0, 0, 8, 8)
    }
  }

  @Test
  fun `a scaled fit of the whole icon scales a fit that is not relative`() {
    testIcons {
      val a = testImage(16, 16)
      val b = testImage(16, 16)

      val result = pretendToRender(scaledFitDescriptor(a, b), ScaledIconScale(fitArea(16.dp, 16.dp), 2.0))

      result.assertSize(32, 32)
      result.assertImage(0, 0, 32, 32, a)
      result.assertImage(0, 0, 16, 16, b)
    }
  }

  @Test
  fun `a scaled fit on a layer gives the size of the whole-icon scale`() {
    testIcons {
      val a = testImage(16, 16)
      val b = testImage(16, 16)
      val inner = scaledFitDescriptor(a, b)

      val result = pretendToRender(iconDescriptor { icon(inner, IconModifier.scale(ScaledIconScale(fitArea(16.dp, 16.dp), 2.0))) })

      result.assertSize(32, 32)
      result.assertImage(0, 0, 32, 32, a)
      result.assertImage(0, 0, 16, 16, b)
    }
  }

  /** An image, and an image with a fit that is not relative. */
  private fun scaledFitDescriptor(a: ImageResourceLocation, b: ImageResourceLocation): IconDescriptor =
    iconDescriptor {
      image(a)
      image(b, IconModifier.scale(fitArea(8.dp, 8.dp, relative = false)))
    }

  @Test
  fun `nested fits measure each layer one time for one context`() {
    testIcons {
      val previousManager = IconRendererManager.getInstance()
      val previousLayerManager = IconLayerManager.getInstance()
      val reads = HashMap<ScalingContext, Int>()
      // the constructor makes the counting manager the layer manager too
      val manager = CountingRendererManager(reads)
      IconRendererManager.activate(manager)
      try {
        var descriptor: IconDescriptor = DefaultLayeredIconDescriptor(listOf(CountingLayer))
        for (i in 0 until 8) {
          val fit = IconModifier.scale(fitArea((10 + i).dp, (10 + i).dp))
          descriptor = DefaultLayeredIconDescriptor(listOf(NestedIconLayer(descriptor, fit)))
        }
        val renderer = manager.createRenderer(descriptor, manager.createRenderingContext(manager.createUpdateFlow(null, null), null))

        renderer.render(TestPaintingContext(DefaultScalingContext(1f, 1f), TestRenderResult(Dimensions(0, 0))))

        assertTrue(reads.isNotEmpty(), "the layer was not measured")
        assertTrue(reads.values.all { it <= 2 }, "the reads for each context of one pass: $reads")
      }
      finally {
        IconRendererManager.activate(previousManager)
        IconLayerManager.setInstance(previousLayerManager)
      }
    }
  }

  @Test
  fun `a layout made by the public constructor still measures and places`() {
    testIcons {
      val zero = 0.dp.compoundSize()
      val layout = LayerLayout(zero, zero, zero, zero, 20.dp.compoundSize(), 10.dp.compoundSize(), scale = factor(2f))
      val scaling = DefaultScalingContext(1f, 1f)
      val context = TestPaintingContext(scaling, TestRenderResult(Dimensions(0, 0)))

      for (current in listOf(layout, layout.copy(alpha = 0.5f))) {
        assertEquals(Dimensions(40, 20), current.consumedSpace(scaling))
        @Suppress("DEPRECATION")
        assertEquals(Dimensions(40, 20), current.consumedSpace().asPixels(scaling))
        assertEquals(Bounds(0, 0, 40, 20), current.placement(context).bounds)
      }
    }
  }

  /** A layer of 16x16 that counts the reads of its size for each context. It has a fit that is not relative. */
  private object CountingLayer : IconLayer {
    override val modifier: IconModifier = IconModifier.scale(fitArea(16.dp, 16.dp, relative = false))
  }

  private class CountingRenderer(private val reads: MutableMap<ScalingContext, Int>) : IconLayerRenderer, LayerContent {
    override val layout: LayerLayout = applyLayout(CountingLayer.modifier, this)

    override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions {
      reads.merge(scaling, 1, Int::plus)
      val size = (16 * scaling.displayDensity * scaling.contextScale).toInt()
      return Dimensions(size, size)
    }

    override fun hasNonRelativeScale(pass: MeasurePass): Boolean = false

    override fun render(paintingContext: LayerPaintingContext) = Unit
  }

  private class CountingRendererManager(private val reads: MutableMap<ScalingContext, Int>) : TestIconRendererManager() {
    override fun createRenderer(layer: IconLayer, renderingContext: RenderingContext): IconLayerRenderer =
      if (layer === CountingLayer) CountingRenderer(reads) else super.createRenderer(layer, renderingContext)
  }
}
