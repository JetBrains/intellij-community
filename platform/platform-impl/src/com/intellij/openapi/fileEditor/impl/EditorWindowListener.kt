// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus
import java.util.EventListener

@ApiStatus.Internal
fun interface EditorWindowListener : EventListener {
  /**
   * Runs after the splitters of [manager] change their current window, its selected composite, or their focus order.
   * The event comes late and can cover several changes, so read the current state from [manager].
   */
  @RequiresEdt
  fun currentWindowChanged(manager: FileEditorManagerImpl)

  companion object {
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<EditorWindowListener> = Topic(EditorWindowListener::class.java, Topic.BroadcastDirection.NONE, true)
  }
}
