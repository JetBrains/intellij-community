// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.FileEntry
import com.intellij.ui.tabs.TabInfo
import kotlinx.coroutines.CoroutineScope
import javax.swing.Icon

/** One saved tab. The project manager prepares it off the EDT. */
internal class RestoredTab(
  @JvmField val file: VirtualFile,
  @JvmField val fileEntry: FileEntry,
  @JvmField val cachedTabIcon: Icon?,
  @JvmField val customizer: (TabInfo) -> Unit,
  /**
   * The promise. On the EDT, at most one time. It adds the composite to the open set. `null`: no tab.
   * `tree` is the scope of the splitters of the window of the tab.
   */
  @JvmField val createComposite: (tree: CoroutineScope) -> EditorComposite?,
)
