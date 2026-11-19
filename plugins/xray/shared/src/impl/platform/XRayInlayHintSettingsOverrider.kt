// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.xray.shared.impl.platform

import com.intellij.codeInsight.hints.DeclarativeInlayHintSettingsKey
import com.intellij.codeInsight.hints.InlayHintSettingsKey
import com.intellij.codeInsight.hints.InlayHintSettingsOverrider
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.xray.shared.api.XRayModeState
import com.intellij.xray.shared.impl.service.XRayStageStore

internal fun hasOptions(providerId: String): Boolean =
  InlayHintsProviderExtensionBean.EP
    .getByGroupingKey(providerId, XRayInlayHintSettingsOverrider::class.java) { it.requiredProviderId() }
    .any { it.options.isNotEmpty() }

internal class XRayInlayHintSettingsOverrider : InlayHintSettingsOverrider {
  override fun isEnabled(key: InlayHintSettingsKey): Boolean? {
    if (key is DeclarativeInlayHintSettingsKey && key.optionId == null && hasOptions(key.providerId)) return null

    val service = XRayModeState.getInstance()
    val store = XRayStageStore.getInstanceOrNull() ?: return null
    val storedStage = store.findStage(key)

    return storedStage?.isVisibleIn(service.mode)
  }
}
