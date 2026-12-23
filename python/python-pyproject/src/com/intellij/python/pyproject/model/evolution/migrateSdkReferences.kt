// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.evolution

import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsFileDependentEntitySource
import com.intellij.platform.workspace.jps.JpsFileEntitySource
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.ProjectSettingsEntity
import com.intellij.platform.workspace.jps.entities.SdkDependency
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.jps.entities.modifyProjectSettingsEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.python.pyproject.model.internal.pyProject.baseDirOfRoots
import com.intellij.python.sdk.backend.PY_INTERPRETER_MISSING_LIBRARY_NAME
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.hasPyInterpreterEntry
import com.intellij.python.sdk.backend.interpreterOwnerProjectDir
import com.intellij.python.sdk.backend.isInterpreterMigrationCleanupEnabled
import com.intellij.python.sdk.backend.setMissingPyInterpreterDependency
import com.intellij.python.sdk.backend.setPyInterpreterDependency
import com.jetbrains.python.PyNames
import com.jetbrains.python.sdk.internal.PYTHON_FACET_ID
import com.jetbrains.python.sdk.legacy.importAssociatedTableSdks
import com.jetbrains.python.sdk.legacy.importTableSdk
import com.jetbrains.python.sdk.legacy.transferredPathsOfTableSdk
import java.nio.file.Path

private val logger = fileLogger()

/**
 * Gives each module of [project] that names a Python SDK, see [ownSdkReferenceOf], an interpreter library entry, see
 * [PyInterpreterLibraryName]. An older build and the facet of a module of another type store such a reference: the
 * Python SDK of a module, and the SDK name of a Python facet. The entry then names the interpreter, so a module of
 * another type, such as a Java module with its own Python SDK, is a Python project.
 *
 * An older build also stores a Python project SDK, which a module inherits. A module does not inherit its interpreter in
 * this flow, so a module that inherits the project SDK gets the entry of that SDK.
 *
 * Call it only after the synchronization with the JPS model, so the SDK table is complete. A module that has an entry is
 * migrated, and the pass skips it. A module without one gets the entry of the SDK, which the registry imports from the
 * SDK table into its store, owned by the PyProject of the module, see [importTableSdk]. When the table has no such SDK,
 * the module gets the entry of a missing interpreter, see [PY_INTERPRETER_MISSING_LIBRARY_NAME], so no later pass tries
 * the reference again. An SDK whose environment is gone gives an entry, and its interpreter appears when the environment
 * comes back.
 *
 * An older build also listed the other SDKs associated with the project, so the migration of a module imports those of
 * its directory too, see [importAssociatedTableSdks]. A migrated module is skipped, so each directory imports them once:
 * an interpreter that the user removes later does not come back from the table. These imports are the only reads of the
 * table.
 *
 * The references stay, see [isInterpreterMigrationCleanupEnabled]: the `.iml` keeps what an older build reads, so one
 * `.iml` serves both builds during an upgrade (PY-95160). This flow ignores them, see `isIgnoredInterpreterEntry`: the
 * platform still indexes the roots of a Python SDK that a module keeps, and the Python searches leave out the files that
 * only such an SDK brings. With the cleanup on, the references go: the Python SDK of each
 * module, the Python project SDK, the source roots that the older build transferred from the SDK, and the Python facet
 * of each module with a content root, see [hasLegacyPythonFacet]. The Python module type stays: it still makes a module
 * a Python project, see [com.intellij.python.pyproject.model.internal.pyProject.baseDirOf].
 *
 * [PySdkReferenceMigration] calls this function on each change of the modules, so a module that an older build gives an
 * SDK later is migrated too.
 */
internal suspend fun migrateSdkReferences(project: Project) {
  val projectDir = project.interpreterOwnerProjectDir ?: return
  val cleanup = isInterpreterMigrationCleanupEnabled()
  val storage = project.workspaceModel.currentSnapshot
  val projectSdkName = pythonProjectSdkNameOf(storage)
  val references = storage.entities<ModuleEntity>().mapNotNull { module ->
    val sdkName = ownSdkReferenceOf(module) ?: projectSdkName?.takeIf { inheritsProjectSdk(module) }
    sdkName?.let { module to it }
  }.toList()
  val unmigrated = references.filter { (module, _) -> !module.dependencies.hasPyInterpreterEntry }
  val cleanupNeeded = cleanup &&
                      (references.isNotEmpty() || projectSdkName != null || storage.entities<ModuleEntity>().any { it.hasLegacyPythonFacet() })
  if (unmigrated.isEmpty() && !cleanupNeeded) return

  val registry = PythonInterpreterRegistry.getInstance(project)
  val migrations = unmigrated.map { (module, sdkName) -> MigratedModule(module.symbolicId, sdkName, entryOf(module, sdkName, projectDir, registry)) }
  logger.info("Give ${migrations.size} modules the entries of their Python SDK references, cleanup $cleanup: $migrations")
  val lost = migrations.filter { it.entry == null }
  if (lost.isNotEmpty()) {
    logger.warn("The SDK table has no Python SDK for ${lost.size} modules, so they get the entry of a missing interpreter: $lost")
  }
  if (unmigrated.isNotEmpty()) {
    val ownerDirs = unmigrated.mapNotNullTo(HashSet()) { (module, _) -> baseDirOfRoots(module) }
    val imported = registry.importAssociatedTableSdks(ownerDirs)
    logger.info("Import the Python SDKs of the SDK table associated with $ownerDirs: $imported")
  }
  val transferredUrls = if (cleanup) references.associate { (module, sdkName) -> module.symbolicId to registry.transferredPathsOfTableSdk(sdkName) } else emptyMap()

  project.workspaceModel.update("Give the modules the interpreter library entries of their Python SDK references") { mutable ->
    for (migration in migrations) {
      val module = mutable.resolve(migration.moduleId) ?: continue
      mutable.modifyModuleEntity(module) {
        // Another writer can have given the module an entry since the read, and that entry wins.
        if (dependencies.hasPyInterpreterEntry) return@modifyModuleEntity
        if (migration.entry != null) dependencies.setPyInterpreterDependency(migration.entry) else dependencies.setMissingPyInterpreterDependency()
      }
    }
    if (cleanup) removeReferences(mutable, transferredUrls)
  }
}

/**
 * Removes the references of an older build that [migrateSdkReferences] keeps without the cleanup: the Python SDK of each
 * module in [transferredUrls], the source roots that the legacy flow transferred to it from the SDK, the Python facet of
 * each module with a content root, and the Python project SDK.
 */
private fun removeReferences(mutable: MutableEntityStorage, transferredUrls: Map<ModuleId, Set<String>>) {
  for ((moduleId, urls) in transferredUrls) {
    val module = mutable.resolve(moduleId) ?: continue
    mutable.modifyModuleEntity(module) {
      dependencies.removeAll { it is SdkDependency && it.sdk.type == PyNames.PYTHON_SDK_ID_NAME }
    }
    // The legacy flow wrote the in-project paths of the SDK to the `.iml` as source roots. This flow derives them, see
    // PyInterpreterLibrarySync, so the stored ones go.
    val transferred = module.contentRoots.flatMap { it.sourceRoots }
      .filter { it.url.url in urls && it.entitySource != PyInterpreterLibraryEntitySource }
    transferred.forEach(mutable::removeEntity)
  }
  for (module in mutable.entities<ModuleEntity>().filter { it.hasLegacyPythonFacet() }.toList()) {
    // Another writer can have given the module a facet with an SDK since the read. That facet waits for the next pass.
    val facets = module.facets.filter { it.isPythonFacet() }
      .filter { it.facetSdkName() == null || module.symbolicId in transferredUrls || module.dependencies.hasPyInterpreterEntry }
    facets.forEach(mutable::removeEntity)
  }
  // Another writer can have changed the project SDK since the read.
  val settings = mutable.entities<ProjectSettingsEntity>().firstOrNull()
  if (settings != null && pythonProjectSdkNameOf(mutable) != null) {
    mutable.modifyProjectSettingsEntity(settings) { projectSdk = null }
  }
}

/** The name of the project SDK in [storage] when it is a Python SDK, or `null`. */
private fun pythonProjectSdkNameOf(storage: EntityStorage): String? =
  storage.entities<ProjectSettingsEntity>().firstOrNull()?.projectSdk?.takeIf { it.type == PyNames.PYTHON_SDK_ID_NAME }?.name

/**
 * Whether [module] has a content root and inherits the project SDK. The module needs no other sign of a Python project:
 * a Python project SDK that it inherits is its interpreter, and the entry of that SDK makes it a Python project.
 */
private fun inheritsProjectSdk(module: ModuleEntity): Boolean =
  module.dependencies.any { it is InheritedSdkDependency } && baseDirOfRoots(module) != null

/**
 * The entry of the SDK named [sdkName] for [module], or `null` when the SDK table has no such Python SDK. The store of
 * the registry holds no SDK of the table, so the SDK is imported for the PyProject of the module. The module needs no
 * other sign of a Python project: the entry makes it one, see
 * [com.intellij.python.pyproject.model.internal.pyProject.baseDirOf].
 */
private fun entryOf(module: ModuleEntity, sdkName: String, projectDir: Path, registry: PythonInterpreterRegistry): PyInterpreterLibraryName? {
  val ownerDir = baseDirOfRoots(module) ?: return null
  val key = registry.importTableSdk(sdkName, ownerDir) ?: return null
  return PyInterpreterLibraryName.of(projectDir, key)
}

/**
 * A module that [migrateSdkReferences] gives the entry of the SDK named [sdkName]. [entry] is that entry, or `null` when
 * the SDK table has no such SDK, and the module gets the entry of a missing interpreter.
 */
private data class MigratedModule(
  val moduleId: ModuleId,
  val sdkName: String,
  val entry: PyInterpreterLibraryName?,
)

/** The name of the library of [interpreter] in the project at [projectDir]. */
internal fun libraryNameOf(projectDir: Path, interpreter: PythonInterpreter): PyInterpreterLibraryName =
  PyInterpreterLibraryName.of(projectDir, PythonInterpreterKey(interpreter.ownerDir, interpreter.ref))

private fun FacetEntity.isPythonFacet(): Boolean = typeId.name == PYTHON_FACET_ID

private fun FacetEntity.facetSdkName(): String? = configurationXmlTag?.let(::facetSdkName)

/**
 * Whether [this] module has a content root and a Python facet, which the migration removes. Only a module that a project
 * file stores, such as an `.iml`, has it from an older build. An importer makes its modules again on each sync, so the
 * migration leaves them as the importer writes them.
 */
private fun ModuleEntity.hasLegacyPythonFacet(): Boolean =
  isStoredInProjectFile() && contentRoots.isNotEmpty() && facets.any { it.isPythonFacet() }

private fun ModuleEntity.isStoredInProjectFile(): Boolean =
  entitySource is JpsFileEntitySource || entitySource is JpsFileDependentEntitySource

