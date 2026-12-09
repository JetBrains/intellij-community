// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.markdown.editor.livepreview

import com.intellij.openapi.editor.Editor
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

/**
 * Gets each change of the live preview state of an editor on the backend.
 * The frontend sends each change of the state to the backend, so the listener also works in split mode.
 */
@ApiStatus.Internal
fun interface MarkdownLivePreviewStateListener {
  /** The [previousSpecSet] is the spec set before the change, and the [specSet] is the spec set after it. */
  @RequiresEdt
  fun stateChanged(editor: Editor, previousSpecSet: MarkdownLivePreviewSpecSet?, specSet: MarkdownLivePreviewSpecSet?)

  companion object {
    @Topic.AppLevel
    @JvmField
    val TOPIC: Topic<MarkdownLivePreviewStateListener> =
      Topic(MarkdownLivePreviewStateListener::class.java, Topic.BroadcastDirection.NONE)
  }
}
