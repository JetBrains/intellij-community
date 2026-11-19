// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.shared.api

import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

@ApiStatus.Internal
interface XRayStageListener {
  fun stagesChanged(key: String, stage: InlayHintStage)
  fun stagesReloaded()

  companion object {
    @Topic.AppLevel
    val TOPIC: Topic<XRayStageListener> = Topic(XRayStageListener::class.java)
  }
}
