// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.icons.impl.intellij

import com.intellij.openapi.util.IconLoader
import com.intellij.platform.icons.IconManager
import com.intellij.platform.icons.impl.rendering.layers.IconLayerManager
import com.intellij.platform.icons.rendering.IconRendererManager
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext

/**
 * Activates [IntelliJIconManager] for each test. After the test, it activates the [IconManager], the
 * [IconRendererManager] and the [IconLayerManager] that were active before the test.
 *
 * With [legacyIconLoader], it also activates [IconLoader] for the test and deactivates it after the test.
 *
 * Register it on a field: `@JvmField @RegisterExtension val iconManagers = IntelliJIconManagerExtension()`.
 */
class IntelliJIconManagerExtension(private val legacyIconLoader: Boolean = false) : BeforeEachCallback, AfterEachCallback {
  private var previousIconManager: IconManager? = null
  private var previousRendererManager: IconRendererManager? = null
  private var previousLayerManager: IconLayerManager? = null

  override fun beforeEach(context: ExtensionContext) {
    previousIconManager = instanceOrNull { IconManager.getInstance() }
    previousRendererManager = instanceOrNull { IconRendererManager.getInstance() }
    previousLayerManager = instanceOrNull { IconLayerManager.getInstance() }
    IntelliJIconManager.activate()
    if (legacyIconLoader) {
      IconLoader.activate()
    }
  }

  override fun afterEach(context: ExtensionContext) {
    if (legacyIconLoader) {
      IconLoader.deactivate()
    }
    previousIconManager?.let { IconManager.activate(it) }
    previousRendererManager?.let { IconRendererManager.activate(it) }
    previousLayerManager?.let { IconLayerManager.setInstance(it) }
  }
}

/** The instance that [getInstance] gives, or `null` when no instance is set and [getInstance] throws. */
private fun <T : Any> instanceOrNull(getInstance: () -> T): T? =
  try {
    getInstance()
  }
  catch (_: IllegalStateException) {
    null
  }
