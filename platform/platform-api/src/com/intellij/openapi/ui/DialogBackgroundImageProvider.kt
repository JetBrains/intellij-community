// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.ui

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.util.registry.Registry
import com.intellij.ui.ExperimentalUI
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus.Internal
import java.awt.Image

@Internal
interface DialogBackgroundImageProvider {
  companion object {
    @JvmStatic
    fun getInstance(): DialogBackgroundImageProvider = ApplicationManager.getApplication().service()
  }

  val isAvailable: Boolean get() = ExperimentalUI.isNewUI() && Registry.`is`("ide.onboarding.background.enabled", true)

  fun setBackgroundImageToDialog(dialog: DialogWrapper, image: Image?)

  /**
   * Removes the current image of [dialog], loads the image for the current theme and sets it to [dialog].
   * The function blocks the calling thread for a maximum of 300 ms.
   * If the image is not loaded in this time, the function sets it later, when it is loaded.
   * A later call of [setBackgroundImageToDialog] or a theme change cancels this late set.
   */
  @RequiresEdt
  fun setBackgroundImageToDialog(dialog: DialogWrapper)

  /**
   * Returns true if [dialog] has a background image or waits for a late image.
   */
  fun hasBackgroundImage(dialog: DialogWrapper): Boolean
}