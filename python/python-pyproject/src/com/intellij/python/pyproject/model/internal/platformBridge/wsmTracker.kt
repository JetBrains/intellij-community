// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.platformBridge

import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.contentRoot
import com.intellij.platform.workspace.storage.EntityChange
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.python.pyproject.model.evolution.PyInterpreterLibraryEntitySource
import com.intellij.python.pyproject.model.evolution.interpreterEnvironmentHomeOf
import com.intellij.python.pyproject.model.internal.workspaceBridge.isPythonEntity
import com.intellij.python.pyproject.model.internal.workspaceBridge.pyProjectTomlEntity
import com.intellij.workspaceModel.ide.toPath
import java.nio.file.Path

/**
 * Returns a rebuild request, or `null` when the event needs no rebuild.
 * Changes to the effective project roots request a full scan.
 * Removed exclusions include directories whose subtrees must be loaded into the VFS.
 * An added or removed source root requests a rebuild, because the search skips the files below a source root.
 * Added or renamed platform modules request a rebuild to check for name clashes.
 */
internal fun VersionedStorageChange.toRebuildRequest(projectBasePath: Path): PendingRebuild? {
  if (projectRootsChanged(projectBasePath)) {
    return PendingRebuild.FullScan("workspace model, project roots changed")
  }

  val added = LinkedHashMap<VirtualFileUrl, ExcludeUrlEntity>()
  val removed = LinkedHashMap<VirtualFileUrl, ExcludeUrlEntity>()
  for (change in getChanges(ExcludeUrlEntity::class.java)) {
    when (change) {
      is EntityChange.Added -> added[change.newEntity.url] = change.newEntity
      is EntityChange.Removed -> removed[change.oldEntity.url] = change.oldEntity
      is EntityChange.Replaced -> {
        removed[change.oldEntity.url] = change.oldEntity
        added[change.newEntity.url] = change.newEntity
      }
    }
  }

  // A URL in both maps stays excluded, including after a move to another content root or a source change.
  // This pairing requires `collectExcludedPaths` to read the union over all content roots.
  val unExcluded = removed.filterKeys { it !in added }
  val newlyExcluded = added.filterKeys { it !in removed }

  if (unExcluded.isNotEmpty()) {
    val directories = unExcluded.values.mapNotNullTo(LinkedHashSet()) { it.url.virtualFile }
    return PendingRebuild.Directories(directories, describe("no longer excluded", unExcluded.keys))
  }
  if (newlyExcluded.isNotEmpty()) {
    // A rebuild excludes a virtualenv of its own, and that write must not start a new rebuild.
    val fromPlatform = newlyExcluded.filterValues { !it.entitySource.isPythonEntity && !it.isInterpreterEnvironment(projectBasePath) }
    if (fromPlatform.isNotEmpty()) {
      return PendingRebuild.Directories(emptySet(), describe("newly excluded", fromPlatform.keys))
    }
  }

  val changedSourceRoots = changedSourceRootUrls()
  if (changedSourceRoots.isNotEmpty()) {
    // The subtree load does not prune a source root, so the VFS already holds the files below a removed one.
    return PendingRebuild.Directories(emptySet(), describe("added or removed as a source root", changedSourceRoots))
  }

  for (change in getChanges(ModuleEntity::class.java)) {
    val module = when (change) {
      is EntityChange.Added -> change.newEntity.takeUnless { it.isAddedByModel }
      is EntityChange.Removed -> null
      // The model renames only a module that has its entity source, so each other rename is one of the user.
      is EntityChange.Replaced -> change.newEntity.takeIf { it.name != change.oldEntity.name && !it.entitySource.isPythonEntity }
    }
    if (module != null) {
      return PendingRebuild.Directories(emptySet(), "workspace model, the platform added or renamed the module '${module.name}'")
    }
  }
  return null
}

/**
 * Whether the `pyproject.toml` model added this module, so the addition starts no rebuild. In PyCharm such a module has
 * the entity source of the model. In another IDE it has the entity source of a user module, and the model marks it with
 * its [pyProjectTomlEntity], see `applyKeepingModules`.
 */
private val ModuleEntity.isAddedByModel: Boolean
  get() = entitySource.isPythonEntity || pyProjectTomlEntity != null

/**
 * Whether this exclusion is the environment of the interpreter of its module. The model writes such an exclusion when
 * it sets the interpreter, see `excludeInnerVirtualEnv`. In another IDE the exclusion has the entity source of the user,
 * so only its URL tells it from an exclusion that the user made.
 */
private fun ExcludeUrlEntity.isInterpreterEnvironment(projectBasePath: Path): Boolean {
  val home = contentRoot?.module?.let { interpreterEnvironmentHomeOf(it, projectBasePath) } ?: return false
  return url.toPath() == home
}

/**
 * Whether the model or the interpreter sync wrote this source root. Their write must not start a new rebuild. In another
 * IDE the model gives a kept module source roots with the entity source of the user, so only the record of the model in
 * [pyProjectTomlEntity] tells them apart, see `PyProjectTomlWorkspaceEntity.addedSourceRoots`.
 */
private val SourceRootEntity.isWrittenByModel: Boolean
  get() = entitySource.isPythonEntity ||
          entitySource == PyInterpreterLibraryEntitySource ||
          contentRoot.module.pyProjectTomlEntity?.addedSourceRoots?.contains(url) == true

/** The URLs that became a source root or stopped being one. A URL that one change removes and another adds stays a source root. */
private fun VersionedStorageChange.changedSourceRootUrls(): Set<VirtualFileUrl> {
  val added = HashSet<VirtualFileUrl>()
  val removed = HashSet<VirtualFileUrl>()
  for (change in getChanges(SourceRootEntity::class.java)) {
    when (change) {
      is EntityChange.Added -> if (!change.newEntity.isWrittenByModel) added += change.newEntity.url
      is EntityChange.Removed -> if (!change.oldEntity.isWrittenByModel) removed += change.oldEntity.url
      is EntityChange.Replaced -> {
        if (!change.oldEntity.isWrittenByModel) removed += change.oldEntity.url
        if (!change.newEntity.isWrittenByModel) added += change.newEntity.url
      }
    }
  }
  return (added - removed) + (removed - added)
}

/** Checks root membership only when a content root was added, removed, or changed its URL. */
private fun VersionedStorageChange.projectRootsChanged(projectBasePath: Path): Boolean {
  val rootsChanged = getChanges(ContentRootEntity::class.java).any { change ->
    when (change) {
      is EntityChange.Added, is EntityChange.Removed -> true
      is EntityChange.Replaced -> change.oldEntity.url != change.newEntity.url
    }
  }
  if (!rootsChanged) return false

  fun roots(storage: ImmutableEntityStorage): Set<Path> {
    val paths = storage.entities<ModuleEntity>().flatMap { it.contentRoots }.map { it.url.toPath() }
    return computeMinimalRoots(sequenceOf(projectBasePath) + paths)
  }
  return roots(storageBefore) != roots(storageAfter)
}

private fun describe(what: String, urls: Set<VirtualFileUrl>): String =
  "workspace model, ${urls.size} url $what, first '${urls.first().url}'"
