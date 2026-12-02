// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.DynamicBundle
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey

@NonNls
internal const val CONTAINER_ENGINE_SETTINGS_BUNDLE = "messages.ContainerEngineSettingsBundle"

internal object ContainerEngineSettingsBundle {
  private val instance = DynamicBundle(ContainerEngineSettingsBundle::class.java, CONTAINER_ENGINE_SETTINGS_BUNDLE)

  fun message(key: @PropertyKey(resourceBundle = CONTAINER_ENGINE_SETTINGS_BUNDLE) String, vararg params: Any): @Nls String =
    instance.getMessage(key, *params)
}
