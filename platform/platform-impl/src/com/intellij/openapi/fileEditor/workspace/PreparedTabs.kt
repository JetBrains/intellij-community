// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.EditorWindow
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.impl.EditorTabPresentation
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus

/**
 * The new composites of the tabs of [window] that [FileEditorManagerImpl.prepareTabs] gives, each with the presentation of
 * its tab. No window shows a new composite before [WorkspaceFileEditorManager.showTabs]. Release a set that you do not
 * show.
 */
@ApiStatus.Internal
class PreparedTabs internal constructor(
  internal val manager: FileEditorManagerImpl,
  /** The window of the prepare. Only this window can show the set. */
  internal val window: EditorWindow,
  internal val changes: List<WindowTabChange>,
  private val newComposites: Map<WindowTabChange.Replace, EditorComposite>,
  private val presentations: Map<EditorComposite, EditorTabPresentation>,
) {
  /** `true`: the set is shown or released. */
  internal var isUsed: Boolean = false

  /** The new composite of [change]. `null`: the prepare created no composite, so the tab of the old composite stays. */
  fun newComposite(change: WindowTabChange.Replace): EditorComposite? = newComposites[change]

  /** The presentation of the new tab of [composite], as the project computed it at the prepare. */
  internal fun presentationOf(composite: EditorComposite): EditorTabPresentation? = presentations[composite]

  /** Closes each new composite that is not disposed. After [WorkspaceFileEditorManager.showTabs], this does nothing. */
  @RequiresEdt
  fun release() {
    if (isUsed) {
      return
    }
    isUsed = true
    for (composite in newComposites.values) {
      if (!composite.isDisposed()) {
        manager.closeUnusedPhantomComposite(composite)
      }
    }
  }
}
