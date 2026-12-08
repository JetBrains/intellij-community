// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.icon

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.IntSize
import com.intellij.platform.icons.IconDescriptor
import com.intellij.platform.icons.IconIdentifier
import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.design.IconDesigner
import com.intellij.platform.icons.impl.DefaultIconManager
import com.intellij.platform.icons.impl.DefaultLayeredIconDescriptor
import com.intellij.platform.icons.impl.DefaultUnitsFactory
import com.intellij.platform.icons.impl.DeferredIconResolverService
import com.intellij.platform.icons.impl.layers.ShapeIconLayer
import com.intellij.platform.icons.impl.rendering.CoroutineBasedMutableIconUpdateFlow
import com.intellij.platform.icons.impl.rendering.DefaultIconRendererManager
import com.intellij.platform.icons.impl.rendering.DefaultImageModifiers
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.MutableIconUpdateFlowBase
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerRenderer
import com.intellij.platform.icons.layers.IconLayer
import com.intellij.platform.icons.modifiers.IconModifier
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.IconRenderer
import com.intellij.platform.icons.rendering.IconRendererManager
import com.intellij.platform.icons.rendering.ImageModifiers
import com.intellij.platform.icons.rendering.LayerPaintingContext
import com.intellij.platform.icons.rendering.MutableIconUpdateFlow
import com.intellij.platform.icons.rendering.RenderingContext
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.rendering.ThemeContext
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.jewel.runComposeTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * A Compose icon caches its drawing. So a change of the theme digest alone does not paint it again. An update of its
 * update flow paints it again, and the paint rebuilds the layer renderers once for the new digest. The IntelliJ
 * renderer manager gives its update flows an update after each LaF change for this reason.
 */
@OptIn(ExperimentalTestApi::class)
internal class IconThemeRefreshTest {
    private var previousManager: IconRendererManager? = null
    private var previousLayerManager: IconLayerManager? = null
    private var previousIconManager: IconManager? = null
    private val theme = MutableTheme()
    private lateinit var manager: CountingRendererManager

    @BeforeEach
    fun setUp() {
        previousManager = runCatching { IconRendererManager.getInstance() }.getOrNull()
        previousLayerManager = runCatching { IconLayerManager.getInstance() }.getOrNull()
        previousIconManager = runCatching { IconManager.getInstance() }.getOrNull()
        // created after the previous managers are saved: its constructor makes itself the layer manager
        manager = CountingRendererManager(theme)
        IconRendererManager.activate(manager)
        IconManager.activate(TestIconManager())
    }

    @AfterEach
    fun tearDown() {
        previousManager?.let { IconRendererManager.activate(it) }
        previousLayerManager?.let { IconLayerManager.setInstance(it) }
        previousIconManager?.let { IconManager.activate(it) }
    }

    @Test
    fun `a theme change paints a Compose icon again only after an update`() {
        val flow = SharedUpdateFlow()
        val renderer = manager.createRenderer(squareDescriptor(), manager.createRenderingContext(flow, null))
        assertEquals(1, manager.layerBuilds.get(), "the first build")

        runComposeTest({ IconBox(renderer, flow) }) {
            waitForIdle()
            assertEquals(1, manager.layerBuilds.get(), "the first paint")

            theme.digest = "second"
            waitForIdle()
            assertEquals(1, manager.layerBuilds.get(), "a digest change alone does not paint the icon")

            runOnIdle { flow.triggerUpdate() }
            waitForIdle()
            assertEquals(2, manager.layerBuilds.get(), "the update paints the icon with the new digest")

            runOnIdle { flow.triggerUpdate() }
            waitForIdle()
            assertEquals(2, manager.layerBuilds.get(), "an update without a digest change does not rebuild")
        }
    }

    @Test
    fun `an update that changes the size of the icon measures the icon again`() {
        val flow = SharedUpdateFlow()
        val renderer = SizedRenderer(squareDescriptor(), Dimensions(8, 8))

        runComposeTest({ Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1f, null, flow)) }) {
            waitForIdle()
            assertEquals(IntSize(8, 8), iconSize(), "the first size")

            renderer.size = Dimensions(12, 10)
            runOnIdle { flow.triggerUpdate() }
            waitForIdle()
            assertEquals(IntSize(12, 10), iconSize(), "the update measures the icon with the new size")
        }
    }

    /**
     * The update flow of the renderer manager limits its updates to one in 16 ms. A second update in that time comes at
     * its end, so the icon measures the last size.
     */
    @Test
    fun `the update flow of the renderer manager does not drop an update in its rate limit`() {
        val scope = CoroutineScope(SupervisorJob())
        try {
            val flow = CoroutineBasedMutableIconUpdateFlow(scope)
            val renderer = SizedRenderer(squareDescriptor(), Dimensions(8, 8))

            runComposeTest({ Box(Modifier.testTag(ICON_TAG).iconRender(renderer, 1f, null, flow)) }) {
                waitForIdle()
                assertEquals(IntSize(8, 8), iconSize(), "the first size")

                runOnIdle {
                    renderer.size = Dimensions(12, 10)
                    flow.triggerUpdate()
                    renderer.size = Dimensions(14, 6)
                    flow.triggerUpdate()
                }
                waitUntil(timeoutMillis = 5_000) { iconSize() == IntSize(14, 6) }
            }
        } finally {
            scope.cancel()
        }
    }

    /** An update before the first collector is kept for it, for example before a Compose icon starts to collect. */
    @Test
    fun `an update before the first collector reaches it`() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob())
            try {
                val flow = CoroutineBasedMutableIconUpdateFlow(scope)
                flow.triggerUpdate()

                assertEquals(1, withTimeout(5_000) { flow.first() })
            } finally {
                scope.cancel()
            }
        }
    }

    /**
     * The trailing update of the rate limit can wake before the end of the limit, for example with a coarse clock. It
     * waits for the end of the limit and is not dropped.
     */
    @Test
    fun `a trailing update that wakes before the end of the rate limit waits for it`() {
        runBlocking {
            val scope = CoroutineScope(SupervisorJob())
            try {
                val flow = EarlyWakeUpdateFlow(scope)
                val updates = async(start = CoroutineStart.UNDISPATCHED) { flow.take(2).toList() }
                flow.triggerUpdate()
                flow.triggerUpdate()

                assertEquals(2, withTimeout(5_000) { updates.await() }.size)
            } finally {
                scope.cancel()
            }
        }
    }

    /** An update flow whose delayed updates wake after 1 ms, before the end of the rate limit. */
    private class EarlyWakeUpdateFlow(private val scope: CoroutineScope) : MutableIconUpdateFlowBase() {
        override fun MutableSharedFlow<Int>.emitDelayed(delay: Long, value: Int) {
            scope.launch {
                delay(1)
                if (admitDelayedUpdate(value)) emit(value)
            }
        }

        override fun collectDynamic(flow: Flow<IconDescriptor>, handler: (IconDescriptor) -> Unit) = Unit
    }

    private fun ComposeUiTest.iconSize(): IntSize = onNodeWithTag(ICON_TAG).fetchSemanticsNode().size

    /** A renderer of the mutable size [size], as a theme change or a resolved deferred icon can cause. */
    private class SizedRenderer(override val iconDescriptor: IconDescriptor, @Volatile var size: Dimensions) :
        IconRenderer {
        override fun render(paintingContext: LayerPaintingContext) = Unit

        override fun calculateUsedDimensions(scaling: ScalingContext): Dimensions = size
    }

    @Composable
    private fun IconBox(renderer: IconRenderer, flow: MutableIconUpdateFlow) {
        Box(Modifier.iconRender(renderer, 1f, null, flow))
    }

    private fun squareDescriptor(): IconDescriptor =
        DefaultLayeredIconDescriptor(
            listOf(
                ShapeIconLayer(
                    DefaultUnitsFactory.sRGB(0f, 0f, 0f, 1f),
                    DefaultUnitsFactory.rectangle(DefaultUnitsFactory.dp(8.0), DefaultUnitsFactory.dp(8.0)),
                    IconModifier,
                )
            )
        )

    private companion object {
        const val ICON_TAG = "icon"
    }

    private class MutableTheme : ThemeContext {
        @Volatile var digest: String = "first"

        override fun digest(): String = digest
    }

    private class CountingRendererManager(private val theme: ThemeContext) : DefaultIconRendererManager() {
        private val imageProvider = ComposeImageResourceProvider()
        val layerBuilds = AtomicInteger()

        override fun createUpdateFlow(
            scope: CoroutineScope?,
            onUpdate: (suspend (Int) -> Unit)?,
        ): MutableIconUpdateFlow = SharedUpdateFlow()

        override fun createRenderingContext(
            updateFlow: MutableIconUpdateFlow,
            defaultImageModifiers: ImageModifiers?,
        ): RenderingContext =
            DefaultRenderingContext(updateFlow, defaultImageModifiers as? DefaultImageModifiers, theme, imageProvider)

        override fun createRenderer(layer: IconLayer, renderingContext: RenderingContext): IconLayerRenderer {
            layerBuilds.incrementAndGet()
            return super.createRenderer(layer, renderingContext)
        }
    }

    private class SharedUpdateFlow : MutableIconUpdateFlow {
        private val updates = MutableSharedFlow<Int>(extraBufferCapacity = 16)
        private val counter = AtomicInteger()

        override fun triggerUpdate() {
            updates.tryEmit(counter.incrementAndGet())
        }

        override fun triggerDelayedUpdate(delay: Long) {
            triggerUpdate()
        }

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
}
