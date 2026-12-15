package com.intellij.python.pyproject.model.internal.workspaceBridge

import com.intellij.python.sdk.backend.pyInterpreterDependency
import com.intellij.configurationStore.saveSettings
import com.intellij.java.workspace.entities.JavaSourceRootPropertiesEntity
import com.intellij.java.workspace.entities.javaResourceRoots
import com.intellij.java.workspace.entities.javaSourceRoots
import com.intellij.java.workspace.entities.modifyJavaResourceRootPropertiesEntity
import com.intellij.java.workspace.entities.modifyJavaSourceRootPropertiesEntity
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ExternalProjectSystemRegistry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ProjectModelExternalSource
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsImportedEntitySource
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.ContentRootEntity
import com.intellij.platform.workspace.jps.entities.customSourceRootProperties
import com.intellij.platform.workspace.jps.entities.modifyCustomSourceRootPropertiesEntity
import com.intellij.platform.workspace.jps.entities.modifyFacetEntity
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.ExcludeUrlEntityBuilder
import com.intellij.platform.workspace.jps.entities.ExternalSystemModuleOptionsEntity
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntityBuilder
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.jps.entities.exModuleOptions
import com.intellij.platform.workspace.jps.entities.modifyContentRootEntity
import com.intellij.platform.workspace.jps.entities.modifyExcludeUrlEntity
import com.intellij.platform.workspace.jps.entities.modifyExternalSystemModuleOptionsEntity
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.jps.entities.modifySourceRootEntity
import com.intellij.platform.workspace.jps.entities.sdkId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.WorkspaceEntity
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.project.stateStore
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.model.internal.PY_PROJECT_SYSTEM_ID
import com.intellij.python.pyproject.model.internal.PyProjectTomlBundle
import com.intellij.python.pyproject.model.internal.modulesWithOtherTools
import com.intellij.python.pyproject.model.internal.notifyModelRebuilt
import com.intellij.python.pyproject.model.internal.toolsByModule
import com.intellij.python.pyproject.model.internal.pyProjectToml.FSWalkInfoWithToml
import com.intellij.python.pyproject.model.internal.pyProjectToml.getDependenciesFromToml
import com.intellij.python.pyproject.model.spi.ProjectName
import com.intellij.python.pyproject.model.spi.PyProjectManager
import com.intellij.python.pyproject.model.spi.PyProjectTomlProject
import com.intellij.python.pyproject.model.spi.WorkspaceName
import com.intellij.python.pyproject.model.spi.plus
import com.intellij.python.pyproject.model.spi.resolveSrcRoots
import com.intellij.python.pyproject.safeGet
import com.intellij.workspaceModel.ide.legacyBridge.LegacyBridgeJpsEntitySourceFactory
import com.intellij.workspaceModel.ide.toPath
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.getPyProjects
import com.jetbrains.python.project.project
import com.jetbrains.python.sdk.internal.PYTHON_MODULE_ID
import com.jetbrains.python.venvReader.Directory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.time.Duration
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

private val logger = fileLogger()

/**
 * Collect all excluded folder paths from the workspace model.
 *
 * The result is one set over every content root. `toRebuildRequest` of the tracker relies on that union: it
 * ignores a url that one change removes and another adds, because the union then stays equal. A result per
 * content root would break that reasoning.
 */
internal fun collectExcludedPaths(project: Project): Set<Path> {
  return project.workspaceModel.currentSnapshot.entities<ContentRootEntity>()
    .flatMap { cr -> cr.excludedUrls.asSequence().map { it.url.toPath() } }.toSet()
}

/** Collect the paths of all source roots of every type, such as sources, tests, resources and test resources. */
internal fun collectSourceRootPaths(project: Project): Set<Path> {
  return project.workspaceModel.currentSnapshot.entities<SourceRootEntity>().map { it.url.toPath() }.toSet()
}

internal suspend fun rebuildProjectModel(project: Project, files: FSWalkInfoWithToml) {
  logger.debug {
    buildString {
      appendLine("Build request for files count ${files.tomlFiles.size}")
      for (file in files.tomlFiles.keys) {
        appendLine("Building model for file $file")
      }
    }
  }
  changeWorkspaceMutex.withLock {
    for (attempt in 1..MODEL_UPDATE_ATTEMPTS) {
      val lastAttempt = attempt == MODEL_UPDATE_ATTEMPTS
      val outcome = tryRebuildProjectModel(project, files, lastAttempt)
      if (outcome != BuildOutcome.NOT_APPLIED) {
        saveProjectSettings(project)
        if (outcome == BuildOutcome.SUFFIX_TO_DROP) {
          // The platform has renamed the .iml files of this build by now, so the freed names are safe to take.
          logger.debug { "A module keeps a suffix that the next build drops. One more build settles the names." }
          tryRebuildProjectModel(project, files, lastAttempt = true)
          saveProjectSettings(project)
        }
        return@withLock
      }
      // The last attempt writes the model whatever the module set holds, so it never asks for a repeat.
      // A repeat here would leave the loop with no model, no saved settings and no report of either.
      check(!lastAttempt) { "The last attempt of the model build has to write the model" }
      logger.debug { "The module set changed during the build. Attempt $attempt of $MODEL_UPDATE_ATTEMPTS." }
    }
  }
}

/** Flushes the .iml files to disk, to make the changes visible for VCS and to prevent races with VFS. */
private suspend fun saveProjectSettings(project: Project) {
  val saved = measureTime { saveSettings(project) }
  logger.debug { "Saved the project settings in $saved" }
}

/** What one build of [tryRebuildProjectModel] did. */
private enum class BuildOutcome {
  /** The platform changed the module set in the meantime, and the build wrote nothing. */
  NOT_APPLIED,

  /** The build wrote the model, and its names are final. */
  APPLIED,

  /**
   * The build wrote the model, and a module of an entry has a suffix that the next build drops. A build cannot take a
   * name that it frees itself, see [assignNames], so a module can keep `name@1` for one build (PY-94839).
   */
  SUFFIX_TO_DROP,
}

/**
 * Removes every pyproject-generated module, redistributes their source/excluded roots to the
 * deepest surviving content root. Root module (covering project basePath) is demoted to plain
 * `.iml`, never deleted — otherwise a toml-only project ends up module-less.
 *
 * Shares [changeWorkspaceMutex] with [rebuildProjectModel].
 */
internal suspend fun cleanupPyProjectBasedModulesImpl(project: Project) {
  changeWorkspaceMutex.withLock {
    // Probe .exists() on IO before the non-suspend `workspaceModel.update` callback (PY-93016).
    val existingUrls = probeExistingUrlsForPyProjectModules(project)
    val toolsBefore = toolsByModule(project)

    project.workspaceModel.update(PyProjectTomlBundle.message("action.PyProjectTomlSyncAction.description")) { projectStorage ->
      if (!modelOwnsModules()) {
        detachAllKeptModules(projectStorage)
        return@update
      }
      val ourModules = projectStorage.entities<ModuleEntity>().filter { it.entitySource.isPythonEntity }.toList()
      if (ourModules.isEmpty()) return@update

      val basePath = project.stateStore.projectBasePath

      // Demote the root module instead of deleting it — target for orphan roots must survive.
      // Match by "covers" (basePath under a content root), not equality.
      val rootModule = ourModules.firstOrNull { m ->
        m.contentRoots.any { cr -> basePath.startsWith(cr.url.toPath()) }
      }
      if (rootModule != null) {
        demoteModuleToPlainIml(rootModule, createEntitySourceImpl(project, null), projectStorage)
      }
      val toDelete = ourModules.filter { it != rootModule }

      // Index non-ours content roots — includes the just-demoted root.
      val survivingIndex = ContentRootIndex(
        projectStorage.entities<ModuleEntity>()
          .filterNot { it.entitySource.isPythonEntity }
          .flatMap { it.contentRoots }
          .toList()
      )

      // Per-module: pick one target by location, then move all of this module's roots to it.
      val buckets = RelocationBuckets()
      for (module in toDelete) {
        val target = module.contentRoots.firstNotNullOfOrNull { survivingIndex.deepestContaining(it.url.toPath()) } ?: continue

        // Drop sources at the module's own content root path — degenerate artefact.
        val moduleContentRootUrls = module.contentRoots.mapTo(HashSet()) { it.url.url }
        for (cr in module.contentRoots) {
          buckets.sources.collect(cr) { sr ->
            target.takeIf { sr.url.url !in moduleContentRootUrls && sr.url.url in existingUrls }
          }
          // Excludes keep intent even if directory absent (`build`, `.venv`).
          buckets.excludes.collect(cr) { target }
        }
      }

      // Apply merges before deletion so target entities are still live and reachable.
      projectStorage.addRelocatedRoots(buckets)

      // `removeEntity` doesn't update referrers — strip stale ModuleDependency from survivors
      // before deletions land, otherwise `saveSettings` writes bogus `<orderEntry>` to .iml.
      val deletedNames = toDelete.mapTo(HashSet()) { it.name }
      if (deletedNames.isNotEmpty()) {
        for (module in projectStorage.entities<ModuleEntity>()) {
          if (module in toDelete) continue
          projectStorage.modifyModuleEntity(module) {
            this.dependencies = this.dependencies.filterNot { it is ModuleDependency && it.module.name in deletedNames }.toMutableList()
          }
        }
      }

      for (module in toDelete) projectStorage.removeEntity(module)
    }
    saveSettings(project)
    // Trigger SDK auto-configuration on survivors (uv pins interpreter on sub-module).
    notifyModelRebuilt(project, modulesWithOtherTools(project, toolsBefore))
  }
}

/**
 * Urls of pyproject-module roots whose on-disk path exists. `.exists()` runs on [Dispatchers.IO]
 * (non-suspend `workspaceModel.update` can't block). Snapshot-race → dropped orphan root; tolerated.
 */
private suspend fun probeExistingUrlsForPyProjectModules(project: Project): Set<String> {
  val urlToPath = HashMap<String, Path>()
  for (module in project.workspaceModel.currentSnapshot.entities<ModuleEntity>()) {
    if (!module.entitySource.isPythonEntity) continue
    for (cr in module.contentRoots) cr.allRootPaths { url, path -> urlToPath.putIfAbsent(url, path) }
  }
  if (urlToPath.isEmpty()) return emptySet()
  return withContext(Dispatchers.IO) {
    urlToPath.entries.mapNotNullTo(HashSet()) { (url, path) -> url.takeIf { path.exists() } }
  }
}

/** Visit every url/path pair of `cr.sourceRoots + cr.excludedUrls` once. */
private inline fun ContentRootEntity.allRootPaths(block: (url: String, path: Path) -> Unit) {
  for (sr in sourceRoots) block(sr.url.url, sr.url.toPath())
  for (eu in excludedUrls) block(eu.url.url, eu.url.toPath())
}

/**
 * Convert a pyproject-sourced module back to plain `.iml`. Rewrites entity source on module +
 * every child the JPS serializer routes by [EntitySource]: facets, content roots, source roots,
 * excludes, javaSource/Resource roots, customSourceRootProperties.
 */
private fun demoteModuleToPlainIml(
  module: ModuleEntity,
  plainEntitySource: EntitySource,
  projectStorage: MutableEntityStorage,
) {
  module.pyProjectTomlEntity?.let { projectStorage.removeEntity(it) }
  module.exModuleOptions?.let { projectStorage.removeEntity(it) }

  for (facet in module.facets.toList()) {
    projectStorage.modifyFacetEntity(facet) { this.entitySource = plainEntitySource }
  }

  projectStorage.modifyModuleEntity(module) { this.entitySource = plainEntitySource }

  // Re-fetch — modifyModuleEntity invalidates the old reference.
  val freshModule = projectStorage.resolve(ModuleId(module.name)) ?: return
  for (cr in freshModule.contentRoots) {
    projectStorage.mergeRoots(cr, entitySource = plainEntitySource)
    for (sr in cr.sourceRoots) {
      for (resource in sr.javaResourceRoots) {
        projectStorage.modifyJavaResourceRootPropertiesEntity(resource) { this.entitySource = plainEntitySource }
      }
      sr.customSourceRootProperties?.let { custom ->
        projectStorage.modifyCustomSourceRootPropertiesEntity(custom) { this.entitySource = plainEntitySource }
      }
    }
  }
}

/**
 * Implementation of [com.intellij.python.pyproject.model.api.getPythonDependencies]. Reads the
 * backing module's raw `ModuleRootManager.dependencies` under a `readAction`, then intersects it
 * with the project's PyProjects — non-python order entries never leave this layer, so the public
 * API hands callers a [PyProject]-typed set.
 */
internal suspend fun PyProject.getPythonDependenciesImpl(): Set<PyProject> {
  val allProjects = project.getPyProjects()
  val subject = residesOnModule
  return readAction {
    val depModules = ModuleRootManager.getInstance(subject).dependencies.toHashSet()
    allProjects.filterTo(HashSet()) { it.residesOnModule in depModules }
  }
}

/**
 * Builds the model once, and returns false when the platform changed the module set in the meantime.
 *
 * The mutex serializes one pyproject build against another, and against nothing else. The platform loads the
 * JPS files on its own, so a new `.iml` can add a module while this method runs. The name dedup reads the
 * module names, hence a stale read can produce a name that the new module already holds.
 *
 * [generatePyProjectTomlEntries] suspends, and the block of `WorkspaceModel.update` does not, so the read and
 * the write cannot share one lock. The method compares the names again inside the update instead, and it asks
 * the caller for one more attempt when they differ.
 *
 * On [lastAttempt] the model is written with the names of that attempt, so the method never returns
 * [BuildOutcome.NOT_APPLIED]. A model that lags one JPS change is better than no model at all, and the next VFS event
 * starts a new build.
 *
 * A contract of Kotlin cannot hold that rule. `implies` reads the return of a method and states a fact about
 * an argument, and this rule reads an argument and states a fact about the return. The caller therefore
 * checks the rule.
 */
private suspend fun tryRebuildProjectModel(project: Project, files: FSWalkInfoWithToml, lastAttempt: Boolean): BuildOutcome {
  val currentSnapshot = project.workspaceModel.currentSnapshot

  // All module names (Python and non-Python) — module names must be unique across the project.
  // A stale registration does not reserve its name. `applyProjectModel` removes it (PY-91133).
  val allModuleNames: Set<String> = currentSnapshot.entities<ModuleEntity>()
    .filterNot { it.isStaleRegistration() }
    .map { it.name }.toSet()

  // Existing module names keyed by their content root directory. In PyCharm each module is a Python module, and in another
  // IDE the model keeps the module at the directory of an entry, see applyKeepingModules.
  val existingPythonNames: Map<Path, String> =
    currentSnapshot.entities<ModuleEntity>().mapNotNull { module ->
      val moduleRootPath = module.contentRoots.singleOrNull()?.url?.toPath()
      moduleRootPath?.let { it to module.name }
    }.toMap()

  val (entries, entriesTime) = measureTimedValue {
    generatePyProjectTomlEntries(files, existingPythonNames, allModuleNames)
  }

  var outcome = BuildOutcome.APPLIED
  var applyTime = Duration.ZERO
  var clashTime = Duration.ZERO
  val updateTime = measureTime {
    project.workspaceModel.update(PyProjectTomlBundle.message("action.PyProjectTomlSyncAction.description")) { projectStorage ->
      val namesNow = projectStorage.entities<ModuleEntity>()
        .filterNot { it.isStaleRegistration() }
        .map { it.name }.toSet()
      if (namesNow != allModuleNames && !lastAttempt) {
        outcome = BuildOutcome.NOT_APPLIED
        return@update
      }
      preserveRootModule(project, projectStorage) {
        applyTime = measureTime { applyProjectModel(entries, project, projectStorage) }
        clashTime = measureTime { ensureNoSrcIntersectsWithOtherRoots(projectStorage) }
      }
      if (modelOwnsModules() && hasSuffixToDrop(entries, projectStorage.entities<ModuleEntity>().mapTo(HashSet()) { it.name })) {
        outcome = BuildOutcome.SUFFIX_TO_DROP
      }
    }
  }
  // The split answers "where does the apply spend its time?" (PY-91841).
  logger.debug {
    "Model apply: ${entries.size} entries in $entriesTime, " +
    "workspace update $updateTime (entities $applyTime, clash check $clashTime)"
  }
  return outcome
}

/**
 * Whether the next build renames the module of one of [entries], see [assignNames]: the entry has a suffix, and its
 * natural name is not among [moduleNames] and belongs to no other entry. Only a model that owns its modules renames
 * them, see [modelOwnsModules].
 */
private fun hasSuffixToDrop(entries: Set<PyProjectTomlBasedEntryImpl>, moduleNames: Set<String>): Boolean {
  val naturalNameCounts = entries.groupingBy { it.pyProjectToml.project.name }.eachCount()
  return entries.any { entry ->
    val naturalName = entry.pyProjectToml.project.name
    entry.name.name != naturalName && naturalName !in moduleNames && naturalNameCounts[naturalName] == 1
  }
}

/**
 * The value of the deepest key of [byPath] that is [path] itself or an ancestor of [path]. Null if none is.
 *
 * A caller wants the innermost match. Every key that is an ancestor of one path is comparable to every other
 * such key, so the matches form one chain and the deepest match is the innermost. A walk up from [path] meets
 * the deepest match first, hence it costs the depth of [path] and not the size of [byPath] (PY-91841).
 */
@VisibleForTesting
internal fun <T : Any> findInnermost(path: Path, byPath: Map<Path, T>): T? {
  var directory: Path? = path
  while (directory != null) {
    byPath[directory]?.let { return it }
    directory = directory.parent
  }
  return null
}


/** How often a build may repeat when the platform changes the module set at the same time. */
private const val MODEL_UPDATE_ATTEMPTS = 3

/**
 * Apply the desired project model described by [entries] directly to [projectStorage].
 * Renames are safe because the dedup reserves all current module names — renamed modules
 * always get genuinely new names that can't trigger the VFS cascade (PY-89055).
 */
private fun applyProjectModel(
  entries: Set<PyProjectTomlBasedEntryImpl>,
  project: Project,
  projectStorage: MutableEntityStorage,
) {
  if (!modelOwnsModules()) {
    applyKeepingModules(entries, project, projectStorage)
    return
  }
  val virtualFileUrlManager = project.workspaceModel.getVirtualFileUrlManager()
  val allModules = projectStorage.entities<ModuleEntity>().toList()
  val pyProjectTomlModules = allModules.filter { it.entitySource.isPythonEntity }

  val matched = matchEntriesToModules(entries, allModules, pyProjectTomlModules, virtualFileUrlManager)
  val newEntries = entries - matched.keys
  val orphanModules = pyProjectTomlModules - matched.values.toSet()

  // An entry took the name of a stale registration, because `rebuildProjectModel` freed that name.
  // Remove the dead module first. If no entry took the name, keep the module and change nothing.
  val entryNames = entries.map { it.name.name }.toSet()
  val staleModules = allModules.filter { it.isStaleRegistration() && it.name in entryNames }

  logIfNeeded(projectStorage, "before apply")

  for (module in orphanModules + staleModules) {
    deleteModule(module, projectStorage)
  }
  for ((entry, module) in matched) {
    updateModule(entry, module, project, projectStorage, virtualFileUrlManager)
  }
  for (entry in newEntries) {
    addNewModule(entry, project, projectStorage, virtualFileUrlManager)
  }

  logIfNeeded(projectStorage, "after apply")
}

/**
 * Match pyproject.toml entries to existing workspace modules in two passes.
 */
private fun matchEntriesToModules(
  entries: Set<PyProjectTomlBasedEntryImpl>,
  allModules: List<ModuleEntity>,
  pyProjectTomlModules: List<ModuleEntity>,
  virtualFileUrlManager: VirtualFileUrlManager,
): Map<PyProjectTomlBasedEntryImpl, ModuleEntity> {
  val matched = LinkedHashMap<PyProjectTomlBasedEntryImpl, ModuleEntity>()
  val claimedModules = mutableSetOf<ModuleEntity>()

  // First pass: match by location, so the model adopts any module at the same root. This runs in PyCharm only, see
  // modelOwnsModules, where each module is a Python module. This is the primary and most reliable matching strategy.
  val moduleAnchors = allModules.associateWith { ModuleAnchor(it) }
  for (entry in entries) {
    val entryRootUrl = entry.root.toVirtualFileUrl(virtualFileUrlManager)
    val entryTomlDirUrl = entry.tomlFile.parent.toVirtualFileUrl(virtualFileUrlManager)
    val module = moduleAnchors.entries.firstOrNull { (m, anchor) ->
      m !in claimedModules && anchor.sameLocation(entryTomlDirUrl, entryRootUrl)
    }?.key
    if (module != null) {
      matched[entry] = module
      claimedModules.add(module)
    }
  }

  // Second pass: match remaining (location-unmatched) entries by name against unclaimed pyproject.toml-based modules.
  //
  // An unclaimed pyproject module here means its original pyproject.toml location no longer exists (directory
  // was renamed/moved). Matching by name lets us "carry over" the old module entity to the new location,
  // preserving user-configured state that would otherwise be lost: SDK, facets, manually added source/exclude roots, etc.
  //
  // Trade-off: if two unrelated pyproject.toml files happen to share a name and both change locations
  // simultaneously, the heuristic can cross-wire them. In practice this is rare.
  //
  // This heuristic is debatable — if it causes unexpected behavior or bugs, consider removing it entirely.
  for (entry in entries) {
    if (entry in matched) continue
    val module = pyProjectTomlModules.firstOrNull { m ->
      m !in claimedModules && m.name.substringBefore('@') == entry.name.name.substringBefore('@')
    }
    if (module != null) {
      matched[entry] = module
      claimedModules.add(module)
    }
  }

  return matched
}

/**
 * This is a workaround for IJPL-254167.
 *
 * JPS makes such a module when `modules.xml` points to an `.iml` file that JPS cannot read.
 * The module then has no type and no content root, so it adds nothing to the project model.
 * It also held its own name, and the importer gave the new module the name `<name>@1` (PY-91133).
 */
internal fun ModuleEntity.isStaleRegistration(): Boolean =
  type == null && contentRoots.isEmpty() && !entitySource.isPythonEntity

private fun deleteModule(
  module: ModuleEntity,
  projectStorage: MutableEntityStorage,
) {
  // Preserve source roots and excluded folders by relocating them to the parent module,
  // but only if the underlying directory still physically exists on disk.
  val otherContentRootIndex = ContentRootIndex(projectStorage.entities<ContentRootEntity>().filter { it.module != module }.toList())

  val buckets = RelocationBuckets()
  for (cr in module.contentRoots) {
    val parent = otherContentRootIndex.deepestContaining(cr.url.toPath()) ?: continue
    buckets.sources.collect(cr) { sr -> parent.takeIf { sr.url.toPath().exists() } }
    buckets.excludes.collect(cr) { eu -> parent.takeIf { eu.url.toPath().exists() } }
  }

  projectStorage.addRelocatedRoots(buckets)

  projectStorage.removeEntity(module)
}

/** Update a matched module: rename + update properties + update/create child entities. */
private fun updateModule(
  entry: PyProjectTomlBasedEntryImpl,
  module: ModuleEntity,
  project: Project,
  projectStorage: MutableEntityStorage,
  virtualFileUrlManager: VirtualFileUrlManager,
) {
  val entitySource = if (module.entitySource.isPythonEntity) module.entitySource else createEntitySourceForPyProjectToml(project)
  val entryRootUrl = entry.root.toVirtualFileUrl(virtualFileUrlManager)
  val tomlDirUrl = entry.tomlFile.parent.toVirtualFileUrl(virtualFileUrlManager)
  val desiredSourceRootUrls = entry.sourceRoots.map { it.toVirtualFileUrl(virtualFileUrlManager) }.toSet()
  val participatedTools = buildParticipatedToolsMap(entry)

  val existingContentRoot = module.contentRoots.firstOrNull { it.url == entryRootUrl }
  val existingPyProjectToml = module.pyProjectTomlEntity
  val existingExModuleOptions = module.exModuleOptions

  val desiredModuleDeps = entry.dependencies.map { it.name }.toSet()
  val desiredModuleDepIds = entry.dependencies.map { it.name }
  val existingModuleDeps = module.dependencies.filterIsInstance<ModuleDependency>().map { it.module.name }.toSet()
  val isModuleDependenciesChanged = modelWritesModuleDependencies() && existingModuleDeps != desiredModuleDeps

  // At most ONE modifyModuleEntity call per module to avoid "persistent id already exists" errors
  // and UI flicker from multiple change events.
  val needsModuleModify =
    module.name != entry.name.name
    || module.entitySource != entitySource
    || existingContentRoot == null
    || existingPyProjectToml == null
    || existingExModuleOptions == null
    || isModuleDependenciesChanged

  if (needsModuleModify) {
    if (module.name != entry.name.name) {
      logger.debug { "Renaming module '${module.name}' -> '${entry.name.name}'" }
    }

    projectStorage.modifyModuleEntity(module) {
      this.name = entry.name.name
      this.entitySource = entitySource

      if (isModuleDependenciesChanged) {
        // Replacing `dependencies` wipes the SdkDependency item and the interpreter library entry — save and restore them.
        val existingSdk = module.sdkId
        val existingInterpreter = module.dependencies.pyInterpreterDependency
        this.dependencies = mutableListOf<com.intellij.platform.workspace.jps.entities.ModuleDependencyItem>().apply {
          add(ModuleSourceDependency)
          for (depName in entry.dependencies) {
            add(ModuleDependency(ModuleId(depName.name), true, DependencyScope.COMPILE, false))
          }
          existingInterpreter?.let(::add)
        }
        this.sdkId = existingSdk
      }

      if (existingContentRoot == null) {
        this.contentRoots = listOf(ContentRootEntity(entryRootUrl, emptyList(), entitySource) {
          this.sourceRoots = desiredSourceRootUrls.map { pyProjectSourceRoot(it, entitySource) }
        })
      }
      if (existingPyProjectToml == null) {
        this.pyProjectTomlEntity = PyProjectTomlWorkspaceEntity(
          participatedTools = participatedTools,
          dirWithToml = tomlDirUrl,
          dependencies = desiredModuleDepIds,
          sourceRoots = desiredSourceRootUrls.toList(),
          addedSourceRoots = emptyList(),
          entitySource = entitySource,
        )
      }
      if (existingExModuleOptions == null) {
        this.exModuleOptions = ExternalSystemModuleOptionsEntity(entitySource) {
          this.externalSystem = PY_PROJECT_SYSTEM_ID.id
        }
      }
    }
  }

  // Another importer, such as Bazel, can give one source to all its modules. Then only the known children move, see below.
  if (module.entitySource != entitySource && module.entitySource.isFileOfOneModule) {
    projectStorage.moveToEntitySource(module.entitySource, entitySource)
  }

  existingContentRoot?.let { cr ->
    projectStorage.mergeRoots(
      target = cr,
      sourcesToAdd = desiredSourceRootUrls.map { pyProjectSourceRoot(it, entitySource) },
      entitySource = entitySource,
    )
  }

  existingPyProjectToml?.takeIf {
    it.participatedTools != participatedTools || it.dirWithToml != tomlDirUrl || it.entitySource != entitySource ||
    it.dependencies != desiredModuleDepIds || it.sourceRoots != desiredSourceRootUrls.toList()
  }?.let {
    projectStorage.modifyPyProjectTomlWorkspaceEntity(it) {
      this.participatedTools = participatedTools
      this.dirWithToml = tomlDirUrl
      this.dependencies = desiredModuleDepIds.toMutableList()
      this.sourceRoots = desiredSourceRootUrls.toMutableList()
      this.entitySource = entitySource
    }
  }

  existingExModuleOptions?.takeIf {
    it.externalSystem != PY_PROJECT_SYSTEM_ID.id || it.entitySource != entitySource
  }?.let {
    projectStorage.modifyExternalSystemModuleOptionsEntity(it) {
      this.externalSystem = PY_PROJECT_SYSTEM_ID.id
      this.entitySource = entitySource
    }
  }
}

/** Add a new module for an entry that didn't match any existing module. */
private fun addNewModule(
  entry: PyProjectTomlBasedEntryImpl,
  project: Project,
  projectStorage: MutableEntityStorage,
  virtualFileUrlManager: VirtualFileUrlManager,
) {
  val entitySource = createEntitySourceForPyProjectToml(project)
  val tomlDirUrl = entry.tomlFile.parent.toVirtualFileUrl(virtualFileUrlManager)
  val entryRootUrl = entry.root.toVirtualFileUrl(virtualFileUrlManager)
  val participatedTools = buildParticipatedToolsMap(entry)

  projectStorage addEntity ModuleEntity(entry.name.name, emptyList(), entitySource) {
    dependencies += ModuleSourceDependency
    if (modelWritesModuleDependencies()) {
      for (depName in entry.dependencies) {
        dependencies += ModuleDependency(ModuleId(depName.name), true, DependencyScope.COMPILE, false)
      }
    }
    contentRoots = listOf(ContentRootEntity(entryRootUrl, emptyList(), entitySource) {
      sourceRoots = entry.sourceRoots.map { pyProjectSourceRoot(it.toVirtualFileUrl(virtualFileUrlManager), entitySource) }
    })
    pyProjectTomlEntity = PyProjectTomlWorkspaceEntity(
      participatedTools = participatedTools,
      dirWithToml = tomlDirUrl,
      dependencies = entry.dependencies.map { it.name },
      sourceRoots = entry.sourceRoots.map { it.toVirtualFileUrl(virtualFileUrlManager) },
      addedSourceRoots = emptyList(),
      entitySource = entitySource,
    )
    exModuleOptions = ExternalSystemModuleOptionsEntity(entitySource) {
      externalSystem = PY_PROJECT_SYSTEM_ID.id
    }
  }
}

internal fun buildParticipatedToolsMap(entry: PyProjectTomlBasedEntryImpl): Map<ToolId, ModuleId?> {
  val participatedTools: MutableMap<ToolId, ModuleId?> = entry.relationsWithTools.associate { Pair(it.toolId, null) }.toMutableMap()
  for (relation in entry.relationsWithTools) {
    when (relation) {
      is PyProjectTomlToolRelation.SimpleRelation -> Unit
      is PyProjectTomlToolRelation.WorkspaceMember -> {
        participatedTools[relation.toolId] = ModuleId(relation.workspace.name)
      }
    }
  }
  return participatedTools
}


private fun logIfNeeded(projectStorage: MutableEntityStorage, title: String) {
  logger.debug {
    buildString {
      appendLine("WSM $title")
      for (moduleEntity in projectStorage.entities<ModuleEntity>()) {
        appendLine("${moduleEntity.name} (${moduleEntity.entitySource}) num of roots ${moduleEntity.contentRoots.size}")
      }
    }
  }
}

/**
 * No module should have source/exclude roots that clash with a content root of another module.
 * Clashing roots are relocated to the innermost owning child module instead of being dropped (PY-89073).
 */
private fun ensureNoSrcIntersectsWithOtherRoots(projectStorage: MutableEntityStorage) {
  val allContentRoots = projectStorage.entities<ModuleEntity>().flatMap { it.contentRoots }.toList()
  // `clashTarget` reads every content root for every source root and for every excluded url. The product of
  // these three numbers is the cost of this method, so the log must carry all of them (PY-91841). The two
  // sums walk every content root, hence the lambda: it keeps that walk out of a run that logs nothing.
  logger.debug {
    "Clash check over ${allContentRoots.size} content roots, " +
    "${allContentRoots.sumOf { it.sourceRoots.size }} source roots, " +
    "${allContentRoots.sumOf { it.excludedUrls.size }} excluded urls"
  }

  val pathsToRemove = mutableMapOf<ContentRootEntity, MutableSet<Path>>()
  val buckets = RelocationBuckets()
  val contentRootIndex = ContentRootIndex(allContentRoots)

  /** Innermost content root containing [path] that belongs to a different module than [cr], or null. */
  fun clashTarget(cr: ContentRootEntity, path: Path): ContentRootEntity? =
    contentRootIndex.deepestContaining(path)?.takeIf { it.module != cr.module }?.also {
      pathsToRemove.getOrPut(cr) { mutableSetOf() }.add(path)
    }

  for (cr in allContentRoots) {
    buckets.sources.collect(cr) { sr -> clashTarget(cr, sr.url.toPath()) }
    buckets.excludes.collect(cr) { eu -> clashTarget(cr, eu.url.toPath()) }
  }

  // Remove clashing roots from their current content roots and add to targets
  projectStorage.addRelocatedRoots(buckets)

  for ((cr, paths) in pathsToRemove) {
    logger.info("Relocating roots from '${cr.module.name}': $paths")
    projectStorage.modifyContentRootEntity(cr) {
      sourceRoots = sourceRoots.filterNot { it.url.toPath() in paths }
      excludedUrls = excludedUrls.filterNot { it.url.toPath() in paths }
    }
  }
}

/** Add the collected roots to their target content roots, with one modification for each target. */
private fun MutableEntityStorage.addRelocatedRoots(buckets: RelocationBuckets) {
  for (target in (buckets.sources.byTarget.keys + buckets.excludes.byTarget.keys)) {
    mergeRoots(
      target = target,
      sourcesToAdd = buckets.sources.byTarget[target] ?: emptyList(),
      excludesToAdd = buckets.excludes.byTarget[target] ?: emptyList(),
    )
  }
}

/**
 * Whether this source is the `.iml` file of one module, so each entity that has it belongs to that module. The platform
 * makes a new [JpsProjectFileEntitySource.FileInDirectory] for each file.
 */
private val EntitySource.isFileOfOneModule: Boolean
  get() = this is JpsProjectFileEntitySource.FileInDirectory ||
          (this as? JpsImportedEntitySource)?.internalFile is JpsProjectFileEntitySource.FileInDirectory

/**
 * Give each entity of [oldSource] the [newSource], when the model adopts a module. [oldSource] is the source of the `.iml`
 * file of that module, see [isFileOfOneModule], so all its entities belong to the module. An entity that kept [oldSource]
 * would name no file, and the save would delete the `.iml` that [newSource] now writes. `ModuleImlFileEntity` is such a
 * child.
 */
private fun MutableEntityStorage.moveToEntitySource(oldSource: EntitySource, newSource: EntitySource) {
  for (entity in entitiesBySource { it == oldSource }.toList()) {
    modifyEntity(WorkspaceEntity.Builder::class.java, entity) { this.entitySource = newSource }
  }
}

/**
 * Write [sourcesToAdd] and [excludesToAdd] to [target]. One directory gets one entity.
 *
 * The target keeps the entity that it holds for a url already. The function also drops a second entity for one
 * directory that the target holds, so the sync converges. [entitySource] stamps the target and each root of it.
 *
 * The function makes no modification when nothing changes. A needless modification sends a change event and rewrites
 * the `.iml` file.
 */
private fun MutableEntityStorage.mergeRoots(
  target: ContentRootEntity,
  sourcesToAdd: List<SourceRootEntityBuilder> = emptyList(),
  excludesToAdd: List<ExcludeUrlEntityBuilder> = emptyList(),
  entitySource: EntitySource = target.entitySource,
) {
  val sourceUrls = target.sourceRoots.map { it.url.url }
  val excludeUrls = target.excludedUrls.map { it.url.url }
  val newSources = sourcesToAdd.filter { it.url.url !in sourceUrls }
  val newExcludes = excludesToAdd.filter { it.url.url !in excludeUrls }
  val holdsDuplicate = sourceUrls.size != sourceUrls.toSet().size || excludeUrls.size != excludeUrls.toSet().size
  val holdsOtherSource = target.entitySource != entitySource
                         || target.sourceRoots.any { it.entitySource != entitySource }
                         || target.excludedUrls.any { it.entitySource != entitySource }
  if (newSources.isEmpty() && newExcludes.isEmpty() && !holdsDuplicate && !holdsOtherSource) return

  // A modification keeps the properties of a root, which a new entity for the same url loses.
  for (sourceRoot in target.sourceRoots.filter { it.entitySource != entitySource }) {
    for (properties in sourceRoot.javaSourceRoots) {
      modifyJavaSourceRootPropertiesEntity(properties) { this.entitySource = entitySource }
    }
    modifySourceRootEntity(sourceRoot) { this.entitySource = entitySource }
  }
  for (excludedUrl in target.excludedUrls.filter { it.entitySource != entitySource }) {
    modifyExcludeUrlEntity(excludedUrl) { this.entitySource = entitySource }
  }
  modifyContentRootEntity(target) {
    this.entitySource = entitySource
    this.sourceRoots = (this.sourceRoots + newSources).distinctBy { it.url.url }
    this.excludedUrls = (this.excludedUrls + newExcludes).distinctBy { it.url.url }
  }
}

/**
 * Make a source root for the sync.
 *
 * The root holds no [JavaSourceRootPropertiesEntity]. Python has no package prefix and no generated flag, so the
 * default properties are correct. `ModifiableContentEntryBridge` reads a missing child as the default properties
 * (IJPL-254041), so the bridge finds this root when the user marks the same directory.
 */
internal fun pyProjectSourceRoot(url: VirtualFileUrl, entitySource: EntitySource): SourceRootEntityBuilder =
  SourceRootEntity(url, JAVA_SOURCE_ROOT_TYPE, entitySource)

/**
 * Copy [sourceRoot] for another content root, with [entitySource].
 *
 * A child entity cannot change its parent, so a root that moves needs a copy. The copy keeps the root type and the java
 * source properties. A resource root and a custom properties root lose their properties, as they do in the old code.
 */
private fun copyOfSourceRoot(sourceRoot: SourceRootEntity, entitySource: EntitySource): SourceRootEntityBuilder =
  SourceRootEntity(sourceRoot.url, sourceRoot.rootTypeId, entitySource) {
    javaSourceRoots = sourceRoot.javaSourceRoots.map { JavaSourceRootPropertiesEntity(it.generated, it.packagePrefix, entitySource) }
  }

/**
 * Copy [excludeUrl] for another content root, with [entitySource].
 *
 * `ExcludeUrlEntity` is flat (no reparentable children) so only `url` is carried over; the shape
 * mirrors [copyOfSourceRoot] so [RelocationBuckets] can pass both as a `::ref`.
 */
private fun copyOfExcludeUrl(excludeUrl: ExcludeUrlEntity, entitySource: EntitySource): ExcludeUrlEntityBuilder =
  ExcludeUrlEntity(excludeUrl.url, entitySource)

/**
 * Per-target accumulators for sources + excludes relocated by the cleanup paths.
 * `SourceRootEntity` has a non-reparentable child (`JavaSourceRootPropertiesEntity`), so needs
 * `copyOfSourceRoot`. `ExcludeUrlEntity` is flat.
 */
private class RelocationBuckets {
  val sources: Bucket<SourceRootEntity, SourceRootEntityBuilder> =
    Bucket(ContentRootEntity::sourceRoots, ::copyOfSourceRoot)
  val excludes: Bucket<ExcludeUrlEntity, ExcludeUrlEntityBuilder> =
    Bucket(ContentRootEntity::excludedUrls, ::copyOfExcludeUrl)

  class Bucket<E, B>(
    private val rootsOf: (ContentRootEntity) -> List<E>,
    private val copy: (E, EntitySource) -> B,
  ) {
    val byTarget: MutableMap<ContentRootEntity, MutableList<B>> = mutableMapOf()

    /** Group each root under target chosen by [pickTarget] (null → skip). */
    fun collect(cr: ContentRootEntity, pickTarget: (E) -> ContentRootEntity?) {
      for (root in rootsOf(cr)) {
        val target = pickTarget(root) ?: continue
        byTarget.getOrPut(target) { mutableListOf() }.add(copy(root, target.entitySource))
      }
    }
  }
}

/**
 * Content roots indexed by path, for a repeated [deepestContaining] query.
 */
private class ContentRootIndex(contentRoots: List<ContentRootEntity>) {
  private val byPath = HashMap<Path, ContentRootEntity>(contentRoots.size)

  init {
    // The first entry wins for a repeated path, as the `maxByOrNull` of the previous scan also did.
    // Two content roots with one path carry one url, hence one url length.
    for (contentRoot in contentRoots) {
      byPath.putIfAbsent(contentRoot.url.toPath(), contentRoot)
    }
  }

  /** The content root that contains [path] and lies deepest. */
  fun deepestContaining(path: Path): ContentRootEntity? = findInnermost(path, byPath)
}

private suspend fun generatePyProjectTomlEntries(
  fsInfo: FSWalkInfoWithToml,
  existingPythonNames: Map<Path, String>,
  allModuleNames: Set<String>,
): Set<PyProjectTomlBasedEntryImpl> = withContext(Dispatchers.Default) {
  val pyProjectManagers = PyProjectManager.EP.extensionList
  val rawEntries = parseRawEntries(fsInfo, pyProjectManagers)
  val entries = assignNames(rawEntries, existingPythonNames, allModuleNames)
  resolveDependencies(entries, pyProjectManagers)
  return@withContext entries.toSet()
}

private data class RawEntry(
  val tomlFile: Path,
  val root: Directory,
  val naturalName: String,
  val participatedTools: MutableSet<ToolId>,
  val toml: PyProjectToml,
  val sourceRoots: Set<Directory>,
  val relationsWithTools: MutableSet<PyProjectTomlToolRelation>,
)

/** Parse pyproject.toml files into raw entries with natural names (no dedup). */
private suspend fun parseRawEntries(fsInfo: FSWalkInfoWithToml, pyProjectManagers: List<PyProjectManager>): List<RawEntry> {
  val rawEntries = ArrayList<RawEntry>()
  for ((tomlFile, toml) in fsInfo.tomlFiles.entries.sortedBy { it.key }) {
    val participatedManagers = mutableSetOf<ToolId>()
    val root = tomlFile.parent
    val sourceRootsAndTools = pyProjectManagers.flatMap { tool -> tool.getSrcRoots(toml.toml, root).map { Pair(tool, it) } }.toSet()
    // `resolveSrcRoots` normalizes the path, the same way it does for a directory a build backend declares.
    // `toVirtualFileUrl` only makes a path absolute, so a path that is not normal gives a second url for one directory.
    val sourceRoots = sourceRootsAndTools.map { it.second }.toSet() + resolveSrcRoots(root, listOf("src"))
    participatedManagers.addAll(sourceRootsAndTools.map { it.first.toolId })
    if (participatedManagers.isEmpty()) {
      for (tool in pyProjectManagers) {
        if (toml.toml.contains("tool.${tool.toolId.id}")) {
          participatedManagers.add(tool.toolId)
        }
      }
    }
    if (participatedManagers.isEmpty()) {
      // PY-91089: safeGet instead of getString, which throws when `build-system.build-backend` is not a string.
      toml.toml.safeGet<String>("build-system.build-backend", unquotedDottedKey = true).successOrNull?.let { buildBackend ->
        pyProjectManagers.firstOrNull { it.toolId.id in buildBackend }?.let { buildTool ->
          participatedManagers.add(buildTool.toolId)
        }
      }
    }

    val relationsWithTools: MutableSet<PyProjectTomlToolRelation> = participatedManagers.mapTo(mutableSetOf()) {
      PyProjectTomlToolRelation.SimpleRelation(it)
    }
    rawEntries.add(RawEntry(tomlFile, root, toml.project.name, participatedManagers, toml, sourceRoots, relationsWithTools))
  }
  return rawEntries
}

/**
 * Assign final module names to raw entries.
 *
 * All current module names (Python + non-Python, including orphans) are reserved to prevent
 * renames from targeting names that currently exist — this avoids the VFS cascade where
 * bridge renames .iml → FileReferenceInWorkspaceEntityUpdater → SymbolicIdAlreadyExistsException.
 *
 * - Entries whose existing module name matches (clean name or @N variant with contested base) → keep it.
 * - Entries with a unique natural name not in reserved set → use it (enables renames to fresh names).
 * - Everything else (duplicates, clashes) → generate @N suffix.
 */
private fun assignNames(
  rawEntries: List<RawEntry>,
  existingPythonNames: Map<Path, String>,
  allModuleNames: Set<String>,
): List<PyProjectTomlBasedEntryImpl> {
  val usedNames = allModuleNames.toMutableSet()

  val naturalNameCounts = rawEntries.groupingBy { it.naturalName }.eachCount()

  val entries = ArrayList<PyProjectTomlBasedEntryImpl>()

  // First pass: preserve existing names for modules whose name already matches their natural name.
  // For @N suffixed names, only preserve if the clean name is still contested (duplicated or taken).
  val needsAssignment = ArrayList<RawEntry>()
  for (rawEntry in rawEntries) {
    val existingName = existingPythonNames[rawEntry.root]
    val isCleanMatch = existingName == rawEntry.naturalName
    val isSuffixMatch = existingName != null && existingName.startsWith("${rawEntry.naturalName}@")
    val cleanNameContested = (naturalNameCounts[rawEntry.naturalName] ?: 0) > 1 || rawEntry.naturalName in usedNames
    if (isCleanMatch || (isSuffixMatch && cleanNameContested)) {
      entries.add(PyProjectTomlBasedEntryImpl(
        rawEntry.tomlFile, rawEntry.relationsWithTools, rawEntry.toml,
        ProjectName(existingName), rawEntry.root, mutableSetOf(), rawEntry.sourceRoots,
      ))
    }
    else {
      needsAssignment.add(rawEntry)
    }
  }

  // Second pass: assign names for remaining entries (new modules, or renamed modules).
  for (rawEntry in needsAssignment) {
    val finalName = nextUnusedModuleName(rawEntry.naturalName, usedNames)
    usedNames.add(finalName)
    entries += PyProjectTomlBasedEntryImpl(
      tomlFile = rawEntry.tomlFile,
      relationsWithTools = rawEntry.relationsWithTools,
      pyProjectToml = rawEntry.toml,
      name = ProjectName(finalName),
      root = rawEntry.root,
      dependencies = mutableSetOf(),
      sourceRoots = rawEntry.sourceRoots,
    )
  }

  return entries
}

/**
 * [naturalName] if no module is named so, or the first free `naturalName@N` variant otherwise.
 *
 * `@N` is the suffix convention for module names: [matchEntriesToModules] relies on it to get the base name back.
 */
private fun nextUnusedModuleName(naturalName: String, usedNames: Set<String>): String =
  if (naturalName !in usedNames) {
    naturalName
  }
  else {
    generateSequence(1) { it + 1 }.map { "$naturalName@$it" }.first { it !in usedNames }
  }

/** Resolve inter-module dependencies and workspace membership from tools. */
private suspend fun resolveDependencies(entries: List<PyProjectTomlBasedEntryImpl>, pyProjectManagers: List<PyProjectManager>) {
  val entriesByName = entries.associateBy { it.name }
  val namesByDir = entries.associate { Pair(it.root, it.name) }
  val allNames = entriesByName.keys
  var dependencies = getDependenciesFromToml(entriesByName, namesByDir, pyProjectManagers.flatMap { it.getTomlDependencySpecifications() })
  for (pyProjectManager in pyProjectManagers) {
    val toolSpecificInfo = pyProjectManager.getProjectStructure(entriesByName, namesByDir)
    if (toolSpecificInfo != null) {
      dependencies += toolSpecificInfo.dependencies
      for (entityName in toolSpecificInfo.dependencies.map.keys) {
        val entity = entriesByName[entityName] ?: error("returned broken name $entityName")
        entity.relationsWithTools.add(PyProjectTomlToolRelation.SimpleRelation(pyProjectManager.toolId))
      }
    }
    val workspaceMembers = toolSpecificInfo?.membersToWorkspace ?: emptyMap()

    for ((member, workspace) in workspaceMembers) {
      entriesByName[member]!!.relationsWithTools.add(PyProjectTomlToolRelation.WorkspaceMember(pyProjectManager.toolId, workspace))
      entriesByName[workspace]!!.relationsWithTools.add(PyProjectTomlToolRelation.SimpleRelation(pyProjectManager.toolId))
    }
  }
  for ((name, deps) in dependencies.map) {
    val orphanNames = deps - allNames
    assert(orphanNames.isEmpty()) { "wrong project names ${orphanNames.joinToString(", ")}" }
    val entity = entriesByName[name] ?: error("returned broken name $name")
    entity.dependencies.addAll(deps)
  }
}

// For the time being mark them as java-sources to indicate that in the Project tool window
// Any other type isn't blue
private val JAVA_SOURCE_ROOT_TYPE: SourceRootTypeId = SourceRootTypeId("java-source")

internal class PyProjectTomlBasedEntryImpl(
  val tomlFile: Path,
  val relationsWithTools: MutableSet<PyProjectTomlToolRelation>,
  override val pyProjectToml: PyProjectToml,
  val name: ProjectName,
  override val root: Directory,
  val dependencies: MutableSet<ProjectName>,
  val sourceRoots: Set<Directory>,
) : PyProjectTomlProject {
  override fun equals(other: Any?): Boolean = other is PyProjectTomlBasedEntryImpl && tomlFile == other.tomlFile
  override fun hashCode(): Int = tomlFile.hashCode()
}


/**
 * What does [toolId] have to do with a certain project?
 */
internal sealed interface PyProjectTomlToolRelation {
  val toolId: ToolId

  /**
   * There is something tool-specific in `pyproject.toml`
   */
  data class SimpleRelation(override val toolId: ToolId) : PyProjectTomlToolRelation

  /**
   * This module is a part of workspace, and the root is [workspace]
   */
  data class WorkspaceMember(override val toolId: ToolId, val workspace: WorkspaceName) : PyProjectTomlToolRelation
}


private val changeWorkspaceMutex = Mutex()

/** The entity names a tool by [ToolId]. Its value is the `FusId` of the tool of this manager. */
private val PyProjectManager.toolId: ToolId get() = ToolId(tool.fusId.value)

internal val EntitySource.isPythonEntity: Boolean get() = (this as? JpsImportedEntitySource)?.externalSystemId == PY_PROJECT_SYSTEM_ID.id

/**
 * Anchor for matching entries to existing modules by location.
 */
private class ModuleAnchor(moduleEntity: ModuleEntity) {
  private val dirWithToml = moduleEntity.pyProjectTomlEntity?.dirWithToml
  private val theOnlyContentRoot = moduleEntity.contentRoots.let { if (it.size == 1) it[0] else null }

  fun sameLocation(entryTomlDirUrl: VirtualFileUrl, entryRootUrl: VirtualFileUrl): Boolean =
    dirWithToml == entryTomlDirUrl || theOnlyContentRoot?.url == entryRootUrl
}

/**
 * Creates [EntitySource] for `pyproject.toml`-based module
 */
// Warning: this entity must be unique for each model, it can't be reused
private fun createEntitySourceForPyProjectToml(project: Project): EntitySource {
  val externalSource = ExternalProjectSystemRegistry.getInstance().getSourceById(PY_PROJECT_SYSTEM_ID.id)
  return createEntitySourceImpl(project, externalSource)
}


/**
 * Creates [EntitySource] for [externalSource], pass `null` for simple `.iml` file
 */
// Warning: this entity must be unique for each model, it can't be reused
internal fun createEntitySourceImpl(project: Project, externalSource: ProjectModelExternalSource?): EntitySource {
  val ideaDir = project.stateStore.directoryStorePath!!.toVirtualFileUrl(project.workspaceModel.getVirtualFileUrlManager())
  return LegacyBridgeJpsEntitySourceFactory.getInstance(project).createEntitySourceForModule(ideaDir, externalSource)
}

/**
 * Root directory ([com.intellij.openapi.components.impl.stores.IProjectStore.projectBasePath]) is usually a root of the root module
 * (or of the only one module). When user moves `pyproject.toml` to a different subdirectory, the root directory must be converted
 * to a regular module: if we simply dropped it, we wouldn't be able to launch any code from it.
 *
 * Hence: look for a root module in [storage], then call [applyChanges], and if after them we have no root module (but had before),
 * recreate it as a plain (non-`pyproject.toml`-based) module.
 *
 * The recreated module takes no name that [applyChanges] freed, for the same reason as in [assignNames] (PY-94839).
 */
private fun preserveRootModule(
  project: Project,
  storage: MutableEntityStorage,
  applyChanges: () -> Unit,
) {
  val root = project.stateStore.projectBasePath
  fun hasRootModule(): Boolean = storage.entities<ModuleEntity>().any { m -> m.contentRoots.any { it.url.toPath() == root } }
  val rootModuleExistedBeforeChanged = hasRootModule()
  val namesBeforeChanges = storage.entities<ModuleEntity>().map { it.name }.toSet()
  applyChanges()
  if (rootModuleExistedBeforeChanged && !hasRootModule()) {
    val virtualFileUrlManager = project.workspaceModel.getVirtualFileUrlManager()
    val rootUrl = root.toVirtualFileUrl(virtualFileUrlManager)
    val entitySource = createEntitySourceImpl(project, null)
    val moduleName = nextUnusedModuleName(
      naturalName = root.fileName?.toString() ?: project.name,
      usedNames = namesBeforeChanges + storage.entities<ModuleEntity>().map { it.name },
    )
    storage.addEntity(ModuleEntity(moduleName, emptyList(), entitySource) {
      contentRoots = listOf(ContentRootEntity(rootUrl, emptyList(), entitySource))
    })
    logger.debug { "Root module recreated with $root" }
  }
}