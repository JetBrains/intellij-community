// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.vfs.VirtualFile

/** A pre-close check of a test. [count] is the number of its runs, one for each request. */
internal class CountingPreCloseCheck(private val canClose: (VirtualFile) -> Boolean) : EditorTabPreCloseCheck {
  var count: Int = 0
    private set

  override fun filterTabsToClose(composites: List<EditorComposite>): List<EditorComposite> {
    count++
    return composites.filter { canClose(it.file) }
  }
}
