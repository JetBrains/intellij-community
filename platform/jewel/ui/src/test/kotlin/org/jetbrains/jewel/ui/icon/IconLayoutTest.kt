// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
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
import com.intellij.platform.icons.impl.rendering.CachedGPUImageResourceHolder
import com.intellij.platform.icons.impl.rendering.DefaultIconRendererManager
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.layers.BaseImageIconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.LayerContent
import com.intellij.platform.icons.impl.rendering.layers.LayerLayout
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.impl.rendering.layers.compoundSize
import com.intellij.platform.icons.impl.rendering.withoutZoom
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.modifiers.SizeVariantPolicy
import com.intellij.platform.icons.modifiers.align
import com.intellij.platform.icons.modifiers.cutoutMargin
import com.intellij.platform.icons.modifiers.scale
import com.intellij.platform.icons.modifiers.sizeVariants
import com.intellij.platform.icons.rendering.BitmapImageResource
import com.intellij.platform.icons.rendering.Bounds
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRendererManager
import com.intellij.platform.icons.rendering.ImageModifiers
import com.intellij.platform.icons.rendering.ImageResource
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import com.intellij.platform.icons.rendering.PaintedSize
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.RescalableImageResource
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.rendering.ThemeContext
import com.intellij.platform.icons.scale.IconScale
import com.intellij.platform.icons.scale.factor
import com.intellij.platform.icons.scale.fillArea
import com.intellij.platform.icons.scale.fitArea
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import org.jetbrains.jewel.BasicJewelUiTest
import org.jetbrains.jewel.foundation.theme.OverrideDarkMode
import org.jetbrains.jewel.ui.component.Icon
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A Compose icon measures and clips its content as a Swing icon does. */
internal class IconLayoutTest : BasicJewelUiTest() {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private var previousManager: IconRendererManager? = null
    private var previousLayerManager: IconLayerManager? = null
    private var previousIconManager: IconManager? = null
    private lateinit var resizable: ResizableRenderer
    private lateinit var manager: ResizableRendererManager

    @Before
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

    @After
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
                    assertEquals("the pixel ($x, $y)", expected.toArgbString(), pixels[x, y].toArgbString())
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
            assertEquals("outside the cutout", BLUE.toArgbString(), pixels[1, 1].toArgbString())
            assertEquals("in the cutout", Color.Transparent.toArgbString(), pixels[5, 5].toArgbString())
            assertEquals("in the image", RED.toArgbString(), pixels[7, 7].toArgbString())
        }
    }

    /** An image that fails to load has no size, so it clears no cutout in the blue square. */
    @Test
    fun `an image that fails to load clears no cutout in Compose`() {
        val flow = TestUpdateFlow()
        val missing = File(temporaryFolder.root, "missing.svg").toURI().toString()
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
                assertEquals("the pixel $point", BLUE.toArgbString(), pixels[point.first, point.second].toArgbString())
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
                assertEquals("${layers[index]}: the first size", IntSize(16, 8), iconSize("$ICON_TAG$index"))
            }

            resizable.resize(12, 10)
            runOnIdle { flows.forEach { it.triggerUpdate() } }
            waitForIdle()
            for (index in layers.indices) {
                assertEquals(
                    "${layers[index]}: the size after the update",
                    IntSize(20, 10),
                    iconSize("$ICON_TAG$index"),
                )
            }
        }
    }

    /**
     * The IntelliJ bridge multiplies the density by the IDE zoom and gives the zoom in [LocalIconZoom]. A size in
     * logical pixels already contains the zoom, as the size of a legacy Swing icon does. So it gets the zoom one time:
     * 24 logical pixels at the zoom 1.5 and the device density 1 paint 24 pixels, as in Swing. A size in dp gets the
     * zoom of the density: 16 dp also paint 24 pixels.
     */
    @Test
    fun `an icon gets the zoom of the density one time`() {
        val logical = DefaultLayeredIconDescriptor(listOf(LogicalLayer))
        val inDp =
            DefaultLayeredIconDescriptor(
                listOf(
                    ShapeIconLayer(
                        RED.toIconColor(),
                        DefaultUnitsFactory.rectangle(DefaultUnitsFactory.dp(16.0), DefaultUnitsFactory.dp(16.0)),
                        IconModifier,
                    )
                )
            )

        runComposeTest({
            CompositionLocalProvider(LocalDensity provides Density(1.5f), LocalIconZoom provides 1.5f) {
                OverrideDarkMode(isDark = false) {
                    Column {
                        Icon(logical, contentDescription = null, Modifier.testTag("logical"))
                        Icon(inDp, contentDescription = null, Modifier.testTag("dp"))
                    }
                }
            }
        }) {
            waitForIdle()
            assertEquals("24 logical pixels at the zoom 1.5", IntSize(24, 24), iconSize("logical"))
            assertEquals("16 dp at the density 1.5", IntSize(24, 24), iconSize("dp"))
        }
    }

    /**
     * A Compose icon gives a rescalable image the exact logical size that it paints the image at, as a Swing icon does.
     * The size selects a size variant. At the density 1.25, 18 logical pixels round to 23 device pixels, and 23 / 1.25
     * is 18.4. So the device pixels alone miss the 18x18 variant.
     */
    @Test
    fun `a rescalable image gets the exact logical size that it is painted at`() {
        val flow = TestUpdateFlow()
        val renderer = recordingRenderer(flow)

        runComposeTest({ Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1.25f, factor(1.125f), flow)) }) {
            waitForIdle()
            assertEquals(IntSize(23, 23), iconSize())
            assertEquals(listOf(PaintedSize(18.0, 18.0)), manager.recordingImage.paints.distinct())
        }
    }

    /**
     * A second draw at the same device pixels and the same logical size reuses the bitmap of the first draw. The parent
     * draws again, and the icon has no update.
     */
    @Test
    fun `a rescalable image is rasterized one time for the same size`() {
        val flow = TestUpdateFlow()
        val renderer = recordingRenderer(flow)
        var parentDraws by mutableIntStateOf(0)

        runComposeTest({
            Box(Modifier.drawBehind { if (parentDraws < 0) drawRect(Color.Black) }) {
                Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1.25f, factor(1.125f), flow))
            }
        }) {
            waitForIdle()
            val firstRenders = manager.recordingRenderer.renders
            runOnIdle { parentDraws++ }
            waitForIdle()

            assertTrue("the icon draws again", manager.recordingRenderer.renders > firstRenders)
            assertEquals("the rasterized images", 1, manager.recordingImage.paints.size)
        }
    }

    /**
     * An update of the icon alone keeps the bitmap of an image, for example on each frame of an animation in another
     * layer. A renderer whose pixels change gives a new image, which is rasterized.
     */
    @Test
    fun `an update keeps the bitmap and a new image is rasterized`() {
        val flow = TestUpdateFlow()
        val renderer = recordingRenderer(flow)

        runComposeTest({ Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1.25f, factor(1.125f), flow)) }) {
            waitForIdle()
            assertEquals("the first image", listOf(RED.toArgbString()), pixels(ICON_TAG).distinct())

            runOnIdle { flow.triggerUpdate() }
            waitForIdle()
            assertEquals("the rasterized images after an update", 1, manager.recordingImage.paints.size)

            val newImage = RecordingImage(16, 16).apply { color = BLUE }
            runOnIdle {
                manager.recordingRenderer.image = newImage
                flow.triggerUpdate()
            }
            waitForIdle()

            assertEquals("the new image", listOf(BLUE.toArgbString()), pixels(ICON_TAG).distinct())
        }
    }

    /**
     * The IDE zoom can select another size variant at the same device pixels and the same logical size. A fit with
     * `relative = false` ignores the zoom, so it paints 40x40 pixels at the display density 2 at the zoom 1 and at the
     * zoom 1.5. The image is rasterized again when the zoom changes. It paints blue at the zoom 1.5, as another size
     * variant does.
     */
    @Test
    fun `a rescalable image is rasterized again when the zoom changes at the same pixels`() {
        val flow = TestUpdateFlow()
        val renderer = recordingRenderer(flow)
        val fit = fitArea(DefaultUnitsFactory.dp(20.0), DefaultUnitsFactory.dp(20.0), relative = false)
        var zoom by mutableFloatStateOf(1f)

        runComposeTest({ Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 2f * zoom, fit, flow, zoom)) }) {
            waitForIdle()
            assertEquals("the size at the zoom 1", IntSize(40, 40), iconSize())
            assertEquals("the image at the zoom 1", listOf(RED.toArgbString()), pixels(ICON_TAG).distinct())

            manager.recordingImage.color = BLUE
            runOnIdle { zoom = 1.5f }
            waitForIdle()

            assertEquals("the size at the zoom 1.5", IntSize(40, 40), iconSize())
            assertEquals("the image at the zoom 1.5", listOf(BLUE.toArgbString()), pixels(ICON_TAG).distinct())
        }
    }

    /**
     * A fit with `relative = false` ignores the IDE zoom, so the icon paints 20x20 pixels at the zoom 1.5 and the
     * device density 1. In Swing, 20 logical pixels at the zoom 1.5 are no 20x20 design size, so Swing paints the base
     * artwork. A Compose icon of a [ComposeImageResourceProvider] image does the same.
     */
    @Test
    fun `a fit with relative false at the zoom 1_5 takes the size variant that Swing takes`() {
        val fit =
            IconModifier.scale(fitArea(DefaultUnitsFactory.dp(20.0), DefaultUnitsFactory.dp(20.0), relative = false))

        runComposeTest({
            CompositionLocalProvider(LocalDensity provides Density(1.5f), LocalIconZoom provides 1.5f) {
                OverrideDarkMode(isDark = false) {
                    Column {
                        Icon(image(SEARCH, fit), null, Modifier.testTag("icon"))
                        Icon(image(SEARCH, fit.sizeVariants(SizeVariantPolicy.None)), null, Modifier.testTag("base"))
                        Icon(
                            image(SEARCH_20, fit.sizeVariants(SizeVariantPolicy.None)),
                            null,
                            Modifier.testTag("variant"),
                        )
                    }
                }
            }
        }) {
            waitForIdle()
            assertEquals(IntSize(20, 20), iconSize("icon"))
            assertEquals("the base artwork", pixels("base"), pixels("icon"))
            assertNotEquals("the 20x20 variant", pixels("variant"), pixels("icon"))
        }
    }

    /**
     * At the density 3, which contains the zoom 1.5, the factor 1.25 paints a 16x16 image at 20x20 design pixels, that
     * is 60x60 device pixels. The IDE zoom of the context selects the 20x20 variant, as in Swing.
     */
    @Test
    fun `a factor at the density 3 and the zoom 1_5 takes the size variant of its design size`() {
        runComposeTest({
            CompositionLocalProvider(LocalDensity provides Density(3f), LocalIconZoom provides 1.5f) {
                OverrideDarkMode(isDark = false) {
                    Column {
                        Icon(image(SEARCH, IconModifier), null, Modifier.testTag("icon"), factor(1.25f))
                        Icon(
                            image(SEARCH, IconModifier.sizeVariants(SizeVariantPolicy.None)),
                            null,
                            Modifier.testTag("base"),
                            factor(1.25f),
                        )
                        Icon(
                            image(SEARCH_20, IconModifier.sizeVariants(SizeVariantPolicy.None)),
                            null,
                            Modifier.testTag("variant"),
                        )
                    }
                }
            }
        }) {
            waitForIdle()
            assertEquals(IntSize(60, 60), iconSize("icon"))
            assertEquals(IntSize(60, 60), iconSize("variant"))
            assertEquals("the 20x20 variant", pixels("variant"), pixels("icon"))
            assertNotEquals("the base artwork", pixels("base"), pixels("icon"))
        }
    }

    private fun recordingRenderer(flow: TestUpdateFlow) =
        manager.createRenderer(
            DefaultLayeredIconDescriptor(listOf(RecordingLayer)),
            manager.createRenderingContext(flow, null),
        )

    private fun image(path: String, modifier: IconModifier): IconDescriptor =
        DefaultLayeredIconDescriptor(
            listOf(ImageIconLayer(PathImageResourceLocation(path, javaClass.classLoader), modifier))
        )

    private fun ComposeContentTestRule.pixels(tag: String): List<String> {
        val pixels = onNodeWithTag(tag).captureToImage().toPixelMap()
        return (0 until pixels.height).flatMap { y -> (0 until pixels.width).map { x -> pixels[x, y].toArgbString() } }
    }

    private fun ComposeContentTestRule.iconSize(tag: String = ICON_TAG): IntSize =
        onNodeWithTag(tag).fetchSemanticsNode().size

    private fun square(color: com.intellij.platform.icons.design.Color, size: Int = 8): IconLayer {
        val side = DefaultUnitsFactory.dp(size.toDouble())
        return ShapeIconLayer(color, DefaultUnitsFactory.rectangle(side, side), IconModifier)
    }

    private fun Color.toIconColor(): com.intellij.platform.icons.design.Color =
        DefaultUnitsFactory.sRGB(red, green, blue, alpha)

    private fun Color.toArgbString(): String = if (alpha == 0f) "transparent" else "argb($alpha, $red, $green, $blue)"

    /** A layer that [RecordingRenderer] renders. */
    private object RecordingLayer : IconLayer {
        override val modifier: IconModifier = IconModifier
    }

    /** A leaf layer that draws [image] and counts its renders. */
    private class RecordingRenderer(
        override val layer: IconLayer,
        override var image: ImageResource,
        override val renderingContext: DefaultRenderingContext,
    ) : BaseImageIconLayerRenderer() {
        override var layout: LayerLayout = applyLayout(image)

        @Volatile var renders: Int = 0

        override fun beforeRender() {
            renders++
        }
    }

    /**
     * A rescalable image of [width] x [height] in [color] that records the [PaintedSize] of each rasterization. A
     * change of [color] stands for a change of the pixels, such as another size variant.
     */
    private class RecordingImage(override val width: Int, override val height: Int) :
        CachedGPUImageResourceHolder(), RescalableImageResource {
        val paints: MutableList<PaintedSize?> = CopyOnWriteArrayList()
        @Volatile var color: Color = RED

        override fun scale(density: Float, scale: IconScale, painted: PaintedSize?): BitmapImageResource {
            paints.add(painted)
            val dimensions = calculateExpectedDimensions(density, scale)
            return SolidBitmap(dimensions.width, dimensions.height, color.toArgb())
        }

        override fun calculateExpectedDimensions(density: Float, scale: IconScale): Bounds {
            val factor = scale.toFactor(density, width, height)
            return Bounds(0, 0, (width * factor).roundToInt(), (height * factor).roundToInt())
        }
    }

    /** An opaque bitmap of the color [argb]. */
    private class SolidBitmap(override val width: Int, override val height: Int, private val argb: Int = RED.toArgb()) :
        BitmapImageResource {
        override fun getRGBPixels(): IntArray = IntArray(width * height) { argb }

        override fun readPrefetchedPixel(pixels: IntArray, x: Int, y: Int): Int? = pixels.getOrNull(y * width + x)

        override fun getBandOffsetsToSRGB(): IntArray = intArrayOf(0, 1, 2, 3)
    }

    /** A layer that [LogicalRenderer] renders. */
    private object LogicalLayer : IconLayer {
        override val modifier: IconModifier = IconModifier
    }

    /**
     * A leaf layer of 24x24 logical pixels, which contain the zoom. It is measured in its context without the zoom, as
     * the layer of a legacy Swing icon is.
     */
    private class LogicalRenderer : IconLayerRenderer {
        override val layout: LayerLayout =
            applyLayout(
                IconModifier,
                object : LayerContent {
                    override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions {
                        val size = DefaultUnitsFactory.dp(24.0).compoundSize().asPixels(scaling.withoutZoom())
                        return Dimensions(size, size)
                    }

                    override fun hasNonRelativeScale(pass: MeasurePass): Boolean = false
                },
            )

        override fun render(paintingContext: LayerPaintingContext) = Unit
    }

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
        val recordingImage = RecordingImage(16, 16)
        lateinit var recordingRenderer: RecordingRenderer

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
            when {
                layer === ResizableLayer -> resizable
                layer === LogicalLayer -> LogicalRenderer()
                layer === RecordingLayer ->
                    RecordingRenderer(layer, recordingImage, renderingContext as DefaultRenderingContext).also {
                        recordingRenderer = it
                    }
                else -> super.createRenderer(layer, renderingContext)
            }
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
        const val SEARCH = "icons/search.svg"
        const val SEARCH_20 = "icons/search@20x20.svg"
        val RED = Color(0xFFFF0000)
        val BLUE = Color(0xFF0000FF)
    }
}
