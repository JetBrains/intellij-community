// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.LafManagerListener
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.util.BackgroundTaskUtil
import com.intellij.openapi.ui.DialogBackgroundImageProvider
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.ui.ClientProperty
import com.intellij.ui.IslandsState
import com.intellij.util.SVGLoader
import com.intellij.util.ui.JBInsets
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.Image
import java.net.URL
import java.util.Optional
import java.util.concurrent.TimeUnit

@Internal
abstract class DialogBackgroundImageProviderBase : DialogBackgroundImageProvider {
  open fun getImageUrl(isDark: Boolean, isIslands: Boolean): URL? = null

  override fun setBackgroundImageToDialog(dialog: DialogWrapper) {
    setBackgroundImageToDialog(dialog, null)
    val isDark = LafManager.getInstance().currentUIThemeLookAndFeel?.isDark ?: true
    val imageUrl = getImageUrl(isDark, IslandsState.isEnabled())?.takeIf { isAvailable && it.path.endsWith(".svg") } ?: return

    val request = Disposer.newDisposable(dialog.disposable, "late background image request")
    ClientProperty.put(dialog.rootPane, LATE_IMAGE_REQUEST_KEY, request)
    ApplicationManager.getApplication().messageBus.connect(request).subscribe(LafManagerListener.TOPIC, LafManagerListener {
      removeLateImageRequest(dialog)
    })

    val startNanos = System.nanoTime()
    val loaded = BackgroundTaskUtil.computeInBackgroundAndTryWait({ Optional.ofNullable(loadImage(imageUrl)) }, { lateResult ->
      val loadingMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
      LOG.warn("Onboarding image loading took $loadingMillis ms, longer than $LOADING_TIMEOUT_MILLIS ms")
      ApplicationManager.getApplication().invokeLater({
        if (!dialog.isDisposed && ClientProperty.get(dialog.rootPane, LATE_IMAGE_REQUEST_KEY) === request) {
          setBackgroundImageToDialog(dialog, lateResult.orElse(null))
        }
      }, ModalityState.any())
    }, LOADING_TIMEOUT_MILLIS)
    if (loaded != null) {
      setBackgroundImageToDialog(dialog, loaded.orElse(null))
    }
  }

  private fun loadImage(imageUrl: URL): Image? {
    try {
      return SVGLoader.load(imageUrl, 1f)
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("Onboarding image loading failed: $imageUrl", e)
      return null
    }
  }

  private fun removeLateImageRequest(dialog: DialogWrapper) {
    val request = ClientProperty.get(dialog.rootPane, LATE_IMAGE_REQUEST_KEY) ?: return
    ClientProperty.remove(dialog.rootPane, LATE_IMAGE_REQUEST_KEY)
    Disposer.dispose(request)
  }

  override fun setBackgroundImageToDialog(dialog: DialogWrapper, image: Image?) {
    removeLateImageRequest(dialog)
    var didHaveImage = false

    ClientProperty.get(dialog.rootPane, BACKGROUND_IMAGE_DISPOSABLE_KEY)?.let { previousDisposable ->
      didHaveImage = true
      Disposer.dispose(previousDisposable)
      ClientProperty.remove(dialog.rootPane, BACKGROUND_IMAGE_DISPOSABLE_KEY)
    }

    if (image == null) {
      if (didHaveImage) {
        dialog.rootPane.repaint()
      }
      return
    }

    val disposable = Disposer.newDisposable(dialog.disposable)
    ClientProperty.put(dialog.rootPane, BACKGROUND_IMAGE_DISPOSABLE_KEY, disposable)

    IdeBackgroundUtil.createTemporaryBackgroundTransform(dialog.rootPane,
                                                         image,
                                                         IdeBackgroundUtil.Fill.SCALE,
                                                         IdeBackgroundUtil.Anchor.CENTER,
                                                         1f,
                                                         JBInsets.emptyInsets(),
                                                         disposable)

    dialog.rootPane.repaint()
  }

  override fun hasBackgroundImage(dialog: DialogWrapper): Boolean =
    ClientProperty.get(dialog.rootPane, BACKGROUND_IMAGE_DISPOSABLE_KEY) != null ||
    ClientProperty.get(dialog.rootPane, LATE_IMAGE_REQUEST_KEY) != null

  companion object {
    private val BACKGROUND_IMAGE_DISPOSABLE_KEY: Key<Disposable> = Key.create("ide.background.image.provider.background.image")
    private val LATE_IMAGE_REQUEST_KEY: Key<Disposable> = Key.create("ide.background.image.provider.late.image.request")
    private const val LOADING_TIMEOUT_MILLIS: Long = 300
    private val LOG = Logger.getInstance(DialogBackgroundImageProviderBase::class.java)
  }
}