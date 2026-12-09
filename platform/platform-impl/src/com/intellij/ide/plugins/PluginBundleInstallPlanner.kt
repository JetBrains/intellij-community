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
) {
  private val installed = AmbiguousPluginSet.build(pluginSet.allPlugins.toList())
  private val installedById = pluginSet.allPlugins.associateBy { it.pluginId }

  @RequiresBackgroundThread
  fun preview(bundle: PluginBundleDescriptor, includeRecommended: Boolean = true): PluginBundleInstallPreview {
    registry[bundle.id]?.let { return PluginBundleInstallPreview.AlreadyInstalled(it) }
    if (!bundle.isCompatibleWith(build)) return PluginBundleInstallPreview.IncompatibleBuild

    val recommended = if (includeRecommended) bundle.recommended else emptyList()
    val missing = (bundle.included + recommended).filterNotTo(LinkedHashSet()) { it in installedById }
    val candidates = findCandidates(missing)
    val entries = buildList {
      for (id in bundle.included) add(entry(id, included = true, candidates[id].orEmpty()))
      for (id in recommended) add(entry(id, included = false, candidates[id].orEmpty()))
    }
    return PluginBundleInstallPreview.Ready(entries)
  }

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
        if (local.any(pluginSet.resolvedPluginSet::isResolved)) continue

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

  private fun entry(id: PluginId, included: Boolean, candidates: List<PluginUiModel>): PluginBundleInstallEntry {
    val installed = installedById[id]
    val status = when {
      installed != null && pluginSet.resolvedPluginSet.isResolved(installed) -> PluginBundleEntryStatus.INSTALLED
      installed != null -> PluginBundleEntryStatus.DISABLED
      candidates.isNotEmpty() -> PluginBundleEntryStatus.AVAILABLE
      else -> PluginBundleEntryStatus.UNAVAILABLE
    }
    return PluginBundleInstallEntry(id, included, status, installed, candidates)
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

  data class Ready(val entries: List<PluginBundleInstallEntry>) : PluginBundleInstallPreview {
    val defaultSelection: Map<PluginId, String?>
      get() = entries.filter { it.included && it.candidates.isNotEmpty() }.associate { it.id to it.candidates.first().repositoryName }

    fun canInstallFromBundleSource(repositoryUrl: String?, plan: PluginBundleInstallSelection): Boolean {
      val included = entries.filter(PluginBundleInstallEntry::included)
      return included.isNotEmpty() && included.all { entry ->
        when (entry.status) {
          PluginBundleEntryStatus.INSTALLED -> true
          PluginBundleEntryStatus.AVAILABLE -> entry.candidates.first().repositoryName == repositoryUrl
          PluginBundleEntryStatus.DISABLED, PluginBundleEntryStatus.UNAVAILABLE -> false
        }
      } && plan.problems.isEmpty() && plan.additional.all { it.plugin.repositoryName == repositoryUrl }
    }
  }
}

internal enum class PluginBundleEntryStatus { INSTALLED, DISABLED, AVAILABLE, UNAVAILABLE }

internal data class PluginBundleInstallEntry(
  val id: PluginId,
  val included: Boolean,
  val status: PluginBundleEntryStatus,
  val installed: PluginMainDescriptor?,
  val candidates: List<PluginUiModel>,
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
