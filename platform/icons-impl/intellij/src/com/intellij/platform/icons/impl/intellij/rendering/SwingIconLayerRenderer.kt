// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij.rendering

import com.intellij.ide.PowerSaveMode
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.ui.DeferredIcon
import com.intellij.ui.DeferredIconListener
import com.intellij.ui.scale.JBUIScale
import com.intellij.util.ui.EDT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import com.intellij.platform.icons.impl.rendering.DefaultImageResourceProvider
import com.intellij.platform.icons.rendering.ImageResource
import com.intellij.platform.icons.impl.rendering.layers.BaseImageIconLayerRenderer
import com.intellij.platform.icons.impl.rendering.layers.generateImageModifiers
import com.intellij.platform.icons.impl.layers.SwingIconLayer
import com.intellij.platform.icons.impl.rendering.DefaultRenderingContext
import com.intellij.platform.icons.impl.rendering.layers.CompoundSize
import com.intellij.platform.icons.impl.rendering.layers.LayerContent
import com.intellij.platform.icons.impl.rendering.layers.LayerLayout
import com.intellij.platform.icons.impl.rendering.layers.MeasurePass
import com.intellij.platform.icons.impl.rendering.layers.compoundSize
import com.intellij.platform.icons.impl.rendering.withoutZoom
import com.intellij.platform.icons.rendering.Dimensions
import com.intellij.platform.icons.rendering.ScalingContext
import com.intellij.platform.icons.impl.intellij.rendering.images.cachedImageIcon
import com.intellij.platform.icons.impl.intellij.rendering.images.legacySize
import com.intellij.platform.icons.impl.intellij.rendering.images.measuredIn
import com.intellij.platform.icons.impl.intellij.rendering.images.pendingDeferredIcons
import com.intellij.platform.icons.design.dp
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.Icon
import kotlin.coroutines.resume
import org.jetbrains.annotations.ApiStatus

class SwingIconLayerRenderer(
  override val layer: SwingIconLayer,
  override val renderingContext: DefaultRenderingContext
): BaseImageIconLayerRenderer() {
  /**
   * The image, the layout and the deferred icons of the legacy icon, from one read of the icon. A paint, a size read and
   * the coroutine that waits for the deferred icons replace it as a whole, so they never see a mix of two reads.
   *
   * @property pendingDeferredIcons the deferred icons that the legacy icon paints and that are not done, see
   * [pendingDeferredIcons]. When one of them is done, the state is read again.
   * @property resolvedOnEdt `false` for a read off the EDT, which can miss deferred icons and can see an evaluated
   * deferred icon as its placeholder. The first render on the EDT reads the state again.
   * @property zoom the IDE zoom of [layout]. A legacy icon that is no `CachedImageIcon` can change its logical size with
   * the zoom.
   * @property isCachedImageIcon `true` when the legacy icon paints a `CachedImageIcon`, see [cachedImageIcon]. Its design
   * size does not depend on the zoom. A read off the EDT can miss it.
   */
  private class State(
    val image: ImageResource,
    val layout: LayerLayout,
    val pendingDeferredIcons: List<DeferredIcon>,
    val resolvedOnEdt: Boolean,
    val zoom: Float,
    val isCachedImageIcon: Boolean,
  ) {
    fun with(image: ImageResource = this.image, layout: LayerLayout = this.layout, zoom: Float = this.zoom): State =
      State(image, layout, pendingDeferredIcons, resolvedOnEdt, zoom, isCachedImageIcon)
  }

  @Volatile
  private var state: State = resolveState()

  /**
   * A read off the EDT after a change of the zoom, before a render on the EDT reads [state] again. [image] and [layout]
   * share it, so a paint off the EDT gets both from one read. It is never written to [state], because a read off the EDT
   * can miss deferred icons.
   */
  @Volatile
  private var offEdtState: State? = null

  override var image: ImageResource
    get() = readState().image
    set(value) {
      val current = state
      state = current.with(image = value)
    }

  override var layout: LayerLayout
    get() = readState().layout
    set(value) {
      val current = state
      state = current.with(layout = value)
    }

  /**
   * The state at the current IDE zoom. On the EDT, it reads [state] again after a change of the zoom. Off the EDT, it
   * gives [offEdtState] for that zoom, and keeps [state] as it is.
   */
  private fun readState(): State {
    val current = state
    val zoom = JBUIScale.scale(1f)
    if (zoom == current.zoom) return current
    if (EDT.isCurrentThreadEdt()) {
      refreshForZoom()
      return state
    }
    // the design size of a `CachedImageIcon` does not depend on the zoom
    if (current.resolvedOnEdt && current.isCachedImageIcon) return current
    offEdtState?.takeIf { it.zoom == zoom }?.let { return it }
    return resolveState().also { offEdtState = it }
  }

  /** Reads the image, the layout and the deferred icons of the legacy icon. */
  private fun resolveState(): State {
    val pending = layer.legacyIcon.pendingDeferredIcons()
    val image = createImageResource()
    return State(
      image,
      legacyLayout(image),
      pending.orEmpty(),
      resolvedOnEdt = pending != null,
      JBUIScale.scale(1f),
      isCachedImageIcon = layer.legacyIcon.cachedImageIcon() != null,
    )
  }

  /**
   * Reads the size of a legacy icon again when the IDE zoom changed. The design size of a `CachedImageIcon` does not
   * depend on the zoom, so its image and its layout are kept, together with the size variants that the image found.
   * The state is written on the EDT only, so a read off the EDT never replaces a read on the EDT.
   */
  private fun refreshForZoom() {
    if (!EDT.isCurrentThreadEdt()) return
    val current = state
    val zoom = JBUIScale.scale(1f)
    if (zoom == current.zoom) return
    state = if (current.resolvedOnEdt && current.isCachedImageIcon) current.with(zoom = zoom) else resolveState()
    offEdtState = null
  }

  /**
   * The layout of the legacy icon at its size, see [legacySize]. The renderer applies the IDE zoom to a design size. A
   * logical size already contains the zoom, so it is measured in the context without the zoom (see [withoutZoom]): an
   * icon of a fixed odd size keeps that size. It is the size of the artwork that the image modifiers select, as the
   * image paints it.
   */
  private fun legacyLayout(image: ImageResource): LayerLayout {
    val size = legacySize(layer.legacyIcon.measuredIn(layer.generateImageModifiers(renderingContext)))
    if (size.width <= 0 || size.height <= 0) return applyLayout(image)
    val width = size.width.dp.compoundSize()
    val height = size.height.dp.compoundSize()
    if (size.isLogical) return applyLayout(layer.modifier, LogicalSize(width, height))
    return applyLayout(layer.modifier, width, height)
  }

  /** A size in logical pixels, which already contains the zoom. It is measured in the context without the zoom. */
  private class LogicalSize(private val width: CompoundSize, private val height: CompoundSize) : LayerContent {
    override fun measure(scaling: ScalingContext, pass: MeasurePass): Dimensions {
      val logical = scaling.withoutZoom()
      return Dimensions(width.asPixels(logical), height.asPixels(logical))
    }

    override fun hasNonRelativeScale(pass: MeasurePass): Boolean = false
  }
  private val isPending = AtomicBoolean(false)

  @ApiStatus.Internal
  override fun beforeRender() {
    checkForUpdatesIfNeeded()
    refreshForZoom()
  }

  /**
   * Reads the state again on the EDT when it can be out of date, and updates the icon. The state is out of date after a
   * read off the EDT, or when a deferred icon in it is done. A composite paints its deferred icon without a component to
   * repaint, so the renderer also waits for the notification of a pending deferred icon.
   *
   * The read always runs in a coroutine and ends with an update. This function runs during a render, after the layout
   * used the old size, so a read here would paint the new image clipped to the old size. After the update, the next
   * render checks again, for example for a deferred icon in the result of an evaluated one. So the coroutine does not
   * wait for an icon that nobody paints any more.
   */
  private fun checkForUpdatesIfNeeded() {
    // the state of the deferred icons is read on the EDT only
    if (!EDT.isCurrentThreadEdt()) return
    val current = state
    // a state read off the EDT is read again one time, also in the power save mode, which only stops the waits
    if (current.resolvedOnEdt && (current.pendingDeferredIcons.isEmpty() || PowerSaveMode.isEnabled())) return
    if (isPending.getAndSet(true)) return
    IconUpdateService.getInstance().scope.launch {
      withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
        try {
          if (current.resolvedOnEdt) {
            suspendUntilAnyDeferredIconIsDone(current.pendingDeferredIcons)
          }
          state = resolveState()
        }
        finally {
          isPending.set(false)
        }
        renderingContext.updateFlow.triggerUpdate()
      }
    }
  }

  private fun createImageResource(): ImageResource {
    val provider = renderingContext.imageResourceProvider as? DefaultImageResourceProvider
    if (provider == null) error("Swing Icon fallback is only supported with DefaultImageResourceProvider")
    return provider.fromSwingIcon(layer.legacyIcon, layer.generateImageModifiers(renderingContext), renderingContext.theme)
  }

  /**
   * Suspends until one of [deferredIcons] is done. It runs on the UI thread, because an icon gets done on that thread.
   * If an icon gets done after the check of the caller and before the subscription, the subscription misses the
   * notification. So this function checks the icons again in the same event of the UI thread as the subscription, as
   * `DeferredIconImpl.awaitEvaluation` does.
   */
  private suspend fun suspendUntilAnyDeferredIconIsDone(deferredIcons: List<DeferredIcon>) {
    if (deferredIcons.any { it.isDone }) return
    val connection = ApplicationManager.getApplication().messageBus.simpleConnect()
    try {
      suspendCancellableCoroutine { continuation ->
        val listener = object : DeferredIconListener {
          override fun evaluated(deferred: DeferredIcon, result: Icon) {
            // the first notification resumes the coroutine, the others come before the disconnection
            if (continuation.isActive && deferredIcons.any { it === deferred }) {
              continuation.resume(Unit)
            }
          }
        }
        connection.subscribe(DeferredIconListener.TOPIC, listener)
      }
    }
    finally {
      connection.disconnect()
    }
  }
}