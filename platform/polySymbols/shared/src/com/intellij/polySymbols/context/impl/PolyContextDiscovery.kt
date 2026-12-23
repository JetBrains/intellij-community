// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("TestOnlyProblems")

package com.intellij.polySymbols.context.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.Condition
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.util.SimpleModificationTracker
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES_BG
import com.intellij.openapi.vfs.VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS
import com.intellij.openapi.vfs.findFile
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.PolyContextChangeListener
import com.intellij.polySymbols.context.PolyContextKindRules
import com.intellij.polySymbols.context.PolyContextKindRules.EnablementRules
import com.intellij.polySymbols.context.PolyContextPackage
import com.intellij.polySymbols.context.PolyContextPackageManager
import com.intellij.polySymbols.context.PolyContextPackageManager.FoundPackage
import com.intellij.polySymbols.context.PolyContextPackageManagerId
import com.intellij.polySymbols.context.PolyContextPackageVersion
import com.intellij.polySymbols.context.PolyContextRulesProvider
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider.Companion.mergeProximity
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider.SourceKind
import com.intellij.polySymbols.framework.PolySymbolFramework
import com.intellij.polySymbols.query.PolySymbolQueryExecutorFactory
import com.intellij.polySymbols.query.impl.PolySymbolQueryExecutorFactoryImpl
import com.intellij.polySymbols.utils.findOriginalFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.util.PathUtil
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.Java11Shim
import com.intellij.util.lazyUnsafe
import java.util.concurrent.ConcurrentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

private val POLY_SYMBOLS_CONTEXT_EP get() = PolyContext.POLY_SYMBOLS_CONTEXT_EP as PolyContextProviderExtensionCollector
private val CONTEXT_RELOAD_MARKER_KEY = Key<Any>("polyContext.reloadMarker")
private val reloadMonitor = Any()
private val LOG = Logger.getInstance(PolyContext::class.java)

@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
internal fun findPolyContext(kind: PolyContextKind, location: PsiElement): PolyContextName? =
  forPsiLocation(location) {
    findPolyContext(kind, it)
  }

@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
internal fun findPolyContext(kind: PolyContextKind, location: VirtualFile, project: Project): PolyContextName? =
  forVfsLocation(project, location) {
    findPolyContext(kind, it)
  }

/**
 * Runs [computation] with read access. It takes a blocking read action on the EDT, and a cancellable read action on
 * another thread, so a pending write action does not wait for the computation of a context.
 */
internal fun <T> computeWithReadAccess(computation: () -> T): T {
  val application = ApplicationManager.getApplication()
  return when {
    application.isReadAccessAllowed -> computation()
    application.isDispatchThread -> runReadActionBlocking(computation)
    else -> ReadAction.computeCancellableUnsafe<T, Throwable>(computation)
  }
}

@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
internal fun buildPolyContext(location: PsiElement): PolyContext =
  buildPolyContextMap(location)
    ?.let { PolyContext.create(it) }
  ?: PolyContext.empty()

@RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
internal fun buildPolyContextMap(location: PsiElement): Map<PolyContextKind, PolyContextName>? =
  forPsiLocation(location) { locationInfo ->
    (allKinds(locationInfo.rulesConfigInDir, locationInfo.fileConfigInDir) + locationInfo.syncedContext?.keys.orEmpty())
      .asSequence()
      .mapNotNull { kind -> findPolyContext(kind, locationInfo)?.let { Pair(kind, it) } }
      .toMap()
  }

@RequiresReadLock
internal fun <V : PolyContextPackageVersion> findPackageVersion(pkg: PolyContextPackage<V>, location: PsiElement): V? =
  forPsiLocation(location) {
    findPackageVersion(pkg, it)
  }

internal fun <V : PolyContextPackageVersion> findPackageVersion(pkg: PolyContextPackage<V>, location: VirtualFile, project: Project): V? =
  forVfsLocation(project, location) {
    findPackageVersion(pkg, it)
  }

/**
 * Gives the versions of all registered packages at [location], by the key of each package.
 * The backend sends them to the split-mode frontend.
 */
@RequiresReadLock
internal fun buildSyncedPackageVersions(location: PsiElement): Map<String, SyncedPackageVersion>? =
  forPsiLocation(location) { locationInfo ->
    if (locationInfo.dir == null) return@forPsiLocation emptyMap()
    PolyContextPackageRegistry.getInstance(locationInfo.project).getAll()
      .mapNotNull { registration ->
        withPackageChangeCheck(registration, PolyContextPackageManager.find(registration.packageManager)?.id, locationInfo)
          ?.let { Pair(registration.key, it.toSyncedPackageVersion()) }
      }
      .toMap()
  }

/**
 * Stores the data that the backend sent for [file]. Only the split-mode frontend gets the data from the backend.
 * The stored context comes after the context providers and replaces the local discovery for [file].
 * The stored package versions replace the local discovery for [file].
 */
internal fun setSyncedPolyContext(project: Project, file: VirtualFile, data: PolyContextSyncedData) {
  project.contextInfo.setSyncedData(file, data)
}

internal fun getSyncedPolyContext(project: Project, file: VirtualFile): PolyContextSyncedData? =
  project.contextInfo.getSyncedData(file)

/**
 * Gives the names of the context rules, the possible names of the context providers and the ids of the web frameworks.
 */
internal fun buildContextFileVocabulary(project: Project, directory: VirtualFile): PolyContextFileVocabulary {
  val rulesConfig = project.contextInfo.getContextRulesConfigInDir(directory)
  val names = (rulesConfig.kinds + POLY_SYMBOLS_CONTEXT_EP.allKinds()).sorted().associateWith { kind ->
    val result = sortedSetOf<PolyContextName>()
    rulesConfig.rules[kind]?.let {
      result.addAll(it.enable.keys)
      result.addAll(it.disable.keys)
    }
    POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind).flatMapTo(result) { it.getPossibleContextNames() }
    if (kind == PolySymbolFramework.KIND_FRAMEWORK) {
      PolySymbolFramework.allAsSequence.mapTo(result) { it.id }
    }
    result
  }
  val packageRegistry = PolyContextPackageRegistry.getInstance(project)
  return PolyContextFileVocabulary(
    names,
    packageRegistry.getAll().mapTo(sortedSetOf()) { it.key },
    rulesConfig.dependencies + packageRegistry.modificationTracker,
  )
}

private fun findPolyContext(kind: PolyContextKind, locationInfo: LocationInfo): PolyContextName? {
  locationInfo.psiFile
    ?.let { findEnabledFromProviders(kind, it) ?: locationInfo.rulesConfigInDir.findByPsiFile(kind, it) }
    ?.let { return it }
  locationInfo.anyFile
    ?.let {
      findEnabledFromProviders(kind, it, it == locationInfo.file, locationInfo.project)
      ?: locationInfo.rulesConfigInDir.findByVirtualFile(kind, it)
    }
    ?.let { return it }
  locationInfo.syncedContext
    ?.let { return it[kind] }
  return withContextChangeCheck(kind, locationInfo)
}

private fun <V : PolyContextPackageVersion> findPackageVersion(pkg: PolyContextPackage<V>, locationInfo: LocationInfo): V? {
  // The backend checked the registration. A package that only the backend registers still has its version here.
  locationInfo.synced?.let { synced ->
    return synced.packages[PolyContextPackageRegistry.packageKey(pkg.manager.id, pkg.name)]
      ?.let { pkg.manager.createVersion(it.rawVersion, it.isInstalled, it.isDirectDependency) }
  }
  val registration = PolyContextPackageRegistry.getInstance(locationInfo.project).find(pkg.manager.id, pkg.name)
  if (registration == null) {
    LOG.error("PolyContext package $pkg is not registered. " +
              "Register it with the com.intellij.polySymbols.contextPackage extension point, or with PolyContextPackage.register().")
    return null
  }
  if (locationInfo.dir == null) return null
  val version = withPackageChangeCheck(registration, pkg.manager, locationInfo)
                ?: return null
  if (!pkg.manager.versionClass.isInstance(version)) {
    LOG.error("Package manager ${pkg.manager.id} gave a version of ${version.javaClass.name} for $pkg, " +
              "but its id declares ${pkg.manager.versionClass.name}.")
    return null
  }
  return pkg.manager.versionClass.cast(version)
}

/**
 * Finds the version of the package of [registration]. [managerId] builds the version of a `.jb-context` override.
 * Without [managerId], an override gives an [OverriddenPackageVersion].
 */
private fun findPackageVersionInDirOrFile(
  registration: PolyContextPackageRegistry.Registration,
  managerId: PolyContextPackageManagerId<*>?,
  locationInfo: LocationInfo,
): PolyContextPackageVersion? {
  val dir = locationInfo.dir ?: return null
  // File config overrides any automatic detection
  locationInfo.fileConfigInDir
    ?.findByFileName(registration.key, locationInfo.file?.name)
    ?.let {
      return when {
        it == PolyContext.VALUE_NONE -> null
        managerId != null -> managerId.createVersion(it, true, true)
        else -> OverriddenPackageVersion(it)
      }
    }
  return locationInfo.contextInfo.getPackages(dir, registration.packageManager)[registration.name]?.version
}

private data class OverriddenPackageVersion(override val rawVersion: String) : PolyContextPackageVersion {
  override val isInstalled: Boolean get() = true
  override val isDirectDependency: Boolean get() = true
}

private fun findPackages(project: Project, dir: VirtualFile, managerId: String): CachedValueProvider.Result<Map<String, FoundPackage<*>>> {
  val registry = PolyContextPackageRegistry.getInstance(project)
  val manager = PolyContextPackageManager.find(managerId)
  val names = registry.getPackageNames(managerId)
  if (manager == null || names.isEmpty()) {
    return CachedValueProvider.Result.create(emptyMap(), registry.modificationTracker)
  }
  val result = manager.findPackages(project, dir, names)
  return CachedValueProvider.Result.create(result.packages, result.modificationTrackers + registry.modificationTracker)
}

private fun <T> forPsiLocation(location: PsiElement, action: (LocationInfo) -> T): T? {
  ThreadingAssertions.assertReadAccess()
  if (!location.isValid) return null
  val project = location.project
  val psiFile = location.takeIf { it !is PsiDirectory }
    ?.let { InjectedLanguageManager.getInstance(project).getTopLevelFile(it) }

  return forVfsLocation(
    project,
    if (location is PsiDirectory)
      location.virtualFile
    else
      location.containingFile?.originalFile?.viewProvider?.virtualFile ?: return null,
    psiFile, action
  )
}

private fun <T> forVfsLocation(
  project: Project,
  location: VirtualFile,
  psiFile: PsiFile? = null,
  action: (LocationInfo) -> T,
): T? {
  ProgressManager.checkCanceled()
  if (project.isDisposed) return null
  val originalFile = findOriginalFile(location)
  val synced = originalFile?.let { project.contextInfo.getSyncedData(it) }
  val virtualFile = originalFile?.takeIf { it.isInLocalFileSystem || it.fileSystem.getNioPath(it) != null }
  // A file in memory without an original file is still a file for the providers.
  val anyFile = (originalFile ?: location).takeIf { !it.isDirectory }

  val dir =
    when {
      virtualFile == null -> @Suppress("DEPRECATION") project.baseDir
      virtualFile.isDirectory -> virtualFile
      else -> virtualFile.parent?.takeIf { it.isValid }
    }
  if (dir == null && synced == null && anyFile == null) return null

  return action(LocationInfo(project, dir, psiFile, virtualFile?.takeIf { !it.isDirectory }, anyFile, synced))
}

private class LocationInfo(
  val project: Project,
  val dir: VirtualFile?,
  val psiFile: PsiFile?,
  /** The file in the local file system, or `null`. */
  val file: VirtualFile?,
  /** The file in any file system, or `null` for a directory. */
  val anyFile: VirtualFile?,
  val synced: PolyContextSyncedData?,
) {
  val syncedContext: Map<PolyContextKind, PolyContextName>? get() = synced?.context
  val contextInfo: PolyContextDiscoveryInfo = project.contextInfo
  val rulesConfigInDir: ContextRulesConfigInDir by lazyUnsafe { contextInfo.getContextRulesConfigInDir(dir) }
  val fileConfigInDir: ContextFileConfigInDir? by lazyUnsafe { dir?.let { contextInfo.getContextFileConfigInDir(it) } }
}

private fun allKinds(rulesConfigInDir: ContextRulesConfigInDir, fileConfigInDir: ContextFileConfigInDir?): Set<String> =
  rulesConfigInDir.kinds + (fileConfigInDir?.kinds ?: emptySet()) + POLY_SYMBOLS_CONTEXT_EP.allKinds()

private fun findContextInDirOrFileCached(kind: PolyContextKind, locationInfo: LocationInfo): PolyContextName? {
  val project = locationInfo.project
  val contextInfo = locationInfo.contextInfo
  val file = locationInfo.file
  val anyFile = locationInfo.anyFile
  val rulesConfigInDir = locationInfo.rulesConfigInDir

  assert(file == null || !file.isDirectory) { "\'${file?.path}\' is not a file." }
  // File config overrides any automatic detection
  locationInfo.fileConfigInDir
    ?.findByFileName(kind, file?.name)
    ?.let { return if (it == PolyContext.VALUE_NONE) null else it }

  val polySymbolsContextKindDisableRules = rulesConfigInDir.rules[kind]?.disable
  anyFile
    ?.let { rulesConfigInDir.findByFileName(kind, it) }
    ?.takeIf { !isForbidden(kind, it, anyFile, anyFile == file, project, polySymbolsContextKindDisableRules?.get(it)) }
    ?.let { return it }

  val dir = locationInfo.dir ?: return null
  val proximityPerContextFromRulesConfig = rulesConfigInDir.getProximityPerContext(kind)
  val proximityPerContextFromExtensions = contextInfo.getProximityFromExtensions(dir, kind)

  return proximityPerContextFromRulesConfig.keys
    .asSequence().plus(proximityPerContextFromExtensions.keys)
    .distinct()
    .map {
      val a = proximityPerContextFromRulesConfig[it]
      val b = proximityPerContextFromExtensions[it]?.toDouble()
      Pair(it, if (a != null && b != null) a.coerceAtMost(b) else a ?: b)
    }
    .filter {
      anyFile == null
      || !isForbidden(kind, it.first, anyFile, anyFile == file, project, polySymbolsContextKindDisableRules?.get(it.first))
    }
    .minByOrNull { it.second!! }
    ?.first
    ?.takeIf { anyFile == null || !isAnyForbidden(kind, anyFile, project) }
}

private fun calcProximityPerContextFromRules(
  project: Project,
  directory: VirtualFile,
  enableWhen: Map<PolyContextKind, Map<PolyContextName, List<EnablementRules>>>,
)
  : Pair<Map<PolyContextKind, Map<PolyContextName, Double>>, Set<ModificationTracker>> {

  val result = mutableMapOf<PolyContextKind, MutableMap<String, Double>>()
  val modificationTrackers = mutableSetOf<ModificationTracker>()

  val sourceKindToDepsToContext = enableWhen
    .flatMap { (contextKind, map) ->
      map.entries.flatMap { (contextName, value) ->
        value.asSequence().flatMap { rule ->
          // Check enabled IDE libraries
          rule.ideLibraries.asSequence()
            .map { Pair(SourceKind.IdeLibrary, it) } +
          // Check project tool executables
          rule.projectToolExecutables.asSequence()
            .map { Pair(SourceKind.ProjectToolExecutable, it) } +
          // Check package manager dependencies
          rule.pkgManagerDependencies.asSequence()
            .flatMap { dep ->
              @Suppress("DEPRECATION")
              val pkgManagerSourceKind = SourceKind.PackageManagerDependency(dep.key)
              dep.value.asSequence().map { Pair(pkgManagerSourceKind, it) }
            }
        }.map { Triple(it.first, it.second, Pair(contextKind, contextName)) }
      }
    }
    .groupBy({ it.first }, { Pair(it.second, it.third) })
    .mapValues { perSourceKind -> perSourceKind.value.groupBy({ it.first }, { it.second }) }

  sourceKindToDepsToContext.forEach { (sourceKind, depsToContext) ->
    calculateProximity(project, directory, depsToContext.keys, sourceKind)
      .let {
        it.dependency2proximity.forEach { (lib, proximity) ->
          depsToContext[lib]?.forEach { (contextKind, contextName) ->
            result
              .getOrPut(contextKind) { mutableMapOf() }
              .merge(contextName, proximity, ::mergeProximity)
          }
        }
        modificationTrackers.addAll(it.modificationTrackers)
      }
  }

  return Pair(result.mapValues { (_, map) -> map.toMap() }, modificationTrackers)
}

/**
 * Takes the proximity of a package manager dependency from its [PolyContextPackageManager],
 * and from the deprecated [PolyContextSourceProximityProvider] extensions.
 */
private fun calculateProximity(
  project: Project,
  directory: VirtualFile,
  sourceNames: Set<String>,
  sourceKind: SourceKind,
): PolyContextSourceProximityProvider.Result {
  val fromProviders = PolyContextSourceProximityProvider.calculateProximity(project, directory, sourceNames, sourceKind)
  @Suppress("DEPRECATION")
  val manager = (sourceKind as? SourceKind.PackageManagerDependency)?.let { PolyContextPackageManager.find(it.name) }
                ?: return fromProviders
  val fromManager = manager.findPackages(project, directory, sourceNames)
  // Keep the order of the dependencies. The first context with the minimal proximity wins.
  val dependency2proximity = LinkedHashMap(fromProviders.dependency2proximity)
  fromManager.packages.forEach { (name, found) ->
    dependency2proximity.merge(name, found.proximity, ::mergeProximity)
  }
  return PolyContextSourceProximityProvider.Result.create(
    dependency2proximity, fromProviders.modificationTrackers + fromManager.modificationTrackers)
}

private fun createRulesConfig(project: Project, directory: VirtualFile?): CachedValue<ContextRulesConfigInDir> =
  CachedValuesManager.getManager(project).createCachedValue {
    val result = loadContextRulesConfiguration(project, directory)
    CachedValueProvider.Result.create(result, result.dependencies)
  }

private fun loadContextRulesConfiguration(project: Project, directory: VirtualFile?): ContextRulesConfigInDir {
  val queryExecutorFactory = PolySymbolQueryExecutorFactory.getInstance(project) as PolySymbolQueryExecutorFactoryImpl
  val (rules, tracker) = queryExecutorFactory.getContextRules(project, directory)

  val flatRules = rules.keySet().associateBy({ it }, { kind ->
    val kindRules = rules[kind]
    val enableWhen = kindRules
      .flatMap { config ->
        config.enable.entries.asSequence()
          .flatMap { (name, rules) -> rules.asSequence().map { Pair(name, it) } }
      }
      .groupBy({ it.first }, { it.second })
    val disableWhen = kindRules
      .flatMap { config ->
        config.disable.entries.asSequence()
          .flatMap { (name, rules) -> rules.asSequence().map { Pair(name, it) } }
      }
      .groupBy({ it.first }, { it.second })
    PolyContextKindRules.create(enableWhen, disableWhen)
  })

  return ContextRulesConfigInDir(project, directory, flatRules, listOf(tracker))
}

/**
 * The rules for the files in [directory], or for the files without a folder if [directory] is `null`.
 */
private class ContextRulesConfigInDir(
  val project: Project,
  val directory: VirtualFile?,
  val rules: Map<PolyContextKind, PolyContextKindRules>,
  val dependencies: List<Any>,
) {

  private val contextByFile = ConcurrentHashMap<Pair<PolyContextKind, String>, PolyContextName>()

  private val proximityCache = CachedValuesManager.getManager(project).createCachedValue {
    if (directory == null) return@createCachedValue CachedValueProvider.Result.create(emptyMap(), dependencies)
    val result = calcProximityPerContextFromRules(project, directory, rules.mapValues { it.value.enable })
    CachedValueProvider.Result.create(result.first, result.second + dependencies)
  }

  val kinds: Set<PolyContextKind> get() = rules.keys

  fun getProximityPerContext(kind: String): Map<String, Double> = proximityCache.value[kind] ?: emptyMap()

  fun findByFileName(kind: String, file: VirtualFile): PolyContextName? {
    val fileName = file.name
    return contextByFile.computeIfAbsent(Pair(kind, fileName)) {
      findByRule(kind, fileName) {
        matchFileExt(fileName, it.fileExtensions) || matchFileName(fileName, it.fileNamePatterns)
      } ?: ""
    }.takeIf { it.isNotBlank() }
  }

  fun findByPsiFile(kind: PolyContextKind, file: PsiFile): PolyContextName? {
    val location = PsiFileLocationImpl(file)
    return findByRule(kind, file.name) { rule -> rule.psiFileConditions.any { location.it() } }
  }

  fun findByVirtualFile(kind: PolyContextKind, file: VirtualFile): PolyContextName? {
    val location = VirtualFileLocationImpl(project, file)
    return findByRule(kind, file.name) { rule -> rule.virtualFileConditions.any { location.it() } }
  }

  /**
   * Gives the first name with an enablement rule that matches, if no disablement rule of the name matches [fileName].
   */
  private fun findByRule(kind: PolyContextKind, fileName: String, matches: (EnablementRules) -> Boolean): PolyContextName? {
    val rules = rules[kind] ?: return null
    return rules.enable.entries.firstOrNull { (name, enablementRules) ->
      enablementRules.any(matches)
      && rules.disable[name]?.any { matchFileExt(fileName, it.fileExtensions) || matchFileName(fileName, it.fileNamePatterns) } != true
    }?.key
  }

}

private class PsiFileLocationImpl(override val file: PsiFile) : PolyContextKindRules.PsiFileLocation

private class VirtualFileLocationImpl(
  override val project: Project,
  override val file: VirtualFile,
) : PolyContextKindRules.VirtualFileLocation

private fun loadContextFilesConfiguration(directory: VirtualFile): ContextFileConfigInDir {
  val dependencies = mutableListOf<Any>(VFS_STRUCTURE_MODIFICATIONS)
  val contexts = generateSequence(Pair(directory, 0)) { (dir, proximity) -> dir.parent?.takeIf { it.isValid }?.let { Pair(it, proximity - 1) } }
    .flatMap { (dir, proximity) ->
      dir.takeIf { it.isValid }?.let(::findContextFile)
        ?.let {
          dependencies.add(it)
          PolyContextFileData.getOrCreate(it)
        }
        ?.getContextsInDirectory(directory, proximity)
      ?: emptyList()
    }
    .sortedBy { -it.priority }
    .toList()
  return ContextFileConfigInDir(contexts, dependencies)
}

@Suppress("DEPRECATION")
private fun findContextFile(dir: VirtualFile): VirtualFile? =
  dir.findFile(PolyContext.POLY_CONTEXT_FILE)
  ?: dir.findFile(PolyContext.POLY_SYMBOLS_CONTEXT_FILE)

@Suppress("DEPRECATION")
internal fun isContextFileName(name: Any?): Boolean =
  name == PolyContext.POLY_CONTEXT_FILE || name == PolyContext.POLY_SYMBOLS_CONTEXT_FILE

private fun isContextFileEvent(event: VFileEvent): Boolean =
  isContextFileName(event.file?.name)
  || (event is VFilePropertyChangeEvent && event.isRename && isContextFileName(event.oldValue))

private class ContextFileConfigInDir(
  val contexts: List<PolyContextFileData.DirectoryContext>,
  val dependencies: List<Any>,
) {
  val kinds: Set<PolyContextKind> = setOf()

  fun findByFileName(kind: PolyContextKind, fileName: String?): PolyContextName? =
    contexts.firstNotNullOfOrNull { directoryContext ->
      directoryContext.context[kind]?.takeIf { directoryContext.matches(fileName) }
    }
}

/**
 * A provider with a deprecated name gets only a [file] in the local file system, as before. A disablement rule gets each [file].
 */
private fun isForbidden(
  kind: PolyContextKind,
  name: PolyContextName,
  file: VirtualFile,
  isLocalFile: Boolean,
  project: Project,
  disableWhen: List<PolyContextKindRules.DisablementRules>?,
): Boolean =
  isLocalFile && POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind).any { it.registeredName == name && it.isForbidden(file, project) }
  || disableWhen?.any { matchFileName(file.name, it.fileNamePatterns) || matchFileExt(file.name, it.fileExtensions) } == true

private fun isAnyForbidden(kind: PolyContextKind, context: VirtualFile, project: Project): Boolean =
  POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind).any { it.registeredName == null && it.isForbidden(context, project) }

private fun findEnabledFromProviders(kind: PolyContextKind, psiFile: PsiFile): PolyContextName? =
  POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind).firstNotNullOfOrNull { it.getContextName(psiFile) }

/**
 * A provider with a deprecated name gets only a [file] in the local file system, as before.
 */
private fun findEnabledFromProviders(kind: PolyContextKind, file: VirtualFile, isLocalFile: Boolean, project: Project): PolyContextName? =
  POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind).firstNotNullOfOrNull {
    if (isLocalFile || it.registeredName == null) it.getContextName(project, file) else null
  }

private fun webContextProximityFromProviders(
  kind: PolyContextKind,
  project: Project,
  directory: VirtualFile,
): CachedValueProvider.Result<Map<PolyContextName, Int>> {
  val dependencies = mutableSetOf<Any>()
  val proximity = HashMap<PolyContextName, Int>()
  for (entry in POLY_SYMBOLS_CONTEXT_EP.entriesOf(kind)) {
    val result = entry.getContextNames(project, directory)
    result.value.forEach { (name, value) -> proximity.merge(name, value, ::minOf) }
    dependencies.addAll(result.dependencyItems)
  }
  if (dependencies.isEmpty()) {
    dependencies.add(ModificationTracker.NEVER_CHANGED)
  }
  return CachedValueProvider.Result(proximity, *dependencies.toTypedArray())
}

private const val EMPTY_CONTEXT = "%EMPTY%"

private fun withContextChangeCheck(kind: PolyContextKind, locationInfo: LocationInfo): PolyContextName? {
  val currentState = findContextInDirOrFileCached(kind, locationInfo)
    ?.takeIf { it != PolyContext.VALUE_NONE }

  val dir = locationInfo.dir ?: return currentState
  // The files in memory share the base directory, but their names can give different contexts.
  val contextFile = locationInfo.anyFile ?: dir
  val prevState = locationInfo.contextInfo.updateContext(contextFile, kind, currentState ?: EMPTY_CONTEXT)
  if (prevState != null && prevState != (currentState ?: EMPTY_CONTEXT)) {
    reloadProject(kind, prevState.takeIf { it != EMPTY_CONTEXT } ?: "none",
                  currentState ?: "none", locationInfo.project, contextFile)
  }
  return currentState
}

private val ABSENT_PACKAGE = Any()

/**
 * Finds the version and compares it with the previous version at the same location.
 * The comparison uses the raw version, the install state and the dependency kind, because a version is a function of these three values.
 */
private fun withPackageChangeCheck(
  registration: PolyContextPackageRegistry.Registration,
  managerId: PolyContextPackageManagerId<*>?,
  locationInfo: LocationInfo,
): PolyContextPackageVersion? {
  val currentState = findPackageVersionInDirOrFile(registration, managerId, locationInfo)
  val currentKey: Any = currentState?.toSyncedPackageVersion() ?: ABSENT_PACKAGE

  val contextFile = locationInfo.file ?: locationInfo.dir ?: return currentState
  val prevState = locationInfo.contextInfo.updatePackageVersion(contextFile, registration.key, currentKey)
  if (prevState != null && prevState != currentKey) {
    val prevVersion = (prevState as? SyncedPackageVersion)?.rawVersion ?: "none"
    val newVersion = currentState?.rawVersion ?: "none"
    if (registration.rescanOnChange) {
      reloadProject("package ${registration.key}", prevVersion, newVersion, locationInfo.project, contextFile)
    }
    else {
      locationInfo.contextInfo.notifyContextMayHaveChanged(
        "package ${registration.key} change ($prevVersion -> $newVersion) in file ${contextFile.path}")
    }
  }
  return currentState
}

private fun matchFileName(fileName: String, fileNamePatterns: List<Regex>): Boolean =
  fileNamePatterns.any { it.matches(fileName) }

private fun matchFileExt(fileName: String, fileExtensions: List<String>): Boolean {
  if (fileExtensions.isEmpty()) return false
  val ext = FileUtilRt.getExtension(fileName)
  return fileExtensions.any { ext == it }
}

private fun reloadProject(kind: PolyContextKind, prevState: PolyContextName, newState: PolyContextName, project: Project, file: VirtualFile) {
  synchronized(reloadMonitor) {
    if (project.getUserData(CONTEXT_RELOAD_MARKER_KEY) != null) {
      return
    }
    project.putUserData(CONTEXT_RELOAD_MARKER_KEY, true)
  }
  LOG.info("Reloading project ${project.name} on PolyContext $kind change (${prevState} -> ${newState}) in file ${file.path}.")
  ApplicationManager.getApplication().invokeLater(
    Runnable {
      WriteAction.run<RuntimeException> {
        try {
          ProjectRootManagerEx.getInstanceEx(project)
            .makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.TOTAL_RESCAN)
        }
        finally {
          project.putUserData(CONTEXT_RELOAD_MARKER_KEY, null)
        }
      }
    },
    ModalityState.nonModal(),
    Condition<Any> {
      project.disposed.value(null).also {
        // Clear the flag in case the project is recycled
        if (it) project.putUserData(CONTEXT_RELOAD_MARKER_KEY, null)
      }
    })
}

private val Project.contextInfo
  get() = service<PolyContextDiscoveryInfo>()

/**
 * Publishes [PolyContextChangeListener] for [reason]. The notifications of one burst of changes give one event.
 */
internal fun notifyPolyContextMayHaveChanged(project: Project, reason: String) {
  if (project.isDisposed) return
  project.serviceIfCreated<PolyContextDiscoveryInfo>()?.notifyContextMayHaveChanged(reason)
}

@Service(Service.Level.PROJECT)
private class PolyContextDiscoveryInfo(private val project: Project, private val cs: CoroutineScope) : Disposable {

  private val previousContext = ConcurrentHashMap<PolyContextKind, MutableMap<VirtualFile, String>>()
  private val previousPackageVersions = ConcurrentHashMap<String, MutableMap<VirtualFile, Any>>()
  private val syncedData: ConcurrentMap<VirtualFile, PolyContextSyncedData> = Java11Shim.INSTANCE.createConcurrentWeakMap()
  private val cachedData: ConcurrentMap<VirtualFile, CachedData> = Java11Shim.INSTANCE.createConcurrentWeakMap()

  /**
   * Counts the changes of the context files. The VFS does not count the creation of a file as a change of the structure
   * if a scan of the directory found the file on the disk before.
   */
  private val contextFileModificationTracker = SimpleModificationTracker()

  @Volatile
  private var rulesConfigWithoutDirectory: CachedValue<ContextRulesConfigInDir> = createRulesConfig(project, null)

  init {
    val messageBus = project.messageBus.connect(this)
    messageBus.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        previousContext.clear()
        previousPackageVersions.clear()
        clearCachedData()
        thisLogger().info("Notifying that PolyContext may have changed due to roots changes.")
        project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
      }
    })
    messageBus.subscribe(PolyContextChangeListener.TOPIC, PolyContextChangeListener {
      DaemonCodeAnalyzer.getInstance(project).restart("PolyContextDiscoveryInfo.PolyContextChangeListener")
    })
    messageBus.subscribe(VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
      override fun after(events: MutableList<out VFileEvent>) {
        val contextFileEvents = events.filter(::isContextFileEvent)
        if (contextFileEvents.isNotEmpty()) {
          contextFileModificationTracker.incModificationCount()
          thisLogger().info("Notifying that PolyContext may have changed due to changes in ${contextFileEvents.first().path}.")
          val directoryPaths = contextFileEvents.map { PathUtil.getParentPath(it.path) }
          cs.launch {
            checkContextOfFilesIn(directoryPaths)
            project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
          }
        }
      }
    })
    POLY_SYMBOLS_CONTEXT_EP.point!!.addChangeListener(Runnable {
      clearCachedData()
    }, project)
    PolyContextRulesProvider.EP_NAME.addChangeListener(cs) {
      clearCachedData()
    }
    PolyContextPackageManager.EP_NAME.addChangeListener(cs) {
      clearCachedData()
    }
    // A rules provider can use the registered frameworks.
    PolySymbolFramework.EP_NAME.addChangeListener(cs) {
      clearCachedData()
    }
  }

  private fun clearCachedData() {
    cachedData.clear()
    rulesConfigWithoutDirectory = createRulesConfig(project, null)
  }

  /**
   * Finds the context again for each file and directory under [directoryPaths] with a previous context.
   * A query compares the context with the previous one and reloads the project on a change, see [withContextChangeCheck].
   * Some kinds get only one query for each file. For example, a language substitutor reads the kind
   * `html-template-language` only when the IDE creates the view provider of the file. So a change of a context file
   * must start the query for these kinds itself.
   * A file outside the local file system has the context of the base directory of the project.
   */
  private suspend fun checkContextOfFilesIn(directoryPaths: List<String>) {
    @Suppress("DEPRECATION")
    val baseDirectoryPath = project.baseDir?.path
    for ((kind, files) in previousContext) {
      for (file in files.keys.toList()) {
        val path = (if (file.isInLocalFileSystem) file.path else baseDirectoryPath) ?: continue
        if (directoryPaths.none { FileUtil.isAncestor(it, path, false) }) continue
        readAction {
          if (file.isValid && !project.isDisposed) {
            findPolyContext(kind, file, project)
          }
        }
      }
    }
  }

  private val notificationScheduled = AtomicBoolean()

  /**
   * In split mode, each open file finds a package change for itself. One event for all of them restarts the analysis once.
   */
  fun notifyContextMayHaveChanged(reason: String) {
    if (!notificationScheduled.compareAndSet(false, true)) {
      thisLogger().debug { "PolyContext change notification is already scheduled, $reason." }
      return
    }
    thisLogger().info("Notifying that PolyContext may have changed due to $reason.")
    cs.launch {
      notificationScheduled.set(false)
      project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
    }
  }

  fun getPackages(dir: VirtualFile, managerId: String): Map<String, FoundPackage<*>> =
    getCachedDataForDir(dir)
      .packages
      .computeIfAbsent(managerId) {
        CachedValuesManager.getManager(project).createCachedValue {
          findPackages(project, dir, managerId)
        }
      }
      .value

  fun updatePackageVersion(contextFile: VirtualFile, key: String, version: Any): Any? =
    previousPackageVersions.computeIfAbsent(key) { Java11Shim.INSTANCE.createConcurrentWeakMap() }
      .put(contextFile, version)

  fun getProximityFromExtensions(dir: VirtualFile, kind: PolyContextKind): Map<PolyContextName, Int> =
    getCachedDataForDir(dir)
      .proximity
      .computeIfAbsent(kind) {
        CachedValuesManager.getManager(project).createCachedValue {
          webContextProximityFromProviders(kind, project, dir)
        }
      }
      .value

  fun getSyncedData(file: VirtualFile): PolyContextSyncedData? =
    syncedData[file]

  fun setSyncedData(file: VirtualFile, data: PolyContextSyncedData) {
    syncedData[file] = data
  }

  fun updateContext(contextFile: VirtualFile, kind: PolyContextKind, name: PolyContextName): String? =
    previousContext.computeIfAbsent(kind) { Java11Shim.INSTANCE.createConcurrentWeakMap() }
      .put(contextFile, name)

  fun getContextRulesConfigInDir(dir: VirtualFile?): ContextRulesConfigInDir =
    (if (dir != null) getCachedDataForDir(dir).rulesConfig else rulesConfigWithoutDirectory).value

  fun getContextFileConfigInDir(dir: VirtualFile): ContextFileConfigInDir =
    getCachedDataForDir(dir).filesConfig.value

  private fun getCachedDataForDir(dir: VirtualFile): CachedData =
    cachedData.computeIfAbsent(dir) {
      CachedData(project, dir, contextFileModificationTracker)
    }

  override fun dispose() {}

  private class CachedData(
    project: Project,
    private val directory: VirtualFile,
    contextFileModificationTracker: ModificationTracker,
  ) {

    val proximity: MutableMap<PolyContextKind, CachedValue<Map<PolyContextName, Int>>> =
      ConcurrentHashMap<PolyContextKind, CachedValue<Map<PolyContextName, Int>>>()

    val packages: MutableMap<String, CachedValue<Map<String, FoundPackage<*>>>> =
      ConcurrentHashMap<String, CachedValue<Map<String, FoundPackage<*>>>>()

    val rulesConfig: CachedValue<ContextRulesConfigInDir> = createRulesConfig(project, directory)

    val filesConfig: CachedValue<ContextFileConfigInDir> =
      CachedValuesManager.getManager(project).createCachedValue {
        val result = loadContextFilesConfiguration(directory)
        CachedValueProvider.Result.create(result, result.dependencies + contextFileModificationTracker)
      }

  }
}
