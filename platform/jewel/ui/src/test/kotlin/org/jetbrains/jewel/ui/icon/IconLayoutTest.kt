// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.IconIdentifier
import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.design.IconAlign
import com.intellij.platform.icons.design.IconDesigner
import com.intellij.platform.icons.impl.DefaultIconManager
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.DefaultUnitsFactory
import com.intellij.platform.icons.impl.DeferredIconResolverService
import com.intellij.platform.icons.impl.IconAnimationFrame
import com.intellij.platform.icons.impl.UrlImageResourceLocation
import com.intellij.platform.icons.impl.layers.AnimatedIconLayer
import com.intellij.platform.icons.impl.layers.ImageIconLayer
import com.intellij.platform.icons.impl.layers.LayoutIconLayer
import com.intellij.platform.icons.impl.layers.NestedIconLayer
import com.intellij.platform.icons.impl.layers.ShapeIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultIconRendererManager
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.LayerLayout
import com.intellij.platform.icons.impl.rendering.layers.compoundSize
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.align
import com.intellij.platform.icons.modifiers.cutoutMargin
import com.intellij.platform.icons.rendering.IconRendererManager
import com.intellij.platform.icons.rendering.ImageModifiers
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ThemeContext
import com.intellij.platform.icons.scale.fillArea
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.jewel.runComposeTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** A Compose icon measures and clips its content as a Swing icon does. */
@OptIn(ExperimentalTestApi::class)
internal class IconLayoutTest {
    @TempDir lateinit var temporaryFolder: File

    private var previousManager: IconRendererManager? = null
    private var previousLayerManager: IconLayerManager? = null
    private var previousIconManager: IconManager? = null
    private lateinit var resizable: ResizableRenderer
    private lateinit var manager: ResizableRendererManager

    @BeforeEach
    fun setUp() {
        previousManager = runCatching { IconRendererManager.getInstance() }.getOrNull()
        previousLayerManager = runCatching { IconLayerManager.getInstance() }.getOrNull()
        previousIconManager = runCatching { IconManager.getInstance() }.getOrNull()
        IconManager.activate(TestIconManager())
        // the layer reads the units of the icon manager
        resizable = ResizableRenderer()
        // created after the previous managers are saved: its constructor makes itself the layer manager
        manager = ResizableRendererManager(resizable)
        IconRendererManager.activate(manager)
    }

    @AfterEach
    fun tearDown() {
        previousManager?.let { IconRendererManager.activate(it) }
        previousLayerManager?.let { IconLayerManager.setInstance(it) }
        previousIconManager?.let { IconManager.activate(it) }
    }

    /** The left half of the icon is red and the right half is blue. A fill of 8x8 keeps the middle of it. */
    @Test
    fun `a fill of the whole icon is cropped in Compose as in Swing`() {
        val flow = TestUpdateFlow()
        val halves =
            DefaultLayeredIconDescriptor(
                listOf(
                    LayoutIconLayer(
                        listOf(square(RED.toIconColor()), square(BLUE.toIconColor())),
                        LayoutIconLayer.LayoutDirection.Row,
                        IconModifier,
                    )
                )
            )
        val renderer = manager.createRenderer(halves, manager.createRenderingContext(flow, null))
        val fill = fillArea(DefaultUnitsFactory.dp(8.0), DefaultUnitsFactory.dp(8.0))

        runComposeTest({
            val size = with(LocalDensity.current) { 16.toDp() }
            Box(Modifier.testTag(PARENT_TAG).requiredSize(size)) {
                Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1f, fill, flow))
            }
        }) {
            waitForIdle()
            assertEquals(IntSize(8, 8), iconSize())

            val pixels = onNodeWithTag(PARENT_TAG).captureToImage().toPixelMap()
            for (y in 0 until pixels.height) {
                for (x in 0 until pixels.width) {
                    val expected =
                        when {
                            x >= 8 || y >= 8 -> Color.Transparent
                            x < 4 -> RED
                            else -> BLUE
                        }
                    assertEquals(expected.toArgbString(), pixels[x, y].toArgbString(), "the pixel ($x, $y)")
                }
            }
        }
    }

    /** The red 4x4 image clears a ring of 2 px around it in the blue square, as a shape does. */
    @Test
    fun `an image clears its cutout in Compose`() {
        val flow = TestUpdateFlow()
        val image =
            ImageIconLayer(
                PathImageResourceLocation("icons/bitmap.png", javaClass.classLoader),
                IconModifier.align(IconAlign.Center).cutoutMargin(DefaultUnitsFactory.dp(2.0)),
            )
        val descriptor =
            DefaultLayeredIconDescriptor(
                listOf(
                    LayoutIconLayer(
                        listOf(square(BLUE.toIconColor(), 16), image),
                        LayoutIconLayer.LayoutDirection.Box,
                        IconModifier,
                    )
                )
            )
        val renderer = manager.createRenderer(descriptor, manager.createRenderingContext(flow, null))

        runComposeTest({
            val size = with(LocalDensity.current) { 16.toDp() }
            Box(Modifier.testTag(PARENT_TAG).requiredSize(size)) {
                Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1f, null, flow))
            }
        }) {
            waitForIdle()
            val pixels = onNodeWithTag(PARENT_TAG).captureToImage().toPixelMap()
            assertEquals(BLUE.toArgbString(), pixels[1, 1].toArgbString(), "outside the cutout")
            assertEquals(Color.Transparent.toArgbString(), pixels[5, 5].toArgbString(), "in the cutout")
            assertEquals(RED.toArgbString(), pixels[7, 7].toArgbString(), "in the image")
        }
    }

    /** An image that fails to load has no size, so it clears no cutout in the blue square. */
    @Test
    fun `an image that fails to load clears no cutout in Compose`() {
        val flow = TestUpdateFlow()
        val missing = File(temporaryFolder, "missing.svg").toURI().toString()
        val image =
            ImageIconLayer(
                UrlImageResourceLocation(missing),
                IconModifier.align(IconAlign.Center).cutoutMargin(DefaultUnitsFactory.dp(2.0)),
            )
        val descriptor =
            DefaultLayeredIconDescriptor(
                listOf(
                    LayoutIconLayer(
                        listOf(square(BLUE.toIconColor(), 16), image),
                        LayoutIconLayer.LayoutDirection.Box,
                        IconModifier,
                    )
                )
            )
        val renderer = manager.createRenderer(descriptor, manager.createRenderingContext(flow, null))

        runComposeTest({
            val size = with(LocalDensity.current) { 16.toDp() }
            Box(Modifier.testTag(PARENT_TAG).requiredSize(size)) {
                Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1f, null, flow))
            }
        }) {
            waitForIdle()
            val pixels = onNodeWithTag(PARENT_TAG).captureToImage().toPixelMap()
            for (point in listOf(7 to 7, 8 to 8, 6 to 9)) {
                assertEquals(BLUE.toArgbString(), pixels[point.first, point.second].toArgbString(), "the pixel $point")
            }
        }
    }

    /** A layer deep in a nested icon, alone or in a frame of an animation, changes its size. */
    @Test
    fun `a layer that changes its size at any depth measures the Compose icon again`() {
        val row =
            LayoutIconLayer(
                listOf(
                    NestedIconLayer(
                        DefaultLayeredIconDescriptor(
                            listOf(
                                LayoutIconLayer(
                                    listOf(ResizableLayer),
                                    LayoutIconLayer.LayoutDirection.Box,
                                    IconModifier,
                                )
                            )
                        ),
                        IconModifier,
                    ),
                    square(RED.toIconColor()),
                ),
                LayoutIconLayer.LayoutDirection.Row,
                IconModifier,
            )
        val animated = AnimatedIconLayer(listOf(IconAnimationFrame(listOf(row), 500)), IconModifier)
        val layers = listOf<IconLayer>(row, animated)
        val flows = layers.map { TestUpdateFlow() }
        val renderers =
            layers.zip(flows) { layer, flow ->
                manager.createRenderer(
                    DefaultLayeredIconDescriptor(listOf(layer)),
                    manager.createRenderingContext(flow, null),
                )
            }

        runComposeTest({
            Column {
                for (index in layers.indices) {
                    Box(Modifier.testTag("$ICON_TAG$index").iconRender(renderers[index], 1f, null, flows[index]))
                }
            }
        }) {
            waitForIdle()
            for (index in layers.indices) {
                assertEquals(IntSize(16, 8), iconSize("$ICON_TAG$index"), "${layers[index]}: the first size")
            }

            resizable.resize(12, 10)
            runOnIdle { flows.forEach { it.triggerUpdate() } }
            waitForIdle()
            for (index in layers.indices) {
                assertEquals(
                    IntSize(20, 10),
                    iconSize("$ICON_TAG$index"),
                    "${layers[index]}: the size after the update",
                )
            }
        }
    }

    private fun ComposeUiTest.iconSize(tag: String = ICON_TAG): IntSize = onNodeWithTag(tag).fetchSemanticsNode().size

    private fun square(color: com.intellij.platform.icons.design.Color, size: Int = 8): IconLayer {
        val side = DefaultUnitsFactory.dp(size.toDouble())
        return ShapeIconLayer(color, DefaultUnitsFactory.rectangle(side, side), IconModifier)
    }

    private fun Color.toIconColor(): com.intellij.platform.icons.design.Color =
        DefaultUnitsFactory.sRGB(red, green, blue, alpha)

    private fun Color.toArgbString(): String = if (alpha == 0f) "transparent" else "argb($alpha, $red, $green, $blue)"

    /** A layer that [ResizableRenderer] renders. */
    private object ResizableLayer : IconLayer {
        override val modifier: IconModifier = IconModifier
    }

    /** A leaf layer of a size that the test changes. It has a layout without a content, as an external layer has. */
    private class ResizableRenderer : IconLayerRenderer {
        @Volatile override var layout: LayerLayout = sized(8, 8)

        fun resize(width: Int, height: Int) {
            layout = sized(width, height)
        }

        private fun sized(width: Int, height: Int): LayerLayout =
            applyLayout(
                IconModifier,
                DefaultUnitsFactory.dp(width.toDouble()).compoundSize(),
                DefaultUnitsFactory.dp(height.toDouble()).compoundSize(),
            )

        override fun render(paintingContext: LayerPaintingContext) = Unit
    }

    private class ResizableRendererManager(private val resizable: ResizableRenderer) : DefaultIconRendererManager() {
        private val imageProvider = ComposeImageResourceProvider()

        override fun createUpdateFlow(
            scope: CoroutineScope?,
            onUpdate: (suspend (Int) -> Unit)?,
        ): MutableIconUpdateFlow = TestUpdateFlow()

        override fun createRenderingContext(
            updateFlow: MutableIconUpdateFlow,
            defaultImageModifiers: ImageModifiers?,
        ): RenderingContext =
            DefaultRenderingContext(
                updateFlow,
                defaultImageModifiers as? DefaultImageModifiers,
                ThemeContext.None,
                imageProvider,
            )

        override fun createRenderer(layer: IconLayer, renderingContext: RenderingContext): IconLayerRenderer =
            if (layer === ResizableLayer) resizable else super.createRenderer(layer, renderingContext)
    }

    /** An update flow that sends each update at once. A delayed update of an animation is dropped. */
    private class TestUpdateFlow : MutableIconUpdateFlow {
        private val updates = MutableSharedFlow<Int>(extraBufferCapacity = 16)
        private val counter = AtomicInteger()

        override fun triggerUpdate() {
            updates.tryEmit(counter.incrementAndGet())
        }

        override fun triggerDelayedUpdate(delay: Long) = Unit

        override suspend fun collect(collector: FlowCollector<Int>) = updates.collect(collector)

        override fun collectDynamic(flow: Flow<IconDescriptor>, handler: (IconDescriptor) -> Unit) = Unit
    }

    /** Only provides the default units and modifier factories that the renderers need. */
    private class TestIconManager : DefaultIconManager() {
        override fun getResolverService(): DeferredIconResolverService = throw UnsupportedOperationException()

        override suspend fun sendDeferredNotifications(id: IconIdentifier, result: IconDescriptor) =
            throw UnsupportedOperationException()

        override fun markDeferredIconUnused(id: IconIdentifier) = throw UnsupportedOperationException()

        override fun iconDescriptor(designer: IconDesigner.() -> Unit): IconDescriptor =
            throw UnsupportedOperationException()
    }

    private companion object {
        const val ICON_TAG = "icon"
        const val PARENT_TAG = "parent"
        val RED = Color(0xFFFF0000)
        val BLUE = Color(0xFF0000FF)
    }
}
