// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.project.impl

import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.project.BaseProjectDirectories
import com.intellij.openapi.project.BaseProjectDirectoriesDiff
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFilePrefixTree
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.findEntitiesByVirtualFile
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.storage.EntityChange
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.workspaceModel.ide.ProjectRootEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

open class BaseProjectDirectoriesImpl(val project: Project, scope: CoroutineScope) : BaseProjectDirectories(project) {

  private var virtualFilesTree = VirtualFilePrefixTree.createSet()
  private val processingCounter = AtomicInteger(0)

  @Volatile
  private var baseDirectoriesSet: Set<VirtualFile> = emptySet()

  private val lock = Any()

  init {
    scope.launch {
      project.serviceAsync<WorkspaceModel>().eventLog.collect { event ->
        processingCounter.getAndIncrement()
        try {
          updateTreeAndFireChanges(event)
        }
        finally {
          processingCounter.getAndDecrement()
        }
      }
    }

    synchronized(lock) {
      @Suppress("LeakingThis")
      collectRoots(WorkspaceModel.getInstance(project).currentSnapshot).forEach { virtualFilesTree.add(it) }
      baseDirectoriesSet = virtualFilesTree.getRoots()
    }
  }

  override val isProcessing: Boolean
    get() = processingCounter.get() != 0

  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  private suspend fun updateTreeAndFireChanges(change: VersionedStorageChange) {
    // A VFS rename or move changes the entity URLs before the VFS applies the event, in the same write action.
    // The read action starts after that write action, so each URL resolves to the file at its new path.
    val (removedDirectories, addedDirectories) = readAction {
      val oldPossibleRoots = hashSetOf<VirtualFile>()
      val newPossibleRoots = hashSetOf<VirtualFile>()
      processChange(change, oldPossibleRoots, newPossibleRoots)
      oldPossibleRoots.filterNot { dir ->
        change.storageAfter.getVirtualFileUrlIndex()
          .findEntitiesByVirtualFile(dir, project.workspaceModel.getVirtualFileUrlManager())
          .any { baseDirectoryOf(it) == dir }
      } to newPossibleRoots
    }
    if (removedDirectories.isEmpty() && addedDirectories.isEmpty()) return
    val rootUrlChanged = hasChangedRootUrl(change)

    val oldRoots: Set<VirtualFile>
    val newRoots: Set<VirtualFile>

    synchronized(lock) {
      oldRoots = virtualFilesTree.getRoots()
      if (rootUrlChanged) {
        // The tree keys each directory by its path at the time of the insertion, and a rename or a move does not update the key.
        // A new tree takes each key from the current path.
        virtualFilesTree = VirtualFilePrefixTree.createSet().also { it.addAll(virtualFilesTree) }
      }
      removedDirectories.forEach { virtualFilesTree.remove(it) }
      addedDirectories.forEach { virtualFilesTree.add(it) }
      newRoots = virtualFilesTree.getRoots()
      baseDirectoriesSet = newRoots
    }

    val diff = BaseProjectDirectoriesDiff(oldRoots - newRoots, newRoots - oldRoots)
    if (diff.added.isEmpty() && diff.removed.isEmpty()) return

    withContext(Dispatchers.Main) {
      fireChange(diff)
    }
  }

  private fun hasChangedRootUrl(change: VersionedStorageChange): Boolean {
    return change.getChanges(ContentRootEntity::class.java).any { it is EntityChange.Replaced && it.oldEntity.url != it.newEntity.url } ||
           change.getChanges(ProjectRootEntity::class.java).any { it is EntityChange.Replaced && it.oldEntity.root != it.newEntity.root }
  }

  private fun ContentRootEntity.getBaseDirectory(): VirtualFile? {
    return url.virtualFile?.takeIf { it.isDirectory }
  }

  protected open fun baseDirectoryOf(entity: WorkspaceEntity): VirtualFile? = when (entity) {
    is ProjectRootEntity -> entity.root.virtualFile
    is ContentRootEntity -> entity.getBaseDirectory()
    else -> null
  }

  protected open fun collectRoots(snapshot: ImmutableEntityStorage): Sequence<VirtualFile> {
    return snapshot.entities(ProjectRootEntity::class.java).mapNotNull { baseDirectoryOf(it) } +
           snapshot.entities(ContentRootEntity::class.java).mapNotNull { baseDirectoryOf(it) }
  }

  protected open fun processChange(change: VersionedStorageChange, oldRoots: HashSet<VirtualFile>, newRoots: HashSet<VirtualFile>) {
    change.getChanges(ContentRootEntity::class.java).forEach {
      it.oldEntity?.getBaseDirectory()?.let { virtualFile ->
        oldRoots.add(virtualFile)
      }
      it.newEntity?.getBaseDirectory()?.let { virtualFile ->
        newRoots.add(virtualFile)
      }
    }
    change.getChanges(ProjectRootEntity::class.java).forEach {
      it.oldEntity?.root?.virtualFile?.let { virtualFile ->
        oldRoots.add(virtualFile)
      }
      it.newEntity?.root?.virtualFile?.let { virtualFile ->
        newRoots.add(virtualFile)
      }
    }
  }

  override fun getBaseDirectories(): Set<VirtualFile> {
    return baseDirectoriesSet
  }

  override fun getBaseDirectoryFor(virtualFile: VirtualFile): VirtualFile? {
    val baseDirectories = getBaseDirectories()

    var current : VirtualFile? = virtualFile
    while (current != null) {
      if (baseDirectories.contains(current)) return current
      current = current.parent
    }

    return null
  }
}