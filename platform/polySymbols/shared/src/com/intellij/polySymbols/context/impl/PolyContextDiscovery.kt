// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("TestOnlyProblems")

package com.intellij.polySymbols.context.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.Logger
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
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager.VFS_CHANGES_BG
import com.intellij.openapi.vfs.VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS
import com.intellij.openapi.vfs.findFile
import com.intellij.openapi.vfs.newvfs.BulkFileListenerBackgroundable
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContext
import com.intellij.polySymbols.context.PolyContextChangeListener
import com.intellij.polySymbols.context.PolyContextKindRules
import com.intellij.polySymbols.context.PolyContextKindRules.EnablementRules
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider.Companion.mergeProximity
import com.intellij.polySymbols.context.PolyContextSourceProximityProvider.SourceKind
import com.intellij.polySymbols.query.PolySymbolQueryExecutorFactory
import com.intellij.polySymbols.query.impl.PolySymbolQueryExecutorFactoryImpl
import com.intellij.polySymbols.utils.findOriginalFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.CachedValue
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.intellij.util.containers.Java11Shim
import com.intellij.util.lazyUnsafe
import java.util.concurrent.ConcurrentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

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

/**
 * Stores the context that the backend sent for [file]. Only the split-mode frontend gets the context from the backend.
 * The stored context comes after the context providers and replaces the local discovery for [file].
 */
internal fun setSyncedPolyContext(project: Project, file: VirtualFile, context: Map<PolyContextKind, PolyContextName>) {
  project.contextInfo.setSyncedContext(file, context)
}

private fun findPolyContext(kind: PolyContextKind, locationInfo: LocationInfo): PolyContextName? {
  locationInfo.psiFile
    ?.let { findEnabledFromProviders(kind, it) }
    ?.let { return it }
  locationInfo.file
    ?.let { findEnabledFromProviders(kind, it, locationInfo.project) }
    ?.let { return it }
  locationInfo.syncedContext
    ?.let { return it[kind] }
  return if (locationInfo.dir != null) withContextChangeCheck(kind, locationInfo) else null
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
  val syncedContext = originalFile?.let { project.contextInfo.getSyncedContext(it) }
  val virtualFile = originalFile?.takeIf { it.isInLocalFileSystem || it.fileSystem.getNioPath(it) != null }

  val dir =
    when {
      virtualFile == null -> @Suppress("DEPRECATION") project.baseDir
      virtualFile.isDirectory -> virtualFile
      else -> virtualFile.parent?.takeIf { it.isValid }
    }
  if (dir == null && syncedContext == null) return null

  return action(LocationInfo(project, dir, psiFile, virtualFile?.takeIf { !it.isDirectory }, syncedContext))
}

private class LocationInfo(
  val project: Project,
  val dir: VirtualFile?,
  val psiFile: PsiFile?,
  val file: VirtualFile?,
  val syncedContext: Map<PolyContextKind, PolyContextName>?,
) {
  val contextInfo: PolyContextDiscoveryInfo = project.contextInfo
  val rulesConfigInDir: ContextRulesConfigInDir? by lazyUnsafe { dir?.let { contextInfo.getContextRulesConfigInDir(it) } }
  val fileConfigInDir: ContextFileConfigInDir? by lazyUnsafe { dir?.let { contextInfo.getContextFileConfigInDir(it) } }
}

private fun allKinds(rulesConfigInDir: ContextRulesConfigInDir?, fileConfigInDir: ContextFileConfigInDir?): Set<String> =
  (rulesConfigInDir?.kinds ?: emptySet()) + (fileConfigInDir?.kinds ?: emptySet()) + POLY_SYMBOLS_CONTEXT_EP.allKinds()

private fun findContextInDirOrFileCached(kind: PolyContextKind, locationInfo: LocationInfo): PolyContextName? {
  val project = locationInfo.project
  val contextInfo = locationInfo.contextInfo
  val dir = locationInfo.dir ?: return null
  val file = locationInfo.file
  val rulesConfigInDir = locationInfo.rulesConfigInDir ?: return null
  val fileConfigInDir = locationInfo.fileConfigInDir ?: return null

  assert(file == null || !file.isDirectory) { "\'${file?.path}\' is not a file." }
  // File config overrides any automatic detection
  fileConfigInDir
    .findByFileName(kind, file?.name)
    ?.let { return if (it == PolyContext.VALUE_NONE) null else it }

  val polySymbolsContextKindDisableRules = rulesConfigInDir.rules[kind]?.disable
  file
    ?.let { rulesConfigInDir.findByFileName(kind, it) }
    ?.takeIf { !isForbiddenFromProviders(kind, it, file, project, polySymbolsContextKindDisableRules?.get(it)) }
    ?.let { return it }

  val proximityPerContextFromRulesConfig = rulesConfigInDir.getProximityPerContext(kind)
  val proximityPerContextFromExtensions = POLY_SYMBOLS_CONTEXT_EP.allOf(kind).asSequence()
    .mapNotNull {
      val name = it.key
      val proximity = contextInfo.getProximityFromExtensions(dir, kind, name)
      proximity?.let { Pair(name, proximity) }
    }
    .toMap(HashMap())

  return proximityPerContextFromRulesConfig.keys
    .asSequence().plus(proximityPerContextFromExtensions.keys)
    .distinct()
    .map {
      val a = proximityPerContextFromRulesConfig[it]
      val b = proximityPerContextFromExtensions[it]?.toDouble()
      Pair(it, if (a != null && b != null) a.coerceAtMost(b) else a ?: b)
    }
    .filter {
      file == null || !isForbiddenFromProviders(kind, it.first, file, project, polySymbolsContextKindDisableRules?.get(it.first))
    }
    .minByOrNull { it.second!! }
    ?.first
    ?.takeIf { file == null || !isAnyForbidden(kind, file, project) }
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
              val pkgManagerSourceKind = SourceKind.PackageManagerDependency(dep.key)
              dep.value.asSequence().map { Pair(pkgManagerSourceKind, it) }
            }
        }.map { Triple(it.first, it.second, Pair(contextKind, contextName)) }
      }
    }
    .groupBy({ it.first }, { Pair(it.second, it.third) })
    .mapValues { perSourceKind -> perSourceKind.value.groupBy({ it.first }, { it.second }) }

  sourceKindToDepsToContext.forEach { (sourceKind, depsToContext) ->
    PolyContextSourceProximityProvider.calculateProximity(project, directory, depsToContext.keys, sourceKind)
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

private fun loadContextRulesConfiguration(project: Project, directory: VirtualFile): ContextRulesConfigInDir {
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

private class ContextRulesConfigInDir(
  val project: Project,
  val directory: VirtualFile,
  val rules: Map<PolyContextKind, PolyContextKindRules>,
  val dependencies: List<Any>,
) {

  private val contextByFile = ConcurrentHashMap<Pair<PolyContextKind, String>, PolyContextName>()

  private val proximityCache = CachedValuesManager.getManager(project).createCachedValue {
    val result = calcProximityPerContextFromRules(project, directory, rules.mapValues { it.value.enable })
    CachedValueProvider.Result.create(result.first, result.second + dependencies)
  }

  val kinds: Set<PolyContextKind> get() = rules.keys

  fun getProximityPerContext(kind: String): Map<String, Double> = proximityCache.value[kind] ?: emptyMap()

  fun findByFileName(kind: String, file: VirtualFile): PolyContextName? {
    val fileName = file.name
    return contextByFile.computeIfAbsent(Pair(kind, fileName)) {
      val rules = rules[kind]
      rules?.enable?.keys
        ?.find { contextName ->
          rules.enable[contextName]?.any {
            matchFileExt(fileName, it.fileExtensions) || matchFileName(fileName, it.fileNamePatterns)
          } == true
          && rules.disable[contextName]?.any {
            matchFileExt(fileName, it.fileExtensions) || matchFileName(fileName, it.fileNamePatterns)
          } != true
        } ?: ""
    }.takeIf { it.isNotBlank() }
  }

}

private fun loadContextFilesConfiguration(directory: VirtualFile): ContextFileConfigInDir {
  val dependencies = mutableListOf<Any>(VFS_STRUCTURE_MODIFICATIONS)
  val contexts = generateSequence(Pair(directory, 0)) { (dir, proximity) -> dir.parent?.takeIf { it.isValid }?.let { Pair(it, proximity - 1) } }
    .flatMap { (dir, proximity) ->
      dir.takeIf { it.isValid }?.findFile(PolyContext.POLY_SYMBOLS_CONTEXT_FILE)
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

private fun isForbiddenFromProviders(
  kind: PolyContextKind,
  name: PolyContextName,
  file: VirtualFile,
  project: Project,
  disableWhen: List<PolyContextKindRules.DisablementRules>?,
): Boolean =
  POLY_SYMBOLS_CONTEXT_EP.allFor(kind, name).any { it.isForbidden(file, project) }
  || disableWhen?.any { matchFileName(file.name, it.fileNamePatterns) || matchFileExt(file.name, it.fileExtensions) } == true

private fun isAnyForbidden(kind: PolyContextKind, context: VirtualFile, project: Project): Boolean =
  POLY_SYMBOLS_CONTEXT_EP.forAny(kind).any { it.isForbidden(context, project) }

private fun findEnabledFromProviders(kind: PolyContextKind, psiFile: PsiFile): PolyContextName? =
  POLY_SYMBOLS_CONTEXT_EP.allOf(kind).entries
    .firstOrNull { (_, providers) -> providers.any { it.isEnabled(psiFile) } }
    ?.key

private fun findEnabledFromProviders(kind: PolyContextKind, file: VirtualFile, project: Project): PolyContextName? =
  POLY_SYMBOLS_CONTEXT_EP.allOf(kind).entries
    .firstOrNull { (_, providers) -> providers.any { it.isEnabled(file, project) } }
    ?.key

private fun webContextProximityFromProviders(
  kind: PolyContextKind,
  name: PolyContextName,
  project: Project,
  directory: VirtualFile,
): CachedValueProvider.Result<Int?> {
  val dependencies = mutableSetOf<Any>()
  var proximity: Int? = null
  for (provider in POLY_SYMBOLS_CONTEXT_EP.allFor(kind, name)) {
    val result = provider.isEnabled(project, directory)
    result.value?.let {
      if (proximity == null) {
        proximity = it
      }
      else {
        proximity.coerceAtMost(it)
      }
    }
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

  val contextFile = locationInfo.file ?: locationInfo.dir ?: return currentState
  val prevState = locationInfo.contextInfo.updateContext(contextFile, kind, currentState ?: EMPTY_CONTEXT)
  if (prevState != null && prevState != (currentState ?: EMPTY_CONTEXT)) {
    reloadProject(kind, prevState.takeIf { it != EMPTY_CONTEXT } ?: "none",
                  currentState ?: "none", locationInfo.project, contextFile)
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

@Service(Service.Level.PROJECT)
private class PolyContextDiscoveryInfo(private val project: Project, private val cs: CoroutineScope) : Disposable {

  private val previousContext = ConcurrentHashMap<PolyContextKind, MutableMap<VirtualFile, String>>()
  private val syncedContext: ConcurrentMap<VirtualFile, Map<PolyContextKind, PolyContextName>> = Java11Shim.INSTANCE.createConcurrentWeakMap()
  private val cachedData: ConcurrentMap<VirtualFile, CachedData> = Java11Shim.INSTANCE.createConcurrentWeakMap()

  init {
    val messageBus = project.messageBus.connect(this)
    messageBus.subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        previousContext.clear()
        cachedData.clear()
        thisLogger().info("Notifying that PolyContext may have changed due to roots changes.")
        project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
      }
    })
    messageBus.subscribe(PolyContextChangeListener.TOPIC, PolyContextChangeListener {
      DaemonCodeAnalyzer.getInstance(project).restart("PolyContextDiscoveryInfo.PolyContextChangeListener")
    })
    messageBus.subscribe(VFS_CHANGES_BG, object : BulkFileListenerBackgroundable {
      override fun after(events: MutableList<out VFileEvent>) {
        val wsFile = events.find { it.file?.name == PolyContext.POLY_SYMBOLS_CONTEXT_FILE }
        if (wsFile != null) {
          thisLogger().info("Notifying that PolyContext may have changed due to changes in ${wsFile.path}.")
          cs.launch {
            project.messageBus.syncPublisher(PolyContextChangeListener.TOPIC).contextMayHaveChanged()
          }
        }
      }
    })
    POLY_SYMBOLS_CONTEXT_EP.point!!.addChangeListener(Runnable {
      cachedData.clear()
    }, project)
  }

  fun getProximityFromExtensions(dir: VirtualFile, kind: PolyContextKind, name: PolyContextName): Int? =
    getCachedDataForDir(dir)
      .proximity
      .computeIfAbsent(Pair(kind, name)) {
        CachedValuesManager.getManager(project).createCachedValue {
          webContextProximityFromProviders(kind, name, project, dir)
        }
      }
      .value

  fun getSyncedContext(file: VirtualFile): Map<PolyContextKind, PolyContextName>? =
    syncedContext[file]

  fun setSyncedContext(file: VirtualFile, context: Map<PolyContextKind, PolyContextName>) {
    syncedContext[file] = context
  }

  fun updateContext(contextFile: VirtualFile, kind: PolyContextKind, name: PolyContextName): String? =
    previousContext.computeIfAbsent(kind) { Java11Shim.INSTANCE.createConcurrentWeakMap() }
      .put(contextFile, name)

  fun getContextRulesConfigInDir(dir: VirtualFile): ContextRulesConfigInDir =
    getCachedDataForDir(dir).rulesConfig.value

  fun getContextFileConfigInDir(dir: VirtualFile): ContextFileConfigInDir =
    getCachedDataForDir(dir).filesConfig.value

  private fun getCachedDataForDir(dir: VirtualFile): CachedData =
    cachedData.computeIfAbsent(dir) {
      CachedData(project, dir)
    }

  override fun dispose() {}

  private class CachedData(
    private val project: Project,
    private val directory: VirtualFile,
  ) {

    val proximity: MutableMap<Pair<PolyContextKind, PolyContextName>, CachedValue<Int?>> =
      ConcurrentHashMap<Pair<PolyContextKind, PolyContextName>, CachedValue<Int?>>()

    val rulesConfig: CachedValue<ContextRulesConfigInDir> =
      CachedValuesManager.getManager(project).createCachedValue {
        val result = loadContextRulesConfiguration(project, directory)
        CachedValueProvider.Result.create(result, result.dependencies)
      }

    val filesConfig: CachedValue<ContextFileConfigInDir> =
      CachedValuesManager.getManager(project).createCachedValue {
        val result = loadContextFilesConfiguration(directory)
        CachedValueProvider.Result.create(result, result.dependencies)
      }

  }
}
