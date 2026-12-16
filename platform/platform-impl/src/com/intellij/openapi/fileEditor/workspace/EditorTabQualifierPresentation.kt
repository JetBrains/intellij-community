// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.util.NlsContexts
import com.intellij.openapi.util.NlsSafe
import com.intellij.ui.tabs.TabInfo
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Shows the project qualifier on an editor tab.
 *
 * When the tabs of two projects show one title in one splitters, each of these tabs with a project name gets the name of
 * its project as the qualifier, see [WorkspaceFileEditorManager]. With no extension, the tab reads `<qualifier>: <title>`.
 * The first extension sets the text of the tab instead.
 */
@Internal
@Experimental
interface EditorTabQualifierPresentation {
  /**
   * Sets the text of [tab] from its [title] and its [qualifier].
   *
   * The platform calls this again after the default attributes of the tab change,
   * because [TabInfo] gives the new attributes only to a text of one fragment.
   */
  @RequiresEdt
  fun showTitle(tab: TabInfo, title: @NlsContexts.TabTitle String, qualifier: @NlsSafe String)

  companion object {
    @JvmField
    val EP_NAME: ExtensionPointName<EditorTabQualifierPresentation> = ExtensionPointName("com.intellij.editorTabQualifierPresentation")
  }
}
