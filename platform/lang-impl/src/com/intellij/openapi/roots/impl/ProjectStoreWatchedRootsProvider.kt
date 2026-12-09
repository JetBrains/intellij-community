// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.openapi.diagnostic.trace
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.WatchedRootsProvider
import com.intellij.project.stateStore
import kotlin.io.path.invariantSeparatorsPathString

internal class ProjectStoreWatchedRootsProvider : WatchedRootsProvider {
  override fun getRootsToWatch(project: Project): Set<String> {
    val store = project.stateStore
    val projectFilePath = store.projectFilePath
    val directoryStorePath = store.directoryStorePath
    if (directoryStorePath != null && projectFilePath.startsWith(directoryStorePath)) {
      return emptySet()
    }

    val paths = setOf(projectFilePath.invariantSeparatorsPathString, store.workspacePath.invariantSeparatorsPathString)
    WATCH_ROOTS_LOG.trace { "  project store: ${paths}" }
    return paths
  }
}
