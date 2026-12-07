// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex

import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.workspaceModel.core.fileIndex.impl.WorkspaceFileIndexEx
import org.jetbrains.annotations.ApiStatus

/**
 * A search scope that tells which file sets of the workspace hold its files.
 *
 * A caller that knows all file sets of a file can thus reject the file without a call of `contains`.
 * An index can keep the file sets of each file for this purpose.
 */
@ApiStatus.Internal
interface FileSetSearchScope {
  /**
   * Returns the file sets of the scope, or `null` when the scope cannot tell them.
   *
   * The scope takes them from the entities of the workspace model that it stands for, not from its roots.
   * A root can hold file sets of several entities, and only the entity tells which of them belong to the scope.
   *
   * The result is a bound: each file of the scope is below the root of one of these file sets.
   * A file that is below none of them is not in the scope. For each other file, `contains` decides.
   */
  fun fileSets(): Collection<WorkspaceFileSet>?
}

/**
 * Returns the file sets that [project] holds for the entity with [entityId] and that pass [filter].
 * Returns `null` when the workspace model has no such entity.
 */
@ApiStatus.Internal
fun fileSetsOfEntity(
  project: Project,
  entityId: SymbolicEntityId<*>,
  filter: (WorkspaceFileSetWithCustomData<*>) -> Boolean,
): Collection<WorkspaceFileSet>? =
  entityId.resolve(WorkspaceModel.getInstance(project).currentSnapshot)?.let { entity ->
    WorkspaceFileIndexEx.getInstance(project).getFileSetsOf(entity).filter(filter)
  }
