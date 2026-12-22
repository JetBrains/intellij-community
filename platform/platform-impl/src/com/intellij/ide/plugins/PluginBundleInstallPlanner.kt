// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.ide.plugins.PluginDependencyAnalysis.DependencyRef
import com.intellij.ide.plugins.marketplace.DependencyType
import com.intellij.ide.plugins.marketplace.ModuleDependency
import com.intellij.ide.plugins.newui.PluginUiModel
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.BuildNumber
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal class PluginBundleInstallPlanner(
  private val registry: PluginBundleRegistry,
  private val pluginSet: PluginSet,
  private val build: BuildNumber,
  private val bundleRepositoryUrl: String?,
  private val sources: PluginBundleInstallSources = RepositoryBundleInstallSources(build, null),
  /** Tells if the user disabled the plugin. An install can enable such a plugin, see [PluginBundleInstallEntry.userDisabled]. */
  private val isDisabled: (PluginId) -> Boolean = PluginManagerCore::isDisabled,
) {
  private val installed = AmbiguousPluginSet.build(pluginSet.allPlugins.toList())
  private val resolved = pluginSet.resolvedPluginSet
  private val installedById = pluginSet.allPlugins.associateBy { it.pluginId }

  /**
   * Plans the install of [bundle]. By default, an installed record of [bundle] gives [PluginBundleInstallPreview.AlreadyInstalled],
   * and the install skips a disabled included plugin. With [suggestion], the planner plans also a bundle with an installed
   * record, and the install enables each disabled included plugin, see [PluginBundleInstallPreview.Ready.toEnable].
   */
  @RequiresBackgroundThread
  fun preview(bundle: PluginBundleDescriptor, includeRecommended: Boolean = true, suggestion: Boolean = false): PluginBundleInstallPreview {
    if (!suggestion) registry[bundle.id]?.let { return PluginBundleInstallPreview.AlreadyInstalled(it) }
    if (!bundle.isCompatibleWith(build)) return PluginBundleInstallPreview.IncompatibleBuild

    val recommended = if (includeRecommended) bundle.recommended else emptyList()
    val missing = (bundle.included + recommended).filterNotTo(LinkedHashSet()) { it in installedById }
    val candidates = findCandidates(missing)
    val entries = buildList {
      for (id in bundle.included) add(entry(id, included = true, candidates[id].orEmpty()))
      for (id in recommended) add(entry(id, included = false, candidates[id].orEmpty()))
    }
    return PluginBundleInstallPreview.Ready(if (suggestion) markLoadsAfterEnable(entries) else entries, enablesDisabled = suggestion)
  }

  /**
   * Resolves the required dependencies of [selection]. A dependency on a plugin of [PluginBundleInstallPreview.Ready.toEnable]
   * is no problem when the plugin loads after the enable.
   */
  @RequiresBackgroundThread
  fun resolveSelection(
    preview: PluginBundleInstallPreview.Ready,
    selection: Map<PluginId, String?>,
  ): PluginBundleInstallSelection {
    val selected = preview.entries.mapNotNull { entry ->
      if (!selection.containsKey(entry.id)) return@mapNotNull null
      requireNotNull(entry.candidates.firstOrNull { it.repositoryName == selection[entry.id] }) {
        "No install candidate for '${entry.id}' from the selected repository"
      }
    }
    require(selected.size == selection.size) { "The selection contains an entry outside the bundle" }

    val enabled = preview.toEnable.mapTo(HashSet()) { it.pluginId }
    val planned = selected.associateByTo(LinkedHashMap()) { it.pluginId }
    val pending = ArrayDeque(selected)
    val additional = ArrayList<PluginBundleDependencyInstall>()
    val unresolved = LinkedHashMap<Pair<PluginId, DependencyRef>, PluginBundleDependencyStatus>()
    while (pending.isNotEmpty()) {
      ProgressManager.checkCanceled()
      val plugin = pending.removeFirst()
      for (reference in plugin.requiredDependencies()) {
        if (reference.isProvidedBy(planned)) continue
        val local = installed.resolveReference(reference).toList()
        if (local.any(resolved::isResolved)) continue
        if (enabled.isNotEmpty() && resolved.candidateSet.resolveReference(reference)?.let { loadsAfterEnable(it, enabled) } == true) continue

        if (local.isNotEmpty()) {
          unresolved[plugin.pluginId to reference] = PluginBundleDependencyStatus.DISABLED
          continue
        }

        val candidate = findDependencyCandidate(reference, planned)
        if (candidate == null) {
          unresolved[plugin.pluginId to reference] = PluginBundleDependencyStatus.UNAVAILABLE
          continue
        }

        planned[candidate.pluginId] = candidate
        additional.add(PluginBundleDependencyInstall(candidate, requiredBy = plugin.pluginId))
        pending.addLast(candidate)
      }
    }
    val problems = unresolved.mapNotNull { (key, status) ->
      val (requiredBy, reference) = key
      if (reference.isProvidedBy(planned)) null else PluginBundleDependencyProblem(requiredBy, reference, status)
    }
    return PluginBundleInstallSelection(selected, additional, problems)
  }

  /** Sets [PluginBundleInstallEntry.loadsAfterEnable] of each included plugin that loads after the enable of the install. */
  private fun markLoadsAfterEnable(entries: List<PluginBundleInstallEntry>): List<PluginBundleInstallEntry> {
    val enabled = entries.filter { it.included && it.userDisabled }.mapTo(HashSet()) { it.id }
    if (enabled.isEmpty()) return entries
    return entries.map { entry ->
      val loads = entry.included && entry.status == PluginBundleEntryStatus.DISABLED && !entry.userDisabled &&
                  resolved.candidateSet.resolvePluginId(entry.id)?.let { loadsAfterEnable(it, enabled) } == true
      if (loads) entry.copy(loadsAfterEnable = true) else entry
    }
  }

  /**
   * Tells if [module] loads after an enable of the plugins [enabled]. Each module that [module] requires must load
   * already, or must not load only because the user disabled a plugin of [enabled].
   */
  private fun loadsAfterEnable(module: PluginModuleDescriptor, enabled: Set<PluginId>): Boolean {
    val visited = HashSet<PluginModuleDescriptor>()
    val pending = ArrayDeque<PluginModuleDescriptor>()
    fun schedule(next: PluginModuleDescriptor) {
      if (visited.add(next)) pending.addLast(next)
    }
    schedule(module)
    while (pending.isNotEmpty()) {
      val current = pending.removeFirst()
      if (resolved.isResolved(current)) continue
      when (val reason = resolved.getExclusionReason(current)) {
        is PluginIsMarkedDisabled -> if (reason.descriptor.pluginId !in enabled) return false
        is ChainedExclusion -> Unit
        else -> return false
      }
      for (reference in PluginDependencyAnalysis.sequenceStrictDependencies(current)) {
        schedule(resolved.candidateSet.resolveReference(reference) ?: return false)
      }
      if (current is PluginMainDescriptor) {
        PluginDependencyAnalysis.sequenceRequiredModules(resolved.initContext, current).forEach(::schedule)
      }
      else if (current is ContentModuleDescriptor) {
        schedule(current.parent)
      }
    }
    return true
  }

  private fun entry(id: PluginId, included: Boolean, candidates: List<PluginUiModel>): PluginBundleInstallEntry {
    val installed = installedById[id]
    val status = when {
      installed != null && resolved.isResolved(installed) -> PluginBundleEntryStatus.INSTALLED
      installed != null -> PluginBundleEntryStatus.DISABLED
      candidates.isNotEmpty() -> PluginBundleEntryStatus.AVAILABLE
      else -> PluginBundleEntryStatus.UNAVAILABLE
    }
    val userDisabled = status == PluginBundleEntryStatus.DISABLED && isDisabled(id)
    return PluginBundleInstallEntry(id, included, status, installed, candidates, userDisabled)
  }

  private fun findCandidates(
    ids: Set<PluginId>,
    accepts: (PluginUiModel) -> Boolean = { true },
  ): Map<PluginId, List<PluginUiModel>> {
    if (ids.isEmpty()) return emptyMap()
    val candidates = LinkedHashMap<PluginId, MutableList<PluginUiModel>>()
    for (plugin in sources.findPlugins(bundleRepositoryUrl, ids)) {
      if (accepts(plugin)) candidates.putIfAbsent(plugin.pluginId, arrayListOf(plugin))
    }
    val missing = ids - candidates.keys
    if (missing.isNotEmpty()) {
      for (url in sources.repositoryUrls.distinct()) {
        if (url == bundleRepositoryUrl) continue
        for (plugin in sources.findPlugins(url, missing)) {
          if (accepts(plugin)) candidates.getOrPut(plugin.pluginId) { ArrayList() }.add(plugin)
        }
      }
    }
    return candidates
  }

  private fun findDependencyCandidate(reference: DependencyRef, planned: Map<PluginId, PluginUiModel>): PluginUiModel? {
    return when (reference) {
      is DependencyRef.Plugin -> findCandidates(setOf(reference.pluginId))[reference.pluginId]?.firstOrNull()
      is DependencyRef.ContentModule -> {
        val owner = sources.findModuleOwner(reference.moduleId.name) ?: return null
        if (owner in planned || owner in installedById) return null
        findCandidates(setOf(owner)) { it.providesModule(reference.moduleId) }[owner]?.firstOrNull()
      }
    }
  }
}

internal sealed interface PluginBundleInstallPreview {
  data class AlreadyInstalled(val descriptor: PluginBundleDescriptor) : PluginBundleInstallPreview
  data object IncompatibleBuild : PluginBundleInstallPreview

  /** @property enablesDisabled `true` when the install enables each disabled included plugin, see [toEnable] */
  data class Ready(val entries: List<PluginBundleInstallEntry>, val enablesDisabled: Boolean = false) : PluginBundleInstallPreview {
    /**
     * The disabled included plugins that the install enables. It holds only a plugin that the user disabled. A plugin
     * that does not load for another reason stays out, because an enable does not make it load.
     */
    val toEnable: List<PluginMainDescriptor>
      get() = if (enablesDisabled) entries.filter { it.included && it.userDisabled }.mapNotNull { it.installed } else emptyList()

    /** Tells if the install enables the plugin of [entry], or makes it load with the enable of [toEnable]. */
    fun enables(entry: PluginBundleInstallEntry): Boolean =
      enablesDisabled && entry.included && (entry.userDisabled || entry.loadsAfterEnable)

    val defaultSelection: Map<PluginId, String?>
      get() = entries.filter { it.included && it.candidates.isNotEmpty() }.associate { it.id to it.candidates.first().repositoryName }

    fun canInstallFromBundleSource(repositoryUrl: String?, plan: PluginBundleInstallSelection): Boolean {
      val included = entries.filter(PluginBundleInstallEntry::included)
      return included.isNotEmpty() && included.all { entry ->
        when (entry.status) {
          PluginBundleEntryStatus.INSTALLED -> true
          PluginBundleEntryStatus.AVAILABLE -> entry.candidates.first().repositoryName == repositoryUrl
          PluginBundleEntryStatus.DISABLED -> enables(entry)
          PluginBundleEntryStatus.UNAVAILABLE -> false
        }
      } && plan.problems.isEmpty() && plan.additional.all { it.plugin.repositoryName == repositoryUrl }
    }
  }
}

internal enum class PluginBundleEntryStatus { INSTALLED, DISABLED, AVAILABLE, UNAVAILABLE }

/**
 * @property userDisabled `true` when the plugin is installed and the user disabled it. Only such a plugin becomes
 *   enabled by an install. A plugin with the status [PluginBundleEntryStatus.DISABLED] and `false` here does not load
 *   for another reason, for example an absent required dependency.
 * @property loadsAfterEnable `true` when the user did not disable the installed plugin, and the plugin does not load only
 *   because the user disabled an included plugin of the bundle. The install of a suggestion enables that plugin, see
 *   [PluginBundleInstallPreview.Ready.toEnable], and this plugin then loads after a restart.
 */
internal data class PluginBundleInstallEntry(
  val id: PluginId,
  val included: Boolean,
  val status: PluginBundleEntryStatus,
  val installed: PluginMainDescriptor?,
  val candidates: List<PluginUiModel>,
  val userDisabled: Boolean = false,
  val loadsAfterEnable: Boolean = false,
)

internal data class PluginBundleInstallSelection(
  val selected: List<PluginUiModel>,
  val additional: List<PluginBundleDependencyInstall>,
  val problems: List<PluginBundleDependencyProblem>,
) {
  fun pluginsInInstallOrder(): List<PluginUiModel> {
    val plugins = (selected + additional.map { it.plugin }).associateBy { it.pluginId }
    val visited = HashSet<PluginId>()
    val ordered = ArrayList<PluginUiModel>(plugins.size)
    fun visit(plugin: PluginUiModel) {
      if (!visited.add(plugin.pluginId)) return
      for (reference in plugin.requiredDependencies()) {
        val dependency = when (reference) {
          is DependencyRef.Plugin -> plugins[reference.pluginId]
          is DependencyRef.ContentModule -> plugins.values.firstOrNull { it.providesModule(reference.moduleId) }
        }
        dependency?.let(::visit)
      }
      ordered.add(plugin)
    }
    plugins.values.forEach(::visit)
    return ordered
  }
}

internal data class PluginBundleDependencyInstall(val plugin: PluginUiModel, val requiredBy: PluginId)
internal data class PluginBundleDependencyProblem(
  val requiredBy: PluginId,
  val dependency: DependencyRef,
  val status: PluginBundleDependencyStatus,
)

internal enum class PluginBundleDependencyStatus { DISABLED, UNAVAILABLE }

private fun DependencyRef.isProvidedBy(planned: Map<PluginId, PluginUiModel>): Boolean = when (this) {
  is DependencyRef.Plugin -> pluginId in planned
  is DependencyRef.ContentModule -> planned.values.any { it.providesModule(moduleId) }
}

private fun PluginUiModel.providesModule(module: PluginModuleId): Boolean = contentModules.any { it.moduleName == module.name }

private fun PluginUiModel.requiredDependencies(): Sequence<DependencyRef> = sequence {
  for (dependency in dependencies) {
    if (!dependency.isOptional) {
      yield(DependencyRef.of(dependency.pluginId))
    }
  }
  val requiredModules = contentModules.filter { it.loadingRule in requiredLoadingRules }.mapTo(HashSet()) { it.moduleName }
  val dependencies = mainModuleDependencies.asSequence() + modules.asSequence()
    .filter { it.moduleName in requiredModules }
    .flatMap { it.moduleDependencies }
  yieldAll(dependencies.mapNotNull { it.toReference() })
}

private fun ModuleDependency.toReference(): DependencyRef? {
  val dependencyType = type ?: if (moduleName.isNotEmpty()) DependencyType.MODULE else DependencyType.PLUGIN
  return when (dependencyType) {
    DependencyType.PLUGIN -> pluginId.takeIf { it.isNotBlank() }?.let { DependencyRef.of(PluginId.getId(it)) }
    DependencyType.MODULE -> moduleName.takeIf { it.isNotBlank() }?.let { DependencyRef.of(moduleId(it)) }
  }
}

private fun moduleId(name: String): PluginModuleId = PluginModuleId.getId(name, PluginModuleId.JETBRAINS_NAMESPACE)

private val requiredLoadingRules = ModuleLoadingRule.entries.filter { it.required }.mapTo(HashSet()) { it.name.lowercase() }
