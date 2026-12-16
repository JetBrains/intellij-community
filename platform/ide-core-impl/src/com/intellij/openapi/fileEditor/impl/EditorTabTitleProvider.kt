// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.text.HtmlChunk
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal

@OptIn(ExperimentalCoroutinesApi::class)
private val limitedDispatcher = Dispatchers.Default.limitedParallelism(2)

/**
 *
 * Provides a custom name / tooltip for the editor tab instead of filename / path.
 */
interface EditorTabTitleProvider : DumbAware {
  companion object {
    @JvmField
    @Internal
    val EP_NAME: ExtensionPointName<EditorTabTitleProvider> = ExtensionPointName("com.intellij.editorTabTitleProvider")
  }

  fun getEditorTabTitle(project: Project, file: VirtualFile): @NlsContexts.TabTitle String?

  @Experimental
  suspend fun getEditorTabTitleAsync(project: Project, file: VirtualFile): @NlsContexts.TabTitle String? {
    // Limit the parallelism of calculating the tab title.
    // Because it is quite extensively used when tabs are restored during project opening.
    // While implementations may perform long-running blocking operations, that may block all the threads of the coroutine pool.
    return withContext(limitedDispatcher) {
      getEditorTabTitle(project, file)
    }
  }

  /**
   * Provides custom tooltip content for an editor tab instead of the filename or path.
   *
   * Return tooltip content without the outer `<html>` element. The platform adds that element.
   * Use [HtmlChunk] for markup. Use [HtmlChunk.text] for plain text.
   */
  fun getEditorTabTooltipHtml(project: Project, virtualFile: VirtualFile): HtmlChunk? {
    @Suppress("DEPRECATION")
    val text = getEditorTabTooltipText(project, virtualFile) ?: return null
    // Use `raw` because returned text from `getEditorTabTooltipText` can contain HTML tags.
    return HtmlChunk.raw(text)
  }

  /** Returns `true` when this provider's tooltip already names its project. */
  @Internal
  fun hasProjectNameInEditorTabTooltip(project: Project, virtualFile: VirtualFile): Boolean = false

  /**
   * Returns `true` when the tooltip of the tab of [virtualFile] shows below the tab. The default place is the mouse pointer.
   * One provider that returns `true` is sufficient, also when another provider gives the content of the tooltip.
   */
  @Internal
  fun isEditorTabTooltipBelowTab(project: Project, virtualFile: VirtualFile): Boolean = false

  @Deprecated("Use getEditorTabTooltipHtml instead to avoid accidental HTML injections")
  fun getEditorTabTooltipText(project: Project, virtualFile: VirtualFile): @NlsContexts.Tooltip String? = null
}
