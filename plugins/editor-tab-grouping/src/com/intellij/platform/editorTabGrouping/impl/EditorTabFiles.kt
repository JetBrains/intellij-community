// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.fileEditor.EditorTabKey
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.ui.tabs.TabInfo

/** The file of an editor tab, of a drop preview, or of a tab with a file object. */
internal fun tabFile(info: TabInfo): VirtualFile? {
  return when (val tabObject = info.`object`) {
    is EditorTabKey -> tabObject.file
    else -> tabObject as? VirtualFile
  }
}
