// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.intellij.platform.icons.impl.design.DefaultSRGB
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.impl.rendering.DefaultScalingContext
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Pins which file a stroked icon, a dark icon and a bitmap are read from.
 *
 * An icon may ship a hand-authored stroke variant: a separate drawing of the same glyph, already reduced to an outline.
 * Recoloring the base drawing is not a substitute for it — `strokeVariant.svg` is a filled shape inside an outline
 * whose color is outside the stroke palette, so no palette substitution turns it into the outlined glyph that
 * `strokeVariant_stroke.svg` holds. Icons that ship no such variant have to keep resolving to their base file.
 */
internal class PathImageResourceLocationTest {
    /** Registers the Compose graphics, which decode a bitmap, as a Compose window does in the IDE. */
    @get:Rule val compose: ComposeContentTestRule = createComposeRule()

    @Test
    fun `a stroked icon resolves its hand-authored stroke variant`() {
        val resolved = location("icons/strokeVariant.svg").resolve(stroked = true, isDark = false)

        assertTrue(resolved.isAuthoredStrokeVariant)
        assertEquals(contentOf("icons/strokeVariant_stroke.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a stroked icon without a variant falls back to its base file`() {
        val resolved = location("icons/search.svg").resolve(stroked = true, isDark = false)

        assertFalse(resolved.isAuthoredStrokeVariant)
        assertEquals(contentOf("icons/search.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a stroked icon takes light artwork in a dark theme`() {
        // The stroke palette describes the light variants, so a stroked icon resolves the variant rather than `_dark`
        // — and falls back to the light base file, not the dark one, when it ships no variant.
        assertTrue(location("icons/strokeVariant.svg").resolve(stroked = true, isDark = true).isAuthoredStrokeVariant)
        assertEquals(
            contentOf("icons/search.svg"),
            location("icons/search.svg").resolve(stroked = true, isDark = true).data.decodeToString(),
        )
    }

    @Test
    fun `a dark icon that is not stroked still resolves its dark variant`() {
        val resolved = location("icons/search.svg").resolve(stroked = false, isDark = true)

        assertFalse(resolved.isAuthoredStrokeVariant)
        assertEquals(contentOf("icons/search_dark.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a dark icon without a dark variant falls back to its base file`() {
        val resolved = location("icons/strokeVariant.svg").resolve(stroked = false, isDark = true)

        assertFalse(resolved.isAuthoredStrokeVariant)
        assertEquals(contentOf("icons/strokeVariant.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `an icon without a base file is reported as missing`() {
        val error =
            assertThrows(IllegalStateException::class.java) {
                location("icons/missing.svg").resolve(stroked = false, isDark = true)
            }

        assertEquals("Resource not found: icons/missing.svg", error.message)
    }

    @Test
    fun `an icon that is not stroked never resolves the variant`() {
        val resolved = location("icons/strokeVariant.svg").resolve(stroked = false, isDark = false)

        assertFalse(resolved.isAuthoredStrokeVariant)
        assertEquals(contentOf("icons/strokeVariant.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a dark size variant without its own dark file takes the light file`() {
        // `lightSizeVariant@20x20.svg` has no `_dark` file, as in the legacy icons, which then draw the light file
        val resource =
            ComposeImageResourceProvider()
                .loadImage(location("icons/lightSizeVariant.svg"), DefaultImageModifiers(isDark = true))
                as ComposePainterImageResource

        // 16 * 1.25 = 20 at density 2
        assertEquals(Size(20f, 20f), resource.painterFor(40, 40, DefaultScalingContext(2f, 1.25f)).intrinsicSize)
    }

    @Test
    fun `a size variant is chosen at the IDE zoom of the context`() {
        val resource =
            ComposeImageResourceProvider().loadImage(location("icons/search.svg"), DefaultImageModifiers())
                as ComposePainterImageResource
        // the factor 1.25 at the zoom 1.5 and the density 2: 16 * 1.25 = 20 design pixels, 60 device pixels
        val scaling = DefaultScalingContext(2f, 1.25f * 1.5f, iconScale = 1.25f, zoom = 1.5f)

        assertEquals(Size(20f, 20f), resource.painterFor(60, 60, scaling).intrinsicSize)
    }

    @Test
    fun `a dark size variant reads its own dark file`() {
        val resolved = location("icons/search@20x20.svg").resolve(DefaultImageModifiers(isDark = true))

        assertEquals(contentOf("icons/search@20x20_dark.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a dark icon without its own dark file takes the base file`() {
        // `strokeVariant.svg` has no `_dark` file
        val resolved = location("icons/strokeVariant.svg").resolve(DefaultImageModifiers(isDark = true))

        assertEquals(contentOf("icons/strokeVariant.svg"), resolved.data.decodeToString())
    }

    @Test
    fun `a bitmap takes its 2x file for a paint larger than the image`() {
        // `bitmap.png` is 4x4 and `bitmap@2x.png` is 8x8. Neither has a `_dark` file.
        for (isDark in listOf(false, true)) {
            val resource =
                ComposeImageResourceProvider()
                    .loadImage(location("icons/bitmap.png"), DefaultImageModifiers(isDark = isDark))
                    as ComposeScaledBitmapImageResource

            assertEquals("dark: $isDark", 4 to 4, resource.width to resource.height)
            val normal = resource.bitmapFor(4, 4)
            assertEquals("dark: $isDark, density 1", 4 to 1, normal.first.width to normal.second)
            val retina = resource.bitmapFor(8, 8)
            assertEquals("dark: $isDark, density 2", 8 to 2, retina.first.width to retina.second)
        }
    }

    @Test
    fun `a stroked bitmap without a stroke file takes its 2x file`() {
        val resource =
            ComposeImageResourceProvider().loadImage(location("icons/bitmap.png"), STROKED)
                as ComposeScaledBitmapImageResource

        assertEquals(4 to 4, resource.width to resource.height)
        val retina = resource.bitmapFor(8, 8)
        assertEquals(8 to 2, retina.first.width to retina.second)
    }

    @Test
    fun `a stroked bitmap with only a 2x file loads`() {
        val classLoader = FileClassLoader(mapOf("icons/only@2x.png" to "icons/bitmap@2x.png"))

        val resource =
            ComposeImageResourceProvider().loadImage(PathImageResourceLocation("icons/only.png", classLoader), STROKED)
                as ComposeScaledBitmapImageResource

        assertEquals(4 to 4, resource.width to resource.height)
    }

    @Test
    fun `a stroked bitmap with a stroke file takes that file and no 2x file`() {
        // the stroke file is 8x8, so its size shows which file loaded
        val classLoader =
            FileClassLoader(
                mapOf(
                    "icons/s.png" to "icons/bitmap.png",
                    "icons/s@2x.png" to "icons/bitmap@2x.png",
                    "icons/s_stroke.png" to "icons/bitmap@2x.png",
                )
            )

        val resource =
            ComposeImageResourceProvider().loadImage(PathImageResourceLocation("icons/s.png", classLoader), STROKED)
                as ComposeScaledBitmapImageResource

        assertEquals(8 to 8, resource.width to resource.height)
        assertEquals(1, resource.bitmapFor(16, 16).second)
    }

    @Test
    fun `a dark bitmap with only a light 2x file does not mix dark and light artwork`() {
        // the dark file is 8x8, so its size shows which file loaded
        val classLoader =
            FileClassLoader(
                mapOf(
                    "icons/d.png" to "icons/bitmap.png",
                    "icons/d_dark.png" to "icons/bitmap@2x.png",
                    "icons/d@2x.png" to "icons/bitmap@2x.png",
                )
            )

        val resource =
            ComposeImageResourceProvider()
                .loadImage(PathImageResourceLocation("icons/d.png", classLoader), DefaultImageModifiers(isDark = true))
                as ComposeScaledBitmapImageResource

        assertEquals(8 to 8, resource.width to resource.height)
        assertEquals("the light 2x file was used", 1, resource.bitmapFor(16, 16).second)
    }

    @Test
    fun `a bitmap in the root of the class loader takes its 2x file`() {
        val classLoader =
            FileClassLoader(mapOf("root.png" to "icons/bitmap.png", "root@2x.png" to "icons/bitmap@2x.png"))
        for (isDark in listOf(false, true)) {
            val resource =
                ComposeImageResourceProvider()
                    .loadImage(
                        PathImageResourceLocation("root.png", classLoader),
                        DefaultImageModifiers(isDark = isDark),
                    ) as ComposeScaledBitmapImageResource

            assertEquals("dark: $isDark", 4 to 4, resource.width to resource.height)
            assertEquals("dark: $isDark", 8 to 2, resource.bitmapFor(8, 8).let { it.first.width to it.second })
        }
    }

    @Test
    fun `a bitmap reads each file one time at most`() {
        for (isDark in listOf(false, true)) {
            val classLoader =
                FileClassLoader(mapOf("icons/b.png" to "icons/bitmap.png", "icons/b@2x.png" to "icons/bitmap@2x.png"))

            ComposeImageResourceProvider()
                .loadImage(
                    PathImageResourceLocation("icons/b.png", classLoader),
                    DefaultImageModifiers(isDark = isDark),
                )

            val repeated = classLoader.reads.groupingBy { it }.eachCount().filterValues { it > 1 }
            assertEquals("dark: $isDark, the files read more than one time", emptyMap<String, Int>(), repeated)
        }
    }

    private fun location(path: String) = PathImageResourceLocation(path, javaClass.classLoader)

    private fun contentOf(path: String): String =
        checkNotNull(javaClass.classLoader.getResourceAsStream(path)) { "missing test resource: $path" }
            .use { it.readBytes() }
            .decodeToString()

    /**
     * A class loader that has only the resources of [files]: each key is a resource name, and its value is the test
     * resource that it reads. It records the name of each read in [reads].
     */
    private class FileClassLoader(private val files: Map<String, String>) : ClassLoader(null) {
        val reads = mutableListOf<String>()

        override fun getResourceAsStream(name: String): InputStream? {
            reads += name
            val file = files[name] ?: return null
            return PathImageResourceLocationTest::class.java.classLoader.getResourceAsStream(file)
        }
    }

    private companion object {
        val STROKED = DefaultImageModifiers(stroke = DefaultSRGB.fromHex("#FF0000"))
    }
}
