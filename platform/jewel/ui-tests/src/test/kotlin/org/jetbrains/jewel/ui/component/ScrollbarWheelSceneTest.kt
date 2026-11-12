// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.coroutines.CoroutineContext
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import org.jetbrains.jewel.foundation.scroll.Scroll2DState
import org.jetbrains.jewel.intui.standalone.theme.IntUiTheme
import org.junit.jupiter.api.Test

/**
 * Sends real AWT wheel events to a scene that draws one frame after each event, as a window does. The test clock of
 * `runComposeUiTest` runs frames in a different order.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ScrollbarWheelSceneTest {
    @Test
    fun `a notched wheel over the horizontal scrollbar keeps scrolling while the notches come`() {
        assertKeepsScrolling(Offset(WIDTH / 2f, HEIGHT - 6f), sideways = false)
    }

    @Test
    fun `a sideways notched wheel over the vertical scrollbar keeps scrolling while the notches come`() {
        assertKeepsScrolling(Offset(WIDTH - 6f, HEIGHT / 2f), sideways = true)
    }

    private fun assertKeepsScrolling(position: Offset, sideways: Boolean) {
        val state = Scroll2DState()
        val source = JPanel()
        var frameNanos = 0L
        lateinit var scene: ImageComposeScene
        fun onEdt(block: () -> Unit) {
            SwingUtilities.invokeAndWait(block)
        }
        fun distance() = if (sideways) state.value.x else state.value.y

        onEdt {
            scene =
                ImageComposeScene(WIDTH, HEIGHT, Density(2f), coroutineContext = EdtDispatcher) {
                    IntUiTheme {
                        Scrollable2DContainer(Modifier.fillMaxSize(), scrollState = state) {
                            Box(Modifier.size(5000.dp, 5000.dp))
                        }
                    }
                }
            scene.render(frameNanos)
            scene.sendPointerEvent(PointerEventType.Enter, position)
            scene.sendPointerEvent(PointerEventType.Move, position)
        }
        try {
            val distances =
                List(NOTCHES) {
                    onEdt {
                        val modifiers = if (sideways) MouseEvent.SHIFT_DOWN_MASK else 0
                        val awtEvent = notch(source, modifiers, position)
                        val delta = if (sideways) Offset(1f, 0f) else Offset(0f, 1f)
                        scene.sendPointerEvent(PointerEventType.Scroll, position, delta, nativeEvent = awtEvent)
                        frameNanos += FRAME_NANOS
                        scene.render(frameNanos)
                    }
                    onEdt {}
                    distance()
                }

            val lastQuarter = distances.takeLast(NOTCHES / 4)
            assertTrue(
                lastQuarter.last() > lastQuarter.first(),
                "The scroll stopped while the notches came: $distances",
            )
        } finally {
            onEdt { scene.close() }
        }
    }

    private fun notch(source: JPanel, modifiers: Int, position: Offset) =
        MouseWheelEvent(
            source,
            MouseEvent.MOUSE_WHEEL,
            System.currentTimeMillis(),
            modifiers,
            position.x.toInt(),
            position.y.toInt(),
            0,
            0,
            0,
            false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL,
            1,
            1,
            1.0,
        )

    private object EdtDispatcher : CoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            SwingUtilities.invokeLater(block)
        }
    }

    private companion object {
        const val WIDTH = 800
        const val HEIGHT = 400
        const val NOTCHES = 60
        const val FRAME_NANOS = 8_000_000L
    }
}
