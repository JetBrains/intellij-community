// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.idea.AppMode
import com.intellij.openapi.diagnostic.logger
import com.intellij.platform.productMode.ProductMode
import com.intellij.util.PlatformUtils
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicReference

/**
 * The product mode of the current process.
 *
 * The initial mode comes from the `intellij.platform.product.mode` system property.
 * A process may then move to another mode without a restart. The JetBrains Client light session moves
 * `LIGHT_REMOTE -> LIGHT_WITH_RD_CONNECTION -> FRONTEND`, and the standalone JetBrains Focus product
 * moves `LIGHT_MONOLITH -> MONOLITH` and back.
 * [transitionTo] performs the move, and [allowedTargets] declares which moves are legal.
 *
 * Read the mode from product code through [com.intellij.platform.ide.productMode.IdeProductMode].
 * That service needs no application, but it does need the platform. Use this object directly only
 * from code that runs before or below the application, such as the plugin subsystem.
 */
@ApiStatus.Internal
object CurrentProductMode {
  val value: ProductMode
    get() = state.get()

  private val initialMode = computeInitialProductMode()
  private val state = AtomicReference(initialMode)

  /**
   * The modes that [from] may move to in one step, in a process that started in [initial].
   * [TRANSITIONS] holds the forward moves. The standalone JetBrains Focus product also returns from
   * [ProductMode.MONOLITH] to [ProductMode.LIGHT_MONOLITH], the mode it started in. A process that
   * started in another mode has no light mode to return to.
   */
  @VisibleForTesting
  fun allowedTargets(from: ProductMode, initial: ProductMode = initialMode): Set<ProductMode> {
    if (from == ProductMode.MONOLITH && initial == ProductMode.LIGHT_MONOLITH) {
      return setOf(ProductMode.LIGHT_MONOLITH)
    }
    return TRANSITIONS[from].orEmpty()
  }

  /**
   * Moves the process into [target] and loads no plugin module.
   *
   * Do not call this. A mode change takes effect only through the module set that the mode implies,
   * so call `DynamicPlugins.reconfigure(targetProductMode = target)` instead. It performs this move
   * and brings the plugin set with it.
   *
   * @return `false` when [allowedTargets] does not allow the move from the current mode. A second call
   * with the same target therefore returns `false`, because the first call already moved the mode.
   */
  @VisibleForTesting
  fun transitionTo(target: ProductMode): Boolean {
    while (true) {
      val current = state.get()
      if (target !in allowedTargets(current)) {
        return false
      }
      if (state.compareAndSet(current, target)) {
        logger<CurrentProductMode>().info("Product mode moved from '${current.id}' to '${target.id}'")
        return true
      }
    }
  }

  @TestOnly
  fun <R> withProductMode(mode: ProductMode, body: () -> R): R {
    val previous = state.get()
    state.set(mode)
    try {
      return body()
    }
    finally {
      state.set(previous)
    }
  }

  private fun computeInitialProductMode(): ProductMode {
    val explicitValue = System.getProperty(PRODUCT_MODE_PROPERTY)
    if (explicitValue != null) {
      val mode = ProductMode.findById(explicitValue)
                 ?: error("Unknown mode '$explicitValue' specified in '$PRODUCT_MODE_PROPERTY' system property")
      logger<CurrentProductMode>().info("Product mode '${mode.id}' comes from the '$PRODUCT_MODE_PROPERTY' system property")
      return mode
    }
    // No property, so infer the mode. A distribution that uses the modular loader always sets the property
    // for every mode except JetBrains Focus's, so most products reach this branch only in a dev build or a
    // run from sources. JetBrains Focus sets no property at all, so this inference is its only source of the
    // mode: a remote dev host launch, such as `serverMode`, makes it a BACKEND, and any other launch makes it
    // LIGHT_MONOLITH.
    val mode = when {
      AppMode.isRemoteDevHost() -> ProductMode.BACKEND
      PlatformUtils.isJetBrainsClient() -> ProductMode.FRONTEND
      PlatformUtils.getPlatformPrefix() == PlatformUtils.UNIFIED_IDE_PREFIX -> ProductMode.LIGHT_MONOLITH
      else -> ProductMode.MONOLITH
    }
    logger<CurrentProductMode>().info("Product mode '${mode.id}' is inferred; '$PRODUCT_MODE_PROPERTY' is not set")
    return mode
  }

  private val TRANSITIONS: Map<ProductMode, Set<ProductMode>> = mapOf(
    ProductMode.LIGHT_REMOTE to setOf(ProductMode.LIGHT_WITH_RD_CONNECTION),
    ProductMode.LIGHT_WITH_RD_CONNECTION to setOf(ProductMode.FRONTEND),
    ProductMode.LIGHT_MONOLITH to setOf(ProductMode.MONOLITH),
  )

  private const val PRODUCT_MODE_PROPERTY = "intellij.platform.product.mode"
}
