// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.javaFX.sceneBuilder

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import org.jetbrains.annotations.ApiStatus
import java.net.URLClassLoader
import java.util.function.Supplier

/**
 * Holds the class loader of the scene builder for all projects.
 * JavaFX starts only in the first class loader that loads its native libraries, so a second class loader cannot show a scene builder.
 */
@ApiStatus.Internal
@Service(Service.Level.APP)
class SceneBuilderClassLoaderService : Disposable {
  private var loader: URLClassLoader? = null

  @Synchronized
  fun getOrCreateLoader(factory: Supplier<URLClassLoader>): URLClassLoader =
    loader ?: factory.get().also { loader = it }

  @Synchronized
  fun getLoaderIfCreated(): URLClassLoader? = loader

  /**
   * Call it only when the class loader has no Scene Builder Kit or no JavaFX. JavaFX then did not start in it.
   */
  @Synchronized
  fun resetLoader() {
    loader = null
  }

  @Synchronized
  override fun dispose() {
    runCatching { loader?.close() }
  }

  companion object {
    @JvmStatic
    fun getInstance(): SceneBuilderClassLoaderService = service()
  }
}
