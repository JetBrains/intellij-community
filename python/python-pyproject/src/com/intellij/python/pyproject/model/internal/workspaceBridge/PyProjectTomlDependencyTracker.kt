// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.workspaceBridge

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.platform.backend.workspace.WorkspaceModelChangeListener
import com.intellij.platform.backend.workspace.WorkspaceModelTopics
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.util.disposeOnCompletion
import kotlinx.coroutines.CoroutineScope

/**
 * Changes when the record of a `pyproject.toml` gets other dependencies, see [PyProjectTomlWorkspaceEntity.dependencies].
 * The listener runs in the write action of the change, so a cache that reads the tracker after the change sees it.
 */
@Service(Service.Level.PROJECT)
internal class PyProjectTomlDependencyTracker(project: Project, scope: CoroutineScope) : SimpleModificationTracker() {
  init {
    val connectionDisposable = Disposer.newDisposable("PyProjectTomlDependencyTracker")
    project.messageBus.connect(connectionDisposable).subscribe(WorkspaceModelTopics.CHANGED, object : WorkspaceModelChangeListener {
      override fun changed(event: VersionedStorageChange) {
        if (event.getChanges(PyProjectTomlWorkspaceEntity::class.java).any { it.oldEntity?.dependencies != it.newEntity?.dependencies }) {
          incModificationCount()
        }
      }
    })
    connectionDisposable.disposeOnCompletion(scope)
  }

  companion object {
    fun getInstance(project: Project): PyProjectTomlDependencyTracker = project.service()
  }
}
