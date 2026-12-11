// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide

import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

/**
 * Tells that the user asked for the running application again while it has no visible frame. The user started the
 * application again with no arguments, or clicked its Dock icon on macOS.
 *
 * With a visible frame, the platform tells no listener. A product that can run with no frame opens a window in
 * [appReopenRequested].
 *
 * The platform also tells the listeners while a modal dialog shows. A listener checks the modality itself, and it does
 * only UI work in [appReopenRequested].
 */
@ApiStatus.Internal
interface AppReopenRequestListener {
  @RequiresEdt
  fun appReopenRequested()

  companion object {
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<AppReopenRequestListener> = Topic(AppReopenRequestListener::class.java, Topic.BroadcastDirection.NONE)
  }
}
