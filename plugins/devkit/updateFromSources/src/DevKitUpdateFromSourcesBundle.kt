// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.devkit.updateFromSources

import com.intellij.DynamicBundle
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey

internal object DevKitUpdateFromSourcesBundle {
  private const val BUNDLE_FQN: @NonNls String = "messages.DevKitUpdateFromSourcesBundle"
  private val BUNDLE = DynamicBundle(DevKitUpdateFromSourcesBundle::class.java, BUNDLE_FQN)

  fun message(key: @PropertyKey(resourceBundle = BUNDLE_FQN) String, vararg params: Any): @Nls String = BUNDLE.getMessage(key, *params)
}
