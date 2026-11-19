// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.shared.api

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
@Service(Service.Level.APP)
class XRayModeState {
  @Volatile
  var mode: XRayMode = XRayMode.DISABLED

  companion object {
    fun getInstance(): XRayModeState = ApplicationManager.getApplication().service()
  }
}
