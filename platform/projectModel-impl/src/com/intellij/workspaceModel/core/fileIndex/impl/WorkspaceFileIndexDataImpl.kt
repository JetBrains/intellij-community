// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex.impl

import com.intellij.diagnostic.CoroutineTracerShim
import com.intellij.ide.highlighter.ArchiveFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.PackageDirectoryCacheImpl
import com.intellij.openapi.vfs.NonPhysicalFileSystem
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.storeAndGet
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.platform.diagnostic.telemetry.helpers.Nanoseconds
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.storage.EntityChange
import com.intellij.platform.workspace.storage.EntityPointer
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.ImmutableEntityStorage
import com.intellij.platform.workspace.storage.ReferenceChange
import com.intellij.platform.workspace.storage.SymbolicEntityId
import com.intellij.platform.workspace.storage.VersionedStorageChange
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.WorkspaceEntityWithSymbolicId
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.util.CollectionQuery
import com.intellij.util.Query
import com.intellij.util.SmartList
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.CollectionFactory
import com.intellij.util.containers.ConcurrentBitSet
import com.intellij.util.containers.HashingStrategy
import com.intellij.util.containers.forEachLoggingErrors
import com.intellij.workspaceModel.core.fileIndex.DependencyDescription
import com.intellij.workspaceModel.core.fileIndex.EntityStorageKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndexChangedEvent
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndexContributor
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndexListener
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSet
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetData
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetExclusionCondition
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetRegistrar
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetWithCustomData
import java.util.concurrent.ConcurrentHashMap

@Suppress("DuplicatedCode")
internal suspend fun initWorkspaceFileIndexData(
  project: Project,
  contributorList: List<WorkspaceFileIndexContributor<*>>,
): WorkspaceFileIndexDataImpl {
  @Suppress("SSBasedInspection")
  val fileSets = ConcurrentHashMap<VirtualFile, StoredFileSetCollection>()
  val fileSetsByPackagePrefix = PackagePrefixStorage()

  @Suppress("UnsafeOpenServiceCast")
  val workspaceModel = project.serviceAsync<WorkspaceModel>() as WorkspaceModelInternal
  val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()
  val nonExistingFilesRegistry = NonExistingWorkspaceRootsRegistry(project, virtualFileUrlManager)

  val contributors = getContributors(contributorList, EntityStorageKind.MAIN)

  WorkspaceFileIndexDataMetrics.instancesCounter.incrementAndGet()
  val start = Nanoseconds.now()

  val coroutineTracer = CoroutineTracerShim.coroutineTracer
  coroutineTracer.span("register main entities") {
    val registrar = StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, EntityStorageKind.MAIN, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    )
    WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
      for ((entityClass, contributors) in contributors) {
        coroutineTracer.span("register file sets by ${entityClass.name.substringAfterLast('.')}") {
          for (entity in workspaceModel.currentSnapshot.entities(entityClass)) {
            registerFileSets(entity = entity, storage = workspaceModel.currentSnapshot, contributors = contributors, registrar = registrar)
          }
          registrar.flush()
        }
      }
    }
  }
  coroutineTracer.span("register unloaded entities") {
    val registrar = StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, EntityStorageKind.UNLOADED, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    )
    registerAllEntities(
      registrar = registrar,
      storage = workspaceModel.currentSnapshotOfUnloadedEntities,
      contributorMap = getContributors(contributorList, EntityStorageKind.UNLOADED),
    )
  }

  WorkspaceFileIndexDataMetrics.initTimeNanosec.addElapsedTime(start)

  return WorkspaceFileIndexDataImpl(contributorList, project, fileSets, fileSetsByPackagePrefix, nonExistingFilesRegistry, contributors)
}

private fun getContributors(
  contributorList: List<WorkspaceFileIndexContributor<*>>,
  storageKind: EntityStorageKind,
): Map<Class<WorkspaceEntity>, List<WorkspaceFileIndexContributor<WorkspaceEntity>>> {
  val contributors = LinkedHashMap<Class<WorkspaceEntity>, MutableList<WorkspaceFileIndexContributor<WorkspaceEntity>>>()
  for (element in contributorList) {
    if (element.storageKind != storageKind) {
      continue
    }
    @Suppress("UNCHECKED_CAST")
    element as WorkspaceFileIndexContributor<WorkspaceEntity>
    contributors.computeIfAbsent(element.entityClass) { ArrayList() }.add(element)
  }
  return contributors
}

@Suppress("DuplicatedCode")
internal fun blockingInitWorkspaceFileIndexData(
  project: Project,
  contributorList: List<WorkspaceFileIndexContributor<*>>,
): WorkspaceFileIndexDataImpl {
  @Suppress("SSBasedInspection")
  val fileSets = ConcurrentHashMap<VirtualFile, StoredFileSetCollection>()
  val fileSetsByPackagePrefix = PackagePrefixStorage()

  @Suppress("UnsafeOpenServiceCast")
  val workspaceModel = WorkspaceModel.getInstance(project) as WorkspaceModelInternal
  val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()
  val nonExistingFilesRegistry = NonExistingWorkspaceRootsRegistry(project, virtualFileUrlManager)

  val contributors = getContributors(contributorList, EntityStorageKind.MAIN)

  WorkspaceFileIndexDataMetrics.instancesCounter.incrementAndGet()
  val start = Nanoseconds.now()

  registerAllEntities(
    registrar = StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, EntityStorageKind.MAIN, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    ),
    storage = workspaceModel.currentSnapshot,
    contributorMap = contributors,
  )
  registerAllEntities(
    registrar = StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, EntityStorageKind.UNLOADED, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    ),
    storage = workspaceModel.currentSnapshotOfUnloadedEntities,
    contributorMap = getContributors(contributorList, EntityStorageKind.UNLOADED),
  )

  WorkspaceFileIndexDataMetrics.initTimeNanosec.addElapsedTime(start)

  return WorkspaceFileIndexDataImpl(contributorList, project, fileSets, fileSetsByPackagePrefix, nonExistingFilesRegistry, contributors)
}

/** Maps are accessed under 'Read Action' and updated under 'Write Action' or under 'Read Action' with a special lock in [NonIncrementalContributors.updateIfNeeded]
 * [VirtualFile] is used as a key instead of [VirtualFileUrl] primarily for performance and memory efficiency.
 * Using VirtualFile allows for fast HashMap lookups in getFileInfo (which is requested via for example [com.intellij.openapi.roots.FileIndex.isInContent]).
 * Also, we would need to convert all virtual files to URLs, but all created instances of VirtualFileUrl are retained indefinitely, which will
 * lead to memory leak. Maybe it is possible to implement lightweight [VirtualFileUrl] but it's not clear how to then implement efficient
 * equals and hashCode.
 */
internal class WorkspaceFileIndexDataImpl(
  private val contributorList: List<WorkspaceFileIndexContributor<*>>,
  private val project: Project,
  private val fileSets: MutableMap<VirtualFile, StoredFileSetCollection>,
  private val fileSetsByPackagePrefix: PackagePrefixStorage,
  private val nonExistingFilesRegistry: NonExistingWorkspaceRootsRegistry,
  private val contributors: Map<Class<WorkspaceEntity>, List<WorkspaceFileIndexContributor<WorkspaceEntity>>>,
): WorkspaceFileIndexData {
  private val contributorDependencies = contributorList.associateWith { it.dependenciesOnOtherEntities }
  private val packageDirectoryCache = PackageDirectoryCacheImpl(::fillPackageFilesAndDirectories, ::isPackageDirectory)
  private val nonIncrementalContributors = NonIncrementalContributors(project)
  private val fileIdWithoutFileSets = ConcurrentBitSet.create()
  // A set bit for a directory means: no collection at the directory or above it holds an unscoped exclusion.
  private val fileIdWithoutUnscopedConditionsAbove = ConcurrentBitSet.create()
  // A set bit for a file means: no unscoped exclusion above the nearest directory with file sets matches the file or a directory from
  // the file up to that directory. The bits hold for one state of the VFS structure, and [unscopedMatchStructureStamp] names that state.
  private val fileIdWithoutUnscopedMatch = ConcurrentBitSet.create()
  @Volatile
  private var unscopedMatchStructureStamp = -1L
  private val virtualFileManager = VirtualFileManager.getInstance()
  @Volatile
  private var hasUnscopedExclusions = fileSets.values.any { it.hasUnscopedExclusion() }
  private val fileTypeRegistry = FileTypeRegistry.getInstance()
  private val dirtyEntities = HashSet<EntityPointer<WorkspaceEntity>>()
  private val dirtyFiles = HashSet<VirtualFile>()
  @Volatile
  private var hasDirtyEntities = false
  // The file sets of the main storage by their entity. `null` until the first query after a change of [fileSets].
  @Volatile
  private var fileSetsByEntity: Map<EntityPointer<WorkspaceEntity>, List<WorkspaceFileSetImpl>>? = null

  override fun getFileInfo(
    file: VirtualFile,
    honorExclusion: Boolean,
    includeContentSets: Boolean,
    includeContentNonIndexableSets: Boolean,
    includeExternalSets: Boolean,
    includeExternalSourceSets: Boolean,
    includeExternalNonIndexableSets: Boolean,
    includeCustomKindSets: Boolean,
  ): WorkspaceFileInternalInfo = WorkspaceFileIndexDataMetrics.getFileInfoTimeNanosec.addMeasuredTime {
    if (!file.isValid) return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.INVALID
    if (file.fileSystem is NonPhysicalFileSystem && file.parent == null) {
      return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.NOT_UNDER_ROOTS
    }
    ensureIsUpToDate()

    val originalAcceptedKindMask =
      (if (includeContentSets) WorkspaceFileKindMask.CONTENT else 0) or
      (if (includeContentNonIndexableSets) WorkspaceFileKindMask.CONTENT_NON_INDEXABLE else 0) or
      (if (includeExternalSets) WorkspaceFileKindMask.EXTERNAL_BINARY else 0) or
      (if (includeExternalSourceSets) WorkspaceFileKindMask.EXTERNAL_SOURCE else 0) or
      (if (includeExternalNonIndexableSets) WorkspaceFileKindMask.EXTERNAL_NON_INDEXABLE else 0) or
      (if (includeCustomKindSets) WorkspaceFileKindMask.CUSTOM else 0)
    var acceptedKindsMask = originalAcceptedKindMask
    var fileSetsBelow = false
    var current: VirtualFile? = file
    while (current != null) {
      val fileId = (current as? VirtualFileWithId)?.id ?: -1
      val mayHaveFileSets = fileId < 0 || !fileIdWithoutFileSets.get(fileId)
      if (mayHaveFileSets) {
        val storedFileSets = fileSets[current]
        if (storedFileSets != null) {
          val masks = storedFileSets.computeMasks(acceptedKindsMask shl ACCEPTED_KINDS_MASK_SHIFT, project, honorExclusion, file)
          val storedKindMask = masks and StoredFileSetKindMask.ALL
          acceptedKindsMask = (masks shr ACCEPTED_KINDS_MASK_SHIFT) and WorkspaceFileKindMask.ALL

          if (acceptedKindsMask == 0) {
            return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.EXCLUDED
          }

          if (storedKindMask and StoredFileSetKindMask.ACCEPTED_FILE_SET != 0) {
            if (honorExclusion && hasUnscopedExclusions && isExcludedAbove(file, current, !fileSetsBelow)) {
              return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.EXCLUDED
            }
            val result: WorkspaceFileInternalInfo?
            if (storedKindMask == StoredFileSetKindMask.ACCEPTED_FILE_SET) {
              result = storedFileSets as WorkspaceFileInternalInfo
            }
            else {
              val acceptedFileSets = SmartList<WorkspaceFileSetImpl>()
              //copy a mutable variable used from lambda to a 'val' to ensure that kotlinc won't wrap it into IntRef
              val currentKindMask = acceptedKindsMask
              //this should be a rare case, so it's ok to use less optimal code here and check 'isUnloaded' again
              storedFileSets.forEach { fileSet ->
                if (fileSet is WorkspaceFileSetImpl && fileSet.accepts(currentKindMask, file)) {
                  acceptedFileSets.add(fileSet)
                }
              }
              result = if (acceptedFileSets.size > 1) MultipleWorkspaceFileSetsImpl(acceptedFileSets) else acceptedFileSets.firstOrNull()
            }
            if (result != null) {
              return@addMeasuredTime result
            }
          }
          fileSetsBelow = true
        }
        if (fileTypeRegistry.isFileIgnored(current)) {
          return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.IGNORED
        }
        if (fileId >= 0 && storedFileSets == null) {
          fileIdWithoutFileSets.set(fileId)
        }
      }
      current = parentOf(current)
    }
    if (originalAcceptedKindMask != acceptedKindsMask) {
      return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.EXCLUDED
    }
    return@addMeasuredTime WorkspaceFileInternalInfo.NonWorkspace.NOT_UNDER_ROOTS
  }

  /**
   * Returns `true` if an [unscoped exclusion][isUnscopedExclusion] above [nestedRoot] excludes [file]. [nestedRoot] is the nearest root of
   * [file]. The exclusion checks only the path from [file] up to [nestedRoot], so a file set below the matched path includes the files again.
   * [noFileSetsBelow] is `true` if no directory below [nestedRoot] on that path has file sets. Then [fileIdWithoutUnscopedMatch] holds
   * the answers of this path, and the exclusion checks only the part of the path without an answer.
   */
  private fun isExcludedAbove(file: VirtualFile, nestedRoot: VirtualFile, noFileSetsBelow: Boolean): Boolean {
    val firstAbove = nestedRoot.parent ?: return false
    val firstAboveId = (firstAbove as? VirtualFileWithId)?.id ?: -1
    if (firstAboveId >= 0 && fileIdWithoutUnscopedConditionsAbove.get(firstAboveId)) return false

    // The highest file of the path without an answer. The path above it up to [nestedRoot] has no match.
    var upTo = nestedRoot
    if (noFileSetsBelow) {
      dropUnscopedMatchAnswersOfOldStructure()
      var withoutAnswer = file
      while (true) {
        val fileId = (withoutAnswer as? VirtualFileWithId)?.id ?: -1
        if (fileId >= 0 && fileIdWithoutUnscopedMatch.get(fileId)) {
          if (withoutAnswer == file) return false
          break
        }
        upTo = withoutAnswer
        if (withoutAnswer == nestedRoot) break
        withoutAnswer = parentOf(withoutAnswer) ?: break
      }
    }

    var current: VirtualFile? = firstAbove
    var highestUnscopedConditionRoot: VirtualFile? = null
    while (current != null) {
      val fileId = (current as? VirtualFileWithId)?.id ?: -1
      if (fileId >= 0 && fileIdWithoutUnscopedConditionsAbove.get(fileId)) break
      if (fileId < 0 || !fileIdWithoutFileSets.get(fileId)) {
        val storedFileSets = fileSets[current]
        if (storedFileSets != null && storedFileSets.hasUnscopedExclusion()) {
          highestUnscopedConditionRoot = current
          if (storedFileSets.excludesByUnscopedExclusion(file, upTo)) {
            return true
          }
        }
      }
      current = parentOf(current)
    }
    markWithoutUnscopedConditionsAbove(if (highestUnscopedConditionRoot == null) firstAbove else parentOf(highestUnscopedConditionRoot))
    if (noFileSetsBelow && highestUnscopedConditionRoot != null) {
      markWithoutUnscopedMatch(file, upTo)
    }
    return false
  }

  /** Drops the answers of [fileIdWithoutUnscopedMatch] if the VFS structure changed after the index kept them. */
  private fun dropUnscopedMatchAnswersOfOldStructure() {
    val stamp = virtualFileManager.structureModificationCount
    if (stamp != unscopedMatchStructureStamp) {
      // The new stamp goes last. A thread that reads it thus reads no answer of the old structure.
      fileIdWithoutUnscopedMatch.clear()
      unscopedMatchStructureStamp = stamp
    }
  }

  private fun markWithoutUnscopedMatch(file: VirtualFile, upTo: VirtualFile) {
    var current: VirtualFile? = file
    while (current != null) {
      val fileId = (current as? VirtualFileWithId)?.id ?: -1
      if (fileId >= 0) fileIdWithoutUnscopedMatch.set(fileId)
      if (current == upTo) break
      current = parentOf(current)
    }
  }

  private fun StoredFileSetCollection.hasUnscopedExclusion(): Boolean {
    var found = false
    forEach { if (it.isUnscopedExclusion()) found = true }
    return found
  }

  /** An exclusion that applies also inside a file set nested below its root. */
  private fun StoredFileSet.isUnscopedExclusion(): Boolean = this is ExcludedFileSet.ByUnscopedCondition

  private fun updateHasUnscopedExclusions(registeredFileSets: Set<StoredFileSet>, removedFileSets: Set<StoredFileSet>) {
    if (registeredFileSets.any { it.isUnscopedExclusion() }) {
      hasUnscopedExclusions = true
    }
    else if (removedFileSets.any { it.isUnscopedExclusion() }) {
      hasUnscopedExclusions = fileSets.values.any { it.hasUnscopedExclusion() }
    }
  }

  private fun StoredFileSetCollection.excludesByUnscopedExclusion(file: VirtualFile, upTo: VirtualFile): Boolean {
    var excluded = false
    forEach { if (!excluded && it is ExcludedFileSet.ByUnscopedCondition) excluded = it.excludesUpTo(file, upTo) }
    return excluded
  }

  private fun markWithoutUnscopedConditionsAbove(start: VirtualFile?) {
    var current = start
    while (current != null) {
      val fileId = (current as? VirtualFileWithId)?.id ?: -1
      if (fileId >= 0 && fileIdWithoutUnscopedConditionsAbove.set(fileId)) break
      current = parentOf(current)
    }
  }

  /** A thin-client file can return itself as its parent. */
  private fun parentOf(file: VirtualFile): VirtualFile? {
    val parent = file.parent
    return if (parent != file) parent else null
  }

  override fun ensureIsUpToDate() {
    if (hasDirtyEntities && ApplicationManager.getApplication().isWriteAccessAllowed) {
      updateDirtyEntities()
    }
    nonIncrementalContributors.updateIfNeeded(fileSets, fileSetsByPackagePrefix, nonExistingFilesRegistry)
  }

  @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
  override fun visitFileSets(visitor: WorkspaceFileSetVisitor) {
    ThreadingAssertions.assertReadAccess()
    val start = Nanoseconds.now()
    try {
      ensureIsUpToDate()
      //forEach call below isn't inlined, so the lambda is stored in a variable to prevent creation of many identical instances (IJPL-14542)
      val action = { storedFileSet: StoredFileSet ->
        when (storedFileSet) {
          is WorkspaceFileSetImpl -> {
            visitor.visitIncludedRoot(storedFileSet, storedFileSet.entityPointer)
          }
          is ExcludedFileSet -> Unit
        }
      }
      for (value in fileSets.values) {
        value.forEach(action)
      }
    }
    finally {
      WorkspaceFileIndexDataMetrics.visitFileSetsTimeNanosec.addElapsedTime(start)
    }
  }

  fun processFileSets(virtualFile: VirtualFile, action: (StoredFileSet) -> Unit) = WorkspaceFileIndexDataMetrics.processFileSetsTimeNanosec.addMeasuredTime {
    fileSets[virtualFile]?.forEach(action)
  }

  private fun <E : WorkspaceEntity> processChangesByContributor(
    contributor: WorkspaceFileIndexContributor<E>,
    event: VersionedStorageChange,
    storeRegistrar: TrackingStoreFileSetsRegistrar,
    removeRegistrar: RemoveFileSetsRegistrarImpl,
  ) {
    val removedEntities = LinkedHashSet<E>()
    val addedEntities = LinkedHashSet<E>()
    for (change in event.getChanges(contributor.entityClass)) {
      change.oldEntity?.let { removedEntities.add(it) }
      change.newEntity?.let { addedEntities.add(it) }
    }
    for (dependency in contributorDependencies.getValue(contributor)) {
      @Suppress("UNCHECKED_CAST")
      when (dependency) {
        is DependencyDescription.OnParent<*, *> -> collectEntitiesWithChangedParent(
          dependency as DependencyDescription.OnParent<E, *>, event, removedEntities, addedEntities
        )
        is DependencyDescription.OnChild<*, *> -> collectEntitiesWithChangedChild(
          dependency as DependencyDescription.OnChild<E, *>, event, removedEntities, addedEntities
        )
        is DependencyDescription.OnArbitraryEntity<*, *> -> processOnArbitraryEntityDependency(
          dependency as DependencyDescription.OnArbitraryEntity<E, *>, event, removedEntities, addedEntities
        )
        is DependencyDescription.OnReference<*> -> processOnReference(
          dependency, event, removedEntities as MutableSet<WorkspaceEntity>, addedEntities as MutableSet<WorkspaceEntity>
        )
      }
    }

    WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
      try {
        for (removed in removedEntities) {
          contributor.registerFileSets(removed, removeRegistrar, event.storageBefore)
        }
      }
      finally {
        removeRegistrar.flush()
      }
    }
    WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
      try {
        for (added in addedEntities) {
          contributor.registerFileSets(added, storeRegistrar, event.storageAfter)
        }
      }
      finally {
        storeRegistrar.flush()
      }
    }
  }

  private fun <R : WorkspaceEntityWithSymbolicId> processOnReference(
    dependencyDescription: DependencyDescription.OnReference<R>,
    event: VersionedStorageChange,
    removedEntities: MutableSet<WorkspaceEntity>,
    addedEntities: MutableSet<WorkspaceEntity>,
  ) {
    fun processAddedSymbolicEntityId(symbolicEntityId: SymbolicEntityId<R>) {
      symbolicEntityId.resolve(event.storageAfter)?.let {
        addedEntities.add(it)
        // We might register a file set for an entity that is already having registered file sets.
        // in that case we need to remove its file sets first to avoid duplication
        val entityInStorageBefore = it.createPointer<R>().resolve(event.storageBefore)
        if (entityInStorageBefore != null) {
          removedEntities.add(entityInStorageBefore)
        }
      }
    }

    fun processRemovedSymbolicEntityId(symbolicEntityId: SymbolicEntityId<R>) {
      symbolicEntityId.resolve(event.storageBefore)?.let {
        removedEntities.add(it)
        // We might remove a file set for an entity that is still in the workspace model
        // in that case we want to register its file sets
        val entityInStorageAfter = it.createPointer<R>().resolve(event.storageAfter)
        if (entityInStorageAfter != null) {
          addedEntities.add(entityInStorageAfter)
        }
      }
    }

    event.getChangedReferences(dependencyDescription.referenceSymbolicEntityIdClass).forEach {
      when (it) {
        is ReferenceChange.Added -> processAddedSymbolicEntityId(it.symbolicEntityId)
        is ReferenceChange.Removed -> processRemovedSymbolicEntityId(it.symbolicEntityId)
      }
    }
    if (dependencyDescription.referenceSymbolicEntityIdClass == SdkId::class.java) {
      event.forEachChangedImportedSdk { id ->
        id.resolve(event.storageBefore)?.let(removedEntities::add)
        id.resolve(event.storageAfter)?.let(addedEntities::add)
      }
    }
  }

  private fun <R: WorkspaceEntity, E: WorkspaceEntity> processOnArbitraryEntityDependency(
    dependency: DependencyDescription.OnArbitraryEntity<R, E>,
    event: VersionedStorageChange,
    removedEntities: MutableSet<R>,
    addedEntities: MutableSet<R>,
  ) {
    event.getChanges(dependency.entityClass).forEach { change ->
      change.oldEntity?.let { it: E ->
        val dependantEntities = dependency.dependantEntitiesGetter(it)
        for (entity in dependantEntities) {
          removedEntities.add(entity)
          // We might remove a file set for an entity that is still in the workspace model
          // in that case we want to register its file sets
          val entityInStorageAfter = entity.createPointer<R>().resolve(event.storageAfter)
          if (entityInStorageAfter != null) {
            addedEntities.add(entityInStorageAfter)
          }
        }
      }
      change.newEntity?.let {
        val dependantEntities = dependency.dependantEntitiesGetter(it)
        for (entity in dependantEntities) {
          addedEntities.add(entity)
          // We might register a file set for an entity that is already having registered file sets.
          // in that case we need to remove its file sets first to avoid duplication
          val entityInStorageBefore = entity.createPointer<R>().resolve(event.storageBefore)
          if (entityInStorageBefore != null) {
            removedEntities.add(entityInStorageBefore)
          }
        }
      }
    }
  }

  private fun <E : WorkspaceEntity, P : WorkspaceEntity> collectEntitiesWithChangedParent(
    dependency: DependencyDescription.OnParent<E, P>,
    event: VersionedStorageChange,
    removedEntities: MutableSet<E>,
    addedEntities: MutableSet<E>,
  ) {
    event.getChanges(dependency.parentClass).asSequence().filterIsInstance<EntityChange.Replaced<P>>().forEach { change ->
      dependency.childrenGetter(change.oldEntity).toCollection(removedEntities)
      dependency.childrenGetter(change.newEntity).toCollection(addedEntities)
    }
  }

  private fun <E : WorkspaceEntity, C : WorkspaceEntity> collectEntitiesWithChangedChild(
    dependency: DependencyDescription.OnChild<E, C>,
    event: VersionedStorageChange,
    removedEntities: LinkedHashSet<E>,
    addedEntities: LinkedHashSet<E>,
  ) {
    event.getChanges(dependency.childClass).asSequence().forEach { change ->
      change.oldEntity?.let {
        removedEntities.add(dependency.parentGetter(it))
      }
      change.newEntity?.let {
        addedEntities.add(dependency.parentGetter(it))
      }
    }
  }

  override fun resetCustomContributors() {
    ThreadingAssertions.assertWriteAccess()
    nonIncrementalContributors.resetCache()
    resetFileCache()
  }

  override fun markDirty(
    entityPointers: Collection<EntityPointer<WorkspaceEntity>>,
    filesToInvalidate: Collection<VirtualFile>,
  ) = WorkspaceFileIndexDataMetrics.markDirtyTimeNanosec.addMeasuredTime {
    ThreadingAssertions.assertWriteAccess()
    dirtyEntities.addAll(entityPointers)
    dirtyFiles.addAll(filesToInvalidate)
    hasDirtyEntities = dirtyEntities.isNotEmpty()
  }

  override fun onEntitiesChanged(
    event: VersionedStorageChange,
    storageKind: EntityStorageKind,
  ) = WorkspaceFileIndexDataMetrics.onEntitiesChangedTimeNanosec.addMeasuredTime {
    ThreadingAssertions.assertWriteAccess()
    val virtualFileUrlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    val removeRegistrar = RemoveFileSetsRegistrarImpl(storageKind, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix)
    val storeRegistrar = TrackingStoreFileSetsRegistrar(StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, storageKind, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    ))
    contributorList.filter { it.storageKind == storageKind }.forEachLoggingErrors(logger) {
      processChangesByContributor(it, event, storeRegistrar, removeRegistrar)
    }
    resetFileCache()
    val registeredFileSets = storeRegistrar.registeredFileSets
    val removedFileSets = removeRegistrar.removedFileSets
    deduplicateFileSetsAndPublishChangeEvent(registeredFileSets, removedFileSets)
    updateHasUnscopedExclusions(registeredFileSets, removedFileSets)
  }

  /**
   * When an entity is changed or a file referenced from an entity is added/deleted, the whole entity is re-indexed by WorkspaceFileIndex.
   * It means that all the file sets from that entity (registered via corresponding [WorkspaceFileIndexContributor]) are removed and then re-added to the index.
   * It may happen that a [WorkspaceFileIndexContributor] registers more than one file set (not only the one for an added/deleted file)
   * or that the entity is changed, but it still registers the same file sets.
   * In that case registeredFileSets and removedFileSets will contain the same file sets, here we want to delete such pairs to avoid
   * unnecessary scanning events.
   */
  private fun deduplicateFileSetsAndPublishChangeEvent(
    registeredFileSets: MutableSet<StoredFileSet>,
    removedFileSets: MutableSet<StoredFileSet>,
  ) {
    val iterator = registeredFileSets.iterator()
    while (iterator.hasNext()) {
      val registeredSet = iterator.next()
      if (removedFileSets.remove(registeredSet)) {
        iterator.remove()
      }
    }

    val removedExclusions = removedFileSets.filterIsInstance<ExcludedFileSet>().map { it.root }
    val registeredFileSets = registeredFileSets.filterIsInstance<WorkspaceFileSet>()

    if (registeredFileSets.isNotEmpty() || removedExclusions.isNotEmpty()) {
      val changeLog = WorkspaceFileIndexChangedEvent(registeredFileSets, removedExclusions)
      project.messageBus.syncPublisher(WorkspaceFileIndexListener.TOPIC).workspaceFileIndexChanged(changeLog)
    }
  }

  override fun updateDirtyEntities() {
    val start = Nanoseconds.now()

    val removedFileSets = CollectionFactory.createCustomHashingStrategySet(StoredFileSetHashingStrategy)
    ThreadingAssertions.assertWriteAccess()
    for (file in dirtyFiles) {
      val collection = fileSets.remove(file)
      collection?.forEach {
        removedFileSets.add(it)
        dirtyEntities.add(it.entityPointer)
      }
    }
    val workspaceModel = WorkspaceModel.getInstance(project)
    val storage = workspaceModel.currentSnapshot
    val virtualFileUrlManager = workspaceModel.getVirtualFileUrlManager()
    val removeRegistrar = RemoveFileSetsRegistrarImpl(EntityStorageKind.MAIN, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix)
    val storeRegistrar = TrackingStoreFileSetsRegistrar(StoreFileSetsRegistrarImpl(
      virtualFileUrlManager, EntityStorageKind.MAIN, nonExistingFilesRegistry, fileSets, fileSetsByPackagePrefix,
    ))
    val dirty = dirtyEntities.mapNotNull { reference ->
      val entity = reference.resolve(storage) ?: return@mapNotNull null
      val entityContributors = contributors[entity.getEntityInterface()] ?: return@mapNotNull null
      entity to entityContributors
    }
    // a removal matches the owner, so it never touches another entity's new file sets: all of them may run first
    WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
      for ((entity, entityContributors) in dirty) {
        registerFileSets(entity, storage, removeRegistrar, entityContributors)
      }
      removeRegistrar.flush()
      for ((entity, entityContributors) in dirty) {
        registerFileSets(entity, storage, storeRegistrar, entityContributors)
      }
      storeRegistrar.flush()
    }
    dirtyFiles.clear()
    dirtyEntities.clear()
    resetFileCache()
    hasDirtyEntities = false

    removedFileSets.addAll(removeRegistrar.removedFileSets)
    WorkspaceFileIndexDataMetrics.updateDirtyEntitiesTimeNanosec.addElapsedTime(start)
    deduplicateFileSetsAndPublishChangeEvent(storeRegistrar.registeredFileSets, removedFileSets)
    updateHasUnscopedExclusions(storeRegistrar.registeredFileSets, removedFileSets)
  }

  override fun resetFileCache() {
    fileSetsByEntity = null
    fileIdWithoutFileSets.clear()
    fileIdWithoutUnscopedConditionsAbove.clear()
    fileIdWithoutUnscopedMatch.clear()
    packageDirectoryCache.clear()
  }

  private fun isPackageDirectory(dir: VirtualFile, packageName: String): Boolean = getPackageName(dir) == packageName

  private fun fillPackageFilesAndDirectories(packageName: String, result: MutableList<in VirtualFile>) {
    val addedRoots = HashSet<VirtualFile>()
    val processedRoots = HashSet<VirtualFile>()
    val map = fileSetsByPackagePrefix[packageName] ?: return
    for (list in map.values) {
      for (fileSet in list) {
        val root = fileSet.root
        if (!root.isValid) {
          continue
        }

        if (!processedRoots.add(root)) {
          continue
        }
        // single file source roots could be added here as well
        if (addedRoots.add(root)) result.add(root)
        if (root.fileSystem.protocol == StandardFileSystems.JAR_PROTOCOL) {
          root.findChild("META-INF")?.findChild("versions")?.children?.forEach { versionRoot ->
            val version = versionRoot.name.toIntOrNull()
            if (version != null && version >= 9) {
              if (addedRoots.add(versionRoot)) result.add(versionRoot)
            }
          }
        }
      }
    }
  }

  private fun isVersionRoot(root: VirtualFile, directory: VirtualFile): Boolean {
    val parent = directory.parent ?: return false
    if (parent.name == "versions") {
      val grandParent = parent.parent
      if (grandParent != null && grandParent.name == "META-INF" && root == grandParent.parent) {
        val version = directory.name.toIntOrNull()
        return version != null && version >= 9
      }
    }
    return false
  }

  private fun correctRoot(root: VirtualFile, file: VirtualFile): VirtualFile {
    if (root.fileType !is ArchiveFileType) return root
    var cur = file
    while (cur != root) {
      if (isVersionRoot(root, cur)) return cur
      cur = cur.parent
    }
    return root
  }

  override fun getPackageName(dirOrFile: VirtualFile): String? = WorkspaceFileIndexDataMetrics.getPackageNameTimeNanosec.addMeasuredTime {
    val info = getFileInfo(
      dirOrFile, honorExclusion = true, includeContentSets = true, includeContentNonIndexableSets = true, includeExternalSets = true,
      includeExternalSourceSets = true, includeExternalNonIndexableSets = true, includeCustomKindSets = true
    )
    val fileSet = when (info) {
      is WorkspaceFileSetWithCustomData<*> -> info.takeIf { it.data is JvmPackageRootDataInternal }
      // A directory can belong to several file sets. Prefer a file set which defines the package name of the directory.
      is MultipleWorkspaceFileSets -> info.findFileSet { (it.data as? JvmPackageRootDataInternal)?.packageMatchesDirectory == true }
                                      ?: info.find(JvmPackageRootDataInternal::class.java)
      else -> null
    } ?: return@addMeasuredTime null

    val rootData = fileSet.data as JvmPackageRootDataInternal
    val packagePrefix = rootData.packagePrefix
    if (!fileSet.root.isDirectory) return@addMeasuredTime packagePrefix
    if (!rootData.packageMatchesDirectory) return@addMeasuredTime null
    val dir = if (dirOrFile.isDirectory) dirOrFile else dirOrFile.parent
    if (!dir.isDirectory) return@addMeasuredTime null
    val packageName = VfsUtilCore.getRelativePath(dir, correctRoot(fileSet.root, dir), '.')
                      ?: error("${dir.presentableUrl} is not under ${fileSet.root.presentableUrl}")
    return@addMeasuredTime when {
      packagePrefix.isEmpty() -> packageName
      packageName.isEmpty() -> packagePrefix
      else -> "$packagePrefix.$packageName"
    }
  }

  override fun getDirectoriesByPackageName(
    packageName: String,
    includeLibrarySources: Boolean,
  ): Query<VirtualFile> = WorkspaceFileIndexDataMetrics.getDirectoriesByPackageNameTimeNanosec.addMeasuredTime {
    ensureIsUpToDate()
    val query = CollectionQuery(packageDirectoryCache.getDirectoriesByPackageName(packageName))
    return@addMeasuredTime if (includeLibrarySources) query
    else query.filtering {
      getFileInfo(it, true, true, true, true, false, true, true) !is WorkspaceFileInternalInfo.NonWorkspace
    }
  }

  override fun getFilesByPackageName(packageName: String): Query<VirtualFile> {
    ensureIsUpToDate()
    return CollectionQuery(packageDirectoryCache.getFilesByPackageName(packageName))
  }

  override fun onLowMemory() {
    packageDirectoryCache.onLowMemory()
  }

  override fun clearPackageDirectoryCache() {
    packageDirectoryCache.clear()
  }

  override fun getNonExistentFileSets(url: VirtualFileUrl): Collection<NonExistingFileSetData> {
    ensureIsUpToDate()
    return nonExistingFilesRegistry.getFileSetsFor(url)
  }

  override fun iterateNonExistingFilesets(action: (VirtualFileUrl, NonExistingWorkspaceFileSet) -> Unit) {
    ensureIsUpToDate()
    nonExistingFilesRegistry.iterateNonExistingFilesets(action)
  }

  override fun getFileSetsAt(file: VirtualFile): WorkspaceFileSets {
    ensureIsUpToDate()
    return fileSets[file]?.toFileSetsAt() ?: WorkspaceFileSets.EMPTY
  }

  override fun getFileSetsOf(entityPointer: EntityPointer<WorkspaceEntity>): Collection<WorkspaceFileSetWithCustomData<*>> {
    ensureIsUpToDate()
    val byEntity = fileSetsByEntity ?: computeFileSetsByEntity().also { fileSetsByEntity = it }
    return byEntity[entityPointer] ?: emptyList()
  }

  private fun computeFileSetsByEntity(): Map<EntityPointer<WorkspaceEntity>, List<WorkspaceFileSetImpl>> {
    val result = HashMap<EntityPointer<WorkspaceEntity>, MutableList<WorkspaceFileSetImpl>>()
    //forEach call below isn't inlined, so the lambda is stored in a variable to prevent creation of many identical instances (IJPL-14542)
    val action = { storedFileSet: StoredFileSet ->
      // A pointer names an entity of one storage only. A contributor that is not incremental has no entity.
      if (storedFileSet is WorkspaceFileSetImpl &&
          storedFileSet.entityStorageKind == EntityStorageKind.MAIN &&
          !NonIncrementalContributors.isPlaceholderReference(storedFileSet.entityPointer)) {
        result.computeIfAbsent(storedFileSet.entityPointer) { SmartList() }.add(storedFileSet)
      }
    }
    for (value in fileSets.values) {
      value.forEach(action)
    }
    return result
  }

  override fun analyzeVfsChanges(events: List<VFileEvent>): VfsChangeApplier? = nonExistingFilesRegistry.analyzeVfsChanges(events, this)
}

private fun registerAllEntities(
  registrar: StoreFileSetsRegistrarImpl,
  storage: ImmutableEntityStorage,
  contributorMap: Map<Class<WorkspaceEntity>, List<WorkspaceFileIndexContributor<WorkspaceEntity>>>,
) {
  WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
    for ((entityClass, contributors) in contributorMap) {
      for (entity in storage.entities(entityClass)) {
        registerFileSets(entity = entity, storage = storage, contributors = contributors, registrar = registrar)
      }
      registrar.flush()
    }
  }
}

private val logger = Logger.getInstance(WorkspaceFileIndexDataImpl::class.java)

private fun <E : WorkspaceEntity> registerFileSets(
  entity: E,
  storage: EntityStorage,
  registrar: WorkspaceFileSetRegistrar,
  contributors: List<WorkspaceFileIndexContributor<WorkspaceEntity>>,
) {
  WorkspaceFileIndexDataMetrics.registerFileSetsTimeNanosec.addMeasuredTime {
    contributors.forEachLoggingErrors(logger) { contributor ->
      contributor.registerFileSets(entity, registrar, storage)
    }
  }
}

private data class PendingRemovalKey(val root: VirtualFile, val fileSetClass: Class<out StoredFileSet>)

private class RemoveFileSetsRegistrarImpl(
  private val storageKind: EntityStorageKind,
  private val nonExistingFilesRegistry: NonExistingWorkspaceRootsRegistry,
  private val fileSets: MutableMap<VirtualFile, StoredFileSetCollection>,
  private val fileSetsByPackagePrefix: PackagePrefixStorage,
) : WorkspaceFileSetRegistrar {
  val removedFileSets = CollectionFactory.createCustomHashingStrategySet(StoredFileSetHashingStrategy)

  private val pendingRemovals = HashMap<PendingRemovalKey, MutableSet<EntityPointer<WorkspaceEntity>>>()

  private fun removeLater(root: VirtualFile, fileSetClass: Class<out StoredFileSet>, entity: WorkspaceEntity) {
    pendingRemovals.computeIfAbsent(PendingRemovalKey(root, fileSetClass)) { HashSet() }.add(entity.createPointer())
  }

  override fun registerFileSet(root: VirtualFileUrl, kind: WorkspaceFileKind, entity: WorkspaceEntity, customData: WorkspaceFileSetData?) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(root, entity, storageKind)
      removePackagePrefixFileSets(entity, customData)
    }
    else {
      registerFileSet(rootFile, kind, entity, customData)
    }
  }

  override fun registerFileSet(root: VirtualFile, kind: WorkspaceFileKind, entity: WorkspaceEntity, customData: WorkspaceFileSetData?) {
    removeLater(root, WorkspaceFileSetImpl::class.java, entity)
    removePackagePrefixFileSets(entity, customData)
  }

  fun flush() {
    if (pendingRemovals.isEmpty()) return
    try {
      for ((key, owners) in pendingRemovals) {
        removeAndTrackValue(key.root) {
          // only the included file sets are scoped by the storage kind, as they always were
          key.fileSetClass.isInstance(it) &&
          (it !is WorkspaceFileSetImpl || it.entityStorageKind == storageKind) &&
          it.entityPointer in owners
        }
      }
    }
    finally {
      pendingRemovals.clear()
    }
  }

  private fun removePackagePrefixFileSets(entity: WorkspaceEntity, customData: WorkspaceFileSetData?) {
    if (customData is JvmPackageRootDataInternal) {
      fileSetsByPackagePrefix.removeByPrefixAndPointer(customData.packagePrefix, entity.createPointer())
    }
  }

  override fun registerNonRecursiveFileSet(
    file: VirtualFileUrl,
    kind: WorkspaceFileKind,
    entity: WorkspaceEntity,
    customData: WorkspaceFileSetData?,
  ) {
    registerFileSet(file, kind, entity, customData)
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, entity: WorkspaceEntity) {
    val excludedRootFile = excludedRoot.virtualFile
    if (excludedRootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(excludedRoot, entity, storageKind)
    }
    else {
      //todo compare origins, not just their entities?
      removeLater(excludedRootFile, ExcludedFileSet::class.java, entity)
    }
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, excludedFrom: WorkspaceFileKind, entity: WorkspaceEntity) {
    val excludedRootFile = excludedRoot.virtualFile
    if (excludedRootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(excludedRoot, entity, storageKind)
    }
    else {
      removeLater(excludedRootFile, ExcludedFileSet::class.java, entity)
    }
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, directoryOnly: Boolean, entity: WorkspaceEntity) {
    registerExcludedRoot(excludedRoot, entity)
  }

  override fun registerExclusionPatterns(root: VirtualFileUrl, patterns: List<String>, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(root, entity, storageKind)
    }
    else {
      removeLater(rootFile, ExcludedFileSet.ByPattern::class.java, entity)
    }
  }

  override fun registerExclusionCondition(root: VirtualFileUrl, condition: WorkspaceFileSetExclusionCondition, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(root, entity, storageKind)
    }
    else {
      removeLater(rootFile, ExcludedFileSet.ByCondition::class.java, entity)
    }
  }

  override fun registerUnscopedExclusionCondition(root: VirtualFileUrl, condition: WorkspaceFileSetExclusionCondition, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.unregisterUrl(root, entity, storageKind)
    }
    else {
      removeLater(rootFile, ExcludedFileSet.ByUnscopedCondition::class.java, entity)
    }
  }

  private fun removeAndTrackValue(rootFile: VirtualFile, valuePredicate: (StoredFileSet) -> Boolean) {
    fileSets.removeValueIf(rootFile) { fileSet ->
      val remove = valuePredicate(fileSet)
      if (remove) {
        removedFileSets.add(fileSet)
      }
      remove
    }
  }
}

internal fun WorkspaceFileKind.toMask(): Int {
  val mask = when (this) {
    WorkspaceFileKind.CONTENT, WorkspaceFileKind.TEST_CONTENT -> WorkspaceFileKindMask.CONTENT
    WorkspaceFileKind.EXTERNAL -> WorkspaceFileKindMask.EXTERNAL_BINARY
    WorkspaceFileKind.EXTERNAL_SOURCE -> WorkspaceFileKindMask.EXTERNAL_SOURCE
    WorkspaceFileKind.EXTERNAL_NON_INDEXABLE -> WorkspaceFileKindMask.EXTERNAL_NON_INDEXABLE
    WorkspaceFileKind.CUSTOM -> WorkspaceFileKindMask.CUSTOM
    WorkspaceFileKind.CONTENT_NON_INDEXABLE -> WorkspaceFileKindMask.CONTENT_NON_INDEXABLE
  }
  return mask
}

/**
 * Collects the file sets that [delegate] stores, for the change event and for the unscoped exclusion flag.
 * Call [flush] of this registrar, not of [delegate], so that it sees the stored file sets.
 */
private class TrackingStoreFileSetsRegistrar(
  private val delegate: StoreFileSetsRegistrarImpl,
) : WorkspaceFileSetRegistrar by delegate {

  private val flushedFileSets: MutableSet<StoredFileSet> = CollectionFactory.createCustomHashingStrategySet(StoredFileSetHashingStrategy)

  /**
   * The file sets that [flush] applied. A read with not flushed file sets fails.
   */
  val registeredFileSets: MutableSet<StoredFileSet>
    get() {
      check(!delegate.hasPendingFileSets) { "Flush the registrar before the read of the registered file sets" }
      return flushedFileSets
    }

  fun flush() {
    delegate.forEachPendingFileSet { flushedFileSets.add(it) }
    delegate.flush()
  }
}

private class StoreFileSetsRegistrarImpl(
  private val virtualFileUrlManager: VirtualFileUrlManager,
  private val storageKind: EntityStorageKind,
  private val nonExistingFilesRegistry: NonExistingWorkspaceRootsRegistry,
  private val fileSets: MutableMap<VirtualFile, StoredFileSetCollection>,
  private val fileSetsByPackagePrefix: PackagePrefixStorage,
) : WorkspaceFileSetRegistrar {

  private val pendingAdditions = HashMap<VirtualFile, MutableList<StoredFileSet>>()

  val hasPendingFileSets: Boolean
    get() = pendingAdditions.isNotEmpty()

  private fun store(root: VirtualFile, fileSet: StoredFileSet) {
    pendingAdditions.computeIfAbsent(root) { SmartList() }.add(fileSet)
  }

  fun forEachPendingFileSet(action: (StoredFileSet) -> Unit) {
    for (added in pendingAdditions.values) {
      added.forEach(action)
    }
  }

  fun flush() {
    if (pendingAdditions.isEmpty()) return
    try {
      for ((root, added) in pendingAdditions) {
        val old = fileSets[root]
        fileSets[root] = old?.addAll(added) ?: added[0].addAll(added.subList(1, added.size))
      }
    }
    finally {
      pendingAdditions.clear()
    }
  }

  override fun registerFileSet(
    root: VirtualFileUrl,
    kind: WorkspaceFileKind,
    entity: WorkspaceEntity,
    customData: WorkspaceFileSetData?,
  ) {
    registerFileSet(root = root, kind = kind, entity = entity, customData = customData, recursive = true)
  }

  private fun registerFileSet(
    root: VirtualFileUrl,
    kind: WorkspaceFileKind,
    entity: WorkspaceEntity,
    customData: WorkspaceFileSetData?,
    recursive: Boolean,
  ) {
    val rootFile = root.virtualFile
    if (rootFile != null) {
      registerFileSet(rootFile, kind, entity, customData, recursive)
    }
    else {
      nonExistingFilesRegistry.registerUrl(
        root,
        NonExistingWorkspaceFileSet(entity.createPointer(), storageKind, kind, recursive, customData),
      )
    }
  }

  override fun registerFileSet(root: VirtualFile, kind: WorkspaceFileKind, entity: WorkspaceEntity, customData: WorkspaceFileSetData?) {
    virtualFileUrlManager.storeAndGet(root)
    registerFileSet(root = root, kind = kind, entity = entity, customData = customData, recursive = true)
  }

  private fun registerFileSet(
    root: VirtualFile,
    kind: WorkspaceFileKind,
    entity: WorkspaceEntity,
    customData: WorkspaceFileSetData?,
    recursive: Boolean,
  ) {
    val fileSet = WorkspaceFileSetImpl(root, kind, entity.createPointer(), storageKind, customData ?: DummyWorkspaceFileSetData, recursive)
    store(root, fileSet)
    if (customData is JvmPackageRootDataInternal) {
      fileSetsByPackagePrefix.addFileSet(customData.packagePrefix, fileSet)
    }
  }

  override fun registerNonRecursiveFileSet(
    file: VirtualFileUrl,
    kind: WorkspaceFileKind,
    entity: WorkspaceEntity,
    customData: WorkspaceFileSetData?,
  ) {
    registerFileSet(root = file, kind, entity, customData, recursive = false)
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, entity: WorkspaceEntity) {
    val excludedRootFile = excludedRoot.virtualFile
    if (excludedRootFile == null) {
      nonExistingFilesRegistry.registerUrl(
        excludedRoot,
        NonExistingWorkspaceExclude.ByFileKind(entity.createPointer(), storageKind, WorkspaceFileKindMask.ALL),
      )
    }
    else {
      val fileSet = ExcludedFileSet.ByFileKind(excludedRootFile, WorkspaceFileKindMask.ALL, entity.createPointer(), storageKind)
      store(excludedRootFile, fileSet)
    }
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, excludedFrom: WorkspaceFileKind, entity: WorkspaceEntity) {
    val file = excludedRoot.virtualFile
    val mask = when (excludedFrom) {
      WorkspaceFileKind.EXTERNAL -> WorkspaceFileKindMask.EXTERNAL or WorkspaceFileKindMask.EXTERNAL_NON_INDEXABLE
      WorkspaceFileKind.CONTENT ->  WorkspaceFileKindMask.CONTENT or WorkspaceFileKindMask.CONTENT_NON_INDEXABLE
      else -> excludedFrom.toMask()
    }
    if (file == null) {
      nonExistingFilesRegistry.registerUrl(excludedRoot, NonExistingWorkspaceExclude.ByFileKind(entity.createPointer(), storageKind, mask))
    }
    else {
      val fileSet = ExcludedFileSet.ByFileKind(file, mask, entity.createPointer(), storageKind)
      store(file, fileSet)
    }
  }

  override fun registerExcludedRoot(excludedRoot: VirtualFileUrl, directoryOnly: Boolean, entity: WorkspaceEntity) {
    if (!directoryOnly) {
      registerExcludedRoot(excludedRoot, entity)
      return
    }
    val excludedRootFile = excludedRoot.virtualFile
    if (excludedRootFile == null) {
      nonExistingFilesRegistry.registerUrl(excludedRoot, NonExistingWorkspaceExclude.DirectoryRoot(entity.createPointer(), storageKind))
    }
    else {
      store(excludedRootFile, ExcludedFileSet.DirectoryRoot(excludedRootFile, entity.createPointer(), storageKind))
    }
  }

  override fun registerExclusionPatterns(root: VirtualFileUrl, patterns: List<String>, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (!patterns.isEmpty()) {
      if (rootFile == null) {
        nonExistingFilesRegistry.registerUrl(root, NonExistingWorkspaceExclude.ByPattern(entity.createPointer(), storageKind, patterns))
      }
      else {
        val fileSet = ExcludedFileSet.ByPattern(rootFile, patterns, entity.createPointer(), storageKind)
        store(rootFile, fileSet)
      }
    }
  }

  override fun registerExclusionCondition(root: VirtualFileUrl, condition: WorkspaceFileSetExclusionCondition, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.registerUrl(root, NonExistingWorkspaceExclude.ByCondition(entity.createPointer(), storageKind, condition))
    }
    else {
      val fileSet = ExcludedFileSet.ByCondition(rootFile, condition, entity.createPointer(), storageKind)
      store(rootFile, fileSet)
    }
  }

  override fun registerUnscopedExclusionCondition(root: VirtualFileUrl, condition: WorkspaceFileSetExclusionCondition, entity: WorkspaceEntity) {
    val rootFile = root.virtualFile
    if (rootFile == null) {
      nonExistingFilesRegistry.registerUrl(
        root,
        NonExistingWorkspaceExclude.ByUnscopedCondition(entity.createPointer(), storageKind, condition),
      )
    }
    else {
      val fileSet = ExcludedFileSet.ByUnscopedCondition(rootFile, condition, entity.createPointer(), storageKind)
      store(rootFile, fileSet)
    }
  }

}

private object StoredFileSetHashingStrategy: HashingStrategy<StoredFileSet> {
  override fun hashCode(set: StoredFileSet?): Int = set?.hashcodeOfProperties() ?: 0

  override fun equals(set1: StoredFileSet?, set2: StoredFileSet?): Boolean =
    set1 === set2 || set1 != null && set2 != null && set1.hasSameProperties(set2)
}
