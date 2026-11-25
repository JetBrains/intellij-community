// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.util.messages.Topic
import org.jetbrains.annotations.ApiStatus

/**
 * The UI events of the tabs of all projects of a workspace. The tab UI and the workspace manager publish them on [TOPIC] of
 * the workspace bus. A project manager subscribes for its whole life, and ignores the events of the tabs of other projects.
 */
@ApiStatus.Internal
interface EditorTabUiListener {
  companion object {
    @JvmField
    val TOPIC: Topic<EditorTabUiListener> = Topic(EditorTabUiListener::class.java, Topic.BroadcastDirection.NONE)
  }

  /** Before the removal of the tab of [composite]. It counts the change of the open set, then `beforeFileClosed`. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun beforeTabClosed(composite: EditorComposite)

  /**
   * The tab UI holds [composite] no more. It leaves the open set and is disposed, with no event. When no listener disposes
   * it, the workspace manager disposes it.
   */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun compositeReleased(composite: EditorComposite)

  /** After the removal of the tab of [composite]. It publishes `fileClosed`. */
  @RequiresEdt(generateAssertion = false /* IJPL-115548 */)
  fun tabClosed(composite: EditorComposite)

  /** Publishes the project `filePinStateChanged`. */
  @RequiresEdt
  fun tabPinStateChanged(composite: EditorComposite)

  /** The selection change of the workspace, with both sides. The listener takes the side of its project and publishes it. */
  @RequiresEdt
  fun selectionChanged(event: EditorTabSelectionEvent)
}
