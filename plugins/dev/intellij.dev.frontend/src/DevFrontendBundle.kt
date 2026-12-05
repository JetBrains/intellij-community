// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.dev.frontend

import com.intellij.DynamicBundle
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey

@NonNls
private const val BUNDLE_FQN = "messages.DevFrontendBundle"

internal object DevFrontendBundle {
  private val BUNDLE = DynamicBundle(DevFrontendBundle::class.java, BUNDLE_FQN)

  @Nls
  @JvmStatic
  fun message(@PropertyKey(resourceBundle = BUNDLE_FQN) key: String, vararg params: Any): String =
    BUNDLE.getMessage(key, *params)
}
