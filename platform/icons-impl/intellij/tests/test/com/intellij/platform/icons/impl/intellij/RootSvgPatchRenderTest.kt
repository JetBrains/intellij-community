// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij

import com.intellij.platform.icons.imageFileIconDescriptor
import com.intellij.platform.icons.impl.design.DefaultSRGB
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.patchSvg
import com.intellij.platform.icons.modifiers.stroke
import com.intellij.platform.icons.patchers.SvgPatcher
import com.intellij.platform.icons.patchers.svgPatcher
import com.intellij.platform.icons.swing.createSwingIcon
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.svg.SvgAttributePatcher
import com.intellij.util.SVGLoader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The Swing frontend patches the root `<svg>` element with the patcher of the icon, as the Compose frontend does.
 * The stroke patch is a part of the patcher of the icon, so it also patches the root.
 * A legacy color patcher does not patch the root, also when the icon has no patcher of its own.
 *
 * The test SVG sets `fill` only on the root, so the color of the center pixel shows which patch reached the root.
 */
@TestApplication
class RootSvgPatchRenderTest {
  @TempDir
  lateinit var dir: Path

  @BeforeEach
  fun activateIconManager() {
    IntelliJIconManager.activate()
  }

  @Test
  fun `remove patches the fill of the root`() {
    val color = centerColor(svgPatcher { remove("fill") })

    // With no fill, SVG paints black.
    assertEquals(BLACK, color, "the fill of the root was not removed")
  }

  @Test
  fun `replace patches the fill of the root`() {
    val color = centerColor(svgPatcher { replace("fill", "#FF0000") })

    assertEquals(RED, color, "the fill of the root was not replaced")
  }

  @Test
  fun `a stroke patches the palette fill of the root`() {
    val stroke = IconModifier.stroke(DefaultSRGB.fromHex("#FF0000"))

    // Control: without the stroke, the root keeps its palette gray.
    assertEquals(PALETTE_GRAY, centerColor(IconModifier, ROOT_PALETTE_FILL_SVG), "the root lost its palette gray")
    assertEquals(RED, centerColor(stroke, ROOT_PALETTE_FILL_SVG), "the stroke did not patch the fill of the root")
  }

  @Test
  fun `a legacy color patcher does not patch the root`() {
    // The patcher of the icon wraps the legacy patcher. It matches no color, so only the legacy patcher can change one.
    assertLegacyPatcherSkipsRoot(IconModifier.patchSvg(svgPatcher { replaceIfMatches("fill", "#0000FF", "#0000FF") }))
  }

  @Test
  fun `a legacy color patcher does not patch the root of an icon without a patcher`() {
    // With no patcher and no stroke, the loader gets the legacy patcher itself, not the bridge of the icon.
    assertLegacyPatcherSkipsRoot(IconModifier)
  }

  private fun assertLegacyPatcherSkipsRoot(modifier: IconModifier) {
    val previous = SVGLoader.colorPatcherProvider
    SVGLoader.colorPatcherProvider = GreenToRedPalette
    try {
      // Control: the legacy patcher reaches the loader and patches a descendant.
      assertEquals(RED, centerColor(modifier, RECT_FILL_SVG), "the legacy color patcher did not patch the rect")
      assertEquals(GREEN, centerColor(modifier, ROOT_FILL_SVG), "the legacy color patcher patched the root")
    }
    finally {
      SVGLoader.colorPatcherProvider = previous
    }
  }

  private fun centerColor(patcher: SvgPatcher): Int = centerColor(IconModifier.patchSvg(patcher), ROOT_FILL_SVG)

  private fun centerColor(modifier: IconModifier, svg: String): Int {
    val file = Files.createTempFile(dir, "icon", ".svg")
    Files.writeString(file, svg)
    val image = imageFileIconDescriptor(file, modifier).createSwingIcon().paintToImage()
    return image.getRGB(image.width / 2, image.height / 2)
  }

  private object GreenToRedPalette : SVGLoader.SvgElementColorPatcherProvider {
    override fun attributeForPath(path: String): SvgAttributePatcher = object : SvgAttributePatcher {
      override fun patchColors(attributes: MutableMap<String, String>) {
        if (attributes["fill"].equals("#00FF00", ignoreCase = true)) attributes["fill"] = "#FF0000"
      }
    }

    override fun digest(): LongArray = longArrayOf(263403L)
  }
}

private const val ROOT_FILL_SVG =
  """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" fill="#00FF00"><rect width="16" height="16"/></svg>"""

private const val ROOT_PALETTE_FILL_SVG =
  """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" fill="#6C707E"><rect width="16" height="16"/></svg>"""

private const val RECT_FILL_SVG =
  """<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16"><rect width="16" height="16" fill="#00FF00"/></svg>"""

private const val BLACK = 0xFF000000.toInt()
private const val RED = 0xFFFF0000.toInt()
private const val GREEN = 0xFF00FF00.toInt()
private const val PALETTE_GRAY = 0xFF6C707E.toInt()
