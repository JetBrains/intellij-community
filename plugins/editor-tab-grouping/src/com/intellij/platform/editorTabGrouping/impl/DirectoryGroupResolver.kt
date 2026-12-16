// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.readAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Resolves tab groups without accessing Swing. */
internal open class DirectoryGroupResolver {
  open suspend fun resolve(files: List<TabFile>, byProject: Boolean): Map<TabFile, TabGroup?> = withContext(Dispatchers.Default) {
    readAction {
      files.associateWith { tab ->
        if (tab.file.isValid && !tab.project.isDisposed) EditorTabGroupingProvider.resolveGroup(tab, byProject) else null
      }
    }
  }
}
