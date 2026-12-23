// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicDescriptorFacts
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicNativePolicy
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicPreparationFacts
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicVariant
import com.intellij.platform.distributionContent.DistPlatformJars
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.MacLibcImpl
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.OhosLibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.WindowsLibcImpl
import org.jetbrains.intellij.build.buildSpan
import org.jetbrains.intellij.build.dev.DevPluginPreparationRecipe
import org.jetbrains.intellij.build.dev.DevPluginResourceExclusions
import org.jetbrains.intellij.build.dist.ReusableJarArtifact
import org.jetbrains.intellij.build.impl.BundledPluginModulesResolver
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.getPluginLayoutsByJpsModuleNames
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.productLayout.TestPluginSpec
import org.jetbrains.intellij.build.productLayout.discovery.DiscoveredProduct
import org.jetbrains.intellij.build.productLayout.stats.DistPlanFileResult
import org.jetbrains.intellij.build.productLayout.util.DeferredFileUpdater
import org.jetbrains.jps.model.JpsProject
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.invariantSeparatorsPathString

/**
 * The facts the tool decides for the distribution, which the plan reads as labels.
 *
 * [contentModuleJarLabels] records each owner label with its jar artifact and recipe. The artifact is the owner's
 * default output, `<label>/<module>.jar`.
 * Labels use the spelling of a package outside `community/`. A module absent from the index packs no independent `lib/` jar.
 * [pluginRecords] is the [DevSectionRecord] of every plugin of the population that has a Bazel package, whether or not
 * the plugin renders a section. A registry layout outside the population that no request plans has no record.
 * [population] is [PluginPackingDerivation.population]. All maps and the population are sorted.
 * [frontendRootDescriptorJars] maps each frontend product to the jar of the embedded descriptor module that packs its
 * root descriptor, see [DistEmbeddedFrontendClasses].
 */
internal class DistToolVerdicts(
  @JvmField val contentModuleJarLabels: Map<String, DistModuleJarArtifact>,
  @JvmField val pluginRecords: Map<String, DevSectionRecord>,
  @JvmField val population: Set<String>,
  @JvmField val frontendRootDescriptorJars: Map<String, String> = emptyMap(),
) {
  /**
   * The `dist_plugin_descriptor` label the own package of [mainModule] declares for [variant], or `null` when it
   * declares none.
   *
   * `null` says the section refused, and every refusal has one shape: a community package cannot name what the entry
   * reads. So the plan generator writes a package of its own for such an entry, see [collectCrossHalfDescriptorPackages].
   * Read out of the record and never derived from the target name, because absence is the whole signal.
   */
  fun ownDescriptorTarget(mainModule: String, variant: String): String? {
    return pluginRecords.get(mainModule)?.descriptorTargets?.get(variant)
  }
}

/** One module owner and its exact recipe, derived together from the rendered packing statement. */
internal data class DistModuleJarArtifact(
  @JvmField val label: String,
  @JvmField val canonicalArtifact: ReusableJarArtifact,
)

/**
 * The distribution statements of every module's `BUILD.bazel`, rendered as the JPS-to-Bazel converter renders them.
 *
 * [contentModuleJarCalls] holds the `content_module_jar(...)` call of every module that gets one, keyed by module name.
 * Each call is one [Target.render], so it ends with one newline. [devSections] holds the body of the `dev <main module>`
 * section of every plugin that states content or a descriptor, keyed by main module. [loadStatements] holds the load
 * lines each stated module needs in its package. All three maps are sorted. [verdicts] holds the facts of the same
 * computation as labels, for the plan. [descriptorPlans] holds the plan entries the sections read, so the plan reads
 * the same entries and builds none of its own. [residueClasses] holds the residue classes of every (plugin, variant)
 * of those plans, keyed by [planEntryKey], so every home follows one baseline.
 * [pluginPlanRecords] holds only explicitly registered graphs. The owner keeps its index and canonical recipes private.
 */
internal class DistBuildSections private constructor(
  @JvmField val contentModuleJarCalls: Map<String, String>,
  private val pendingSections: Map<String, PendingDevSection>,
  private val sectionLoadStatements: TreeMap<String, MutableList<LoadStatement>>,
  @JvmField val verdicts: DistToolVerdicts,
  @JvmField val descriptorPlans: List<PluginDescriptorPlan>,
  @JvmField val residueClasses: Map<String, DescriptorResidueClasses>,
  @JvmField val crossHalfDescriptorPackages: CrossHalfDescriptorPackages,
  @JvmField val platformJars: DistPlatformJars,
  @JvmField val pluginRequests: List<DistPluginRequest>,
  internal val index: DistBazelIndex,
  /** The half of the run. Its split products give the product order, and its embedded frontend names the helper rules. */
  internal val half: DistHalf,
  /** The statements of the targets that the binder of [half] writes, see [DistAssetBinder.sectionStatements]. */
  private val halfStatements: DistHalfSectionStatements,
  /** The frontend root descriptor jars of the `dev` section of the embedded descriptor module, see [DistEmbeddedFrontendClasses]. */
  private val frontendRootDescriptorJars: List<Target>,
  /** Whether each request is planned on its own too, and checked against the shortcut that planned it, see [computePluginPlan]. */
  @JvmField internal val verifyPlanUnits: Boolean,
  /**
   * The `content_module_jar` call of every community module that the ultimate half packs differently from the community
   * half, keyed by module and sorted. The relocated-call package [DIST_CONTENT_MODULE_JARS_PACKAGE] holds them. Only
   * the ultimate half has any.
   */
  @JvmField val relocatedContentModuleJarCalls: Map<String, String> = emptyMap(),
  /**
   * The source trees that the layouts of the community registry declare for a target of another layout, keyed by main
   * module and sorted. Only the community half has any, see [collectRegistrySourceTrees].
   */
  private val registrySourceTrees: Map<String, List<DeclaredResourceSource>> = emptyMap(),
  /** The planned update plugins of each updater product, see [DistSectionInputs.updatePluginModules]. */
  @JvmField val updatePluginModules: Map<String, List<String>> = emptyMap(),
  /** The conforming plugins that keep their section, see [IJ_PLUGIN_COMPONENT_HOLD_OUTS]. */
  private val ijPluginComponentHoldOuts: Set<String> = IJ_PLUGIN_COMPONENT_HOLD_OUTS,
  /** The community plugins whose section this half states differently, see [foreignCommunitySections]. */
  private val foreignSections: Set<String> = emptySet(),
  /** Whether a module descriptor file declares `package`, see [DistSectionInputs.hasPackageAttribute]. */
  private val hasPackageAttribute: (Path) -> Boolean = { false },
) {
  private val canonicalOwnerIndex = DistCanonicalOwners(verdicts.contentModuleJarLabels.mapValues { it.value.canonicalArtifact }, index)
  private val completedPluginPlans = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
  private var boundPluginPlanEntries: List<DistPluginPlanEntry>? = null
  private val simplePackagings = TreeMap<String, DistSimplePackaging?>()
  private val divergentPackagings = TreeMap<String, DistSimplePackaging>()
  private val renderedDevSections = TreeMap<String, String>()
  private val ijPluginConformances = TreeMap<String, IjPluginConformance>()
  private val ijPluginComponents = TreeMap<String, String>()
  private val droppedContentModuleJarCalls = TreeSet<String>()
  private val renderedResourceFilegroups = TreeMap<String, String>()
  private var resourceStatements: DistResourceStatements? = null
  private var pluginProductCalls: Map<String, String>? = null
  private val pluginExecutionCalls = TreeMap<String, String>()
  private var pluginExecutionsBound = false
  private val originalDescriptorPlans = descriptorPlans.toList()
  private val descriptorDeclarations = IdentityHashMap<PluginDescriptorPlan, OwnedDescriptorPlan>()

  /** The project-wide inputs of each project a plan reads, computed once. A run has one project. */
  private val projectInputs = ConcurrentHashMap<JpsProject, DistProjectInputs>()

  /** The plan of each plan unit, see [PluginPlanUnitKey]. The products of one unit share the plan. */
  private val planUnits = ConcurrentHashMap<PluginPlanUnitKey, Lazy<DistPluginBuildPlan>>()

  /** The number of plan units the registration computed. The trace states it beside the number of requests. */
  val planUnitCount: Int
    get() = planUnits.size

  init {
    val declarationsByLabel = HashMap<String, DistDescriptorDeclaration>()
    for (plan in descriptorPlans) {
      val entries = ArrayList<OwnedDescriptorDeclaration>()
      val keys = HashSet<String>()
      for (entry in plan.plugins) {
        check(keys.add(planEntryKey(entry))) { "Duplicate descriptor entry '${planEntryKey(entry)}' in '${plan.platformPrefix}'" }
        val ownRecord = verdicts.pluginRecords.get(entry.mainModule)
        // The own section declares no leaf of a published variant, see `DescriptorResidueClasses.ownsHome`.
        val ownLabel = if (entry.published) null else ownRecord?.descriptorTargets?.get(entry.variant)
        val shared = crossHalfDescriptorPackages.sharedDeclaration(entry)
        check(ownLabel == null || shared == null) { "Conflicting descriptor declarations for '${planEntryKey(entry)}'" }
        // A divergent product reads its product package. A baseline product reads the plugin's own leaf, or the plugin
        // package when the own package declares none.
        val declaration = crossHalfDescriptorPackages.productDeclaration(plan.platformPrefix, entry) ?: when {
          ownLabel != null -> DistDescriptorDeclaration(ownLabel, entry)
          else -> checkNotNull(shared) { "No descriptor declaration for '${planEntryKey(entry)}'" }
        }
        declaration.requireUnchanged(entry)
        declarationsByLabel.putIfAbsent(declaration.label, declaration)?.requireUnchanged(entry)
        entries.add(OwnedDescriptorDeclaration(entry, declaration, ownRecord))
      }
      check(descriptorDeclarations.put(plan, OwnedDescriptorPlan(plan, entries)) == null) { "Duplicate descriptor plan '${plan.platformPrefix}'" }
    }
  }

  /**
   * Resolves a declaration for the original plan and entry of this owner run.
   *
   * A reader calls [requireDescriptorDeclarationsUnchanged] once before its first read. A check here, per read, is
   * quadratic in the number of entries.
   */
  fun descriptorDeclaration(plan: PluginDescriptorPlan, entry: PluginDescriptorEntry): DistDescriptorDeclaration {
    val original = requireNotNull(descriptorDeclarations.get(plan)) { "The descriptor plan belongs to another owner run" }
    val owned = requireNotNull(original.entries.singleOrNull { it.entry === entry }) { "The descriptor entry does not belong to this plan" }
    return owned.declaration
  }

  /** Validates the original plans, entries, and target records before a consumer reads cached descriptor declarations. */
  fun requireDescriptorDeclarationsUnchanged() {
    check(descriptorPlans.size == originalDescriptorPlans.size && descriptorPlans.indices.all { descriptorPlans[it] === originalDescriptorPlans[it] }) {
      "The descriptor plans changed after their declarations"
    }
    for (plan in originalDescriptorPlans) {
      val original = descriptorDeclarations.getValue(plan)
      original.requireUnchanged(plan)
      for (record in original.entries) {
        record.declaration.requireUnchanged(record.entry)
        val current = verdicts.pluginRecords.get(record.entry.mainModule)
        check(current === record.ownRecord && current?.descriptorTargets == record.ownTargets) {
          "The descriptor record for '${planEntryKey(record.entry)}' changed after its declaration"
        }
      }
    }
  }

  private class OwnedDescriptorPlan(
    plan: PluginDescriptorPlan,
    val entries: List<OwnedDescriptorDeclaration>,
  ) {
    private val platformPrefix = plan.platformPrefix

    fun requireUnchanged(plan: PluginDescriptorPlan) {
      check(plan.platformPrefix == platformPrefix &&
            plan.plugins.size == entries.size && plan.plugins.indices.all { plan.plugins[it] === entries[it].entry }) {
        "The descriptor plan '$platformPrefix' changed after its declarations"
      }
    }
  }

  private class OwnedDescriptorDeclaration(
    val entry: PluginDescriptorEntry,
    val declaration: DistDescriptorDeclaration,
    val ownRecord: DevSectionRecord?,
  ) {
    val ownTargets: Map<String, String>? = ownRecord?.descriptorTargets?.toMap()
  }

  /** The load lines each stated module needs in its package, keyed by module and sorted. */
  val loadStatements: Map<String, List<LoadStatement>>
    get() = Collections.unmodifiableMap(sectionLoadStatements)

  /** A read-only snapshot for the content-set generator. Registration does not change rendered sections. */
  val pluginPlanRecords: Map<DistPluginPlanKey, DistPluginPlanRecord>
    get() = Collections.unmodifiableMap(LinkedHashMap(completedPluginPlans))

  /** The registered record of [key], or `null`. Unlike [pluginPlanRecords], it copies no map. */
  fun pluginPlanRecord(key: DistPluginPlanKey): DistPluginPlanRecord? = completedPluginPlans.get(key)

  /** The folded plans, one entry per product and plugin. Bound once, after every plan is registered. */
  val pluginPlanEntries: List<DistPluginPlanEntry>
    get() = checkNotNull(boundPluginPlanEntries) { "The plugin plan entries are not bound yet" }

  /**
   * The `ij_plugin` conformance of every plugin that a baseline product plans, keyed by main module and sorted, see
   * [checkIjPluginConformance].
   */
  val ijPluginConformance: Map<String, IjPluginConformance>
    get() {
      check(boundPluginPlanEntries != null) { "The ij_plugin conformance is known after the plugin plan entries are bound" }
      return Collections.unmodifiableMap(ijPluginConformances)
    }

  /**
   * The body of the `dev <main module>` section of every plugin that states content or a descriptor, keyed by main module.
   * A plugin whose component is its `ij_plugin` target has no body, see [pluginComponentLabel].
   */
  val devSections: Map<String, String>
    get() {
      check(boundPluginPlanEntries != null) { "The dev sections render after the plugin plan entries are bound" }
      return Collections.unmodifiableMap(renderedDevSections)
    }

  /**
   * Binds the folded entries, classifies each plugin's packaging, and renders every dev section.
   *
   * A plugin is simple in every product or in none. The first product of the baseline residue class decides, unless a
   * product keeps the plan file: then the plugin is simple in no product. The plugin's own section states the packaging
   * of the deciding product. Another product that packs the plugin differently states
   * its own packaging in its product package, see [DescriptorResidueClasses]. This applies inside the baseline class too:
   * a frontend product can read the baseline leaf and reuse no backend content module. The frontend filter of a product
   * without an embedded frontend packs a content module into the main jar that another product packs into a jar of its
   * own. Such a product keeps the plan file, so the plugin is complex in every product. The product mode changes no
   * packaging: a frontend product packs the plugin as its monolith does, and `dev_plugin` places no jar of a module the
   * mode refuses.
   */
  fun bindPluginPlanEntries(entries: List<DistPluginPlanEntry>) {
    check(boundPluginPlanEntries == null) { "The plugin plan entries are already bound" }
    val expectedKeys = entries.flatMapTo(HashSet()) { entry -> entry.records.keys.map(entry::key) }
    check(expectedKeys == completedPluginPlans.keys) { "The folded entries do not cover the registered plans" }
    boundPluginPlanEntries = java.util.List.copyOf(entries)
    // The first product of the baseline class, in product order, decides whether the plugin is simple, and a product
    // that keeps the plan file makes it complex. Every other product follows that tier. A product that packs the simple plugin differently states its own `dev_plugin` in a
    // product package, and products that pack alike share it, see `devPluginPackageProduct`. A plugin that keeps the
    // plan file gets a chain class for each differing plan text instead, see `renderGeneratedDistPluginExecutions`.
    val rank = half.splitProducts.withIndex().associate { (index, product) -> product to index }
    // A published variant keeps its plan file and has no component of a tier, so it decides no packaging.
    val ordered = entries.filter { !it.published }.sortedBy { rank.get(it.product) ?: Int.MAX_VALUE }
    val decidedPlugins = HashSet<String>()
    val classified = ordered.map { entry ->
      val draft = pendingSections.get(entry.mainModule)
      // A plugin without a neutral descriptor entry has no residue classes. Treat every product as baseline so the
      // first pass still decides packaging; non-neutral plans stay on the plan file. When some products plan a neutral
      // variant and others plan only per-platform variants, only products that plan the neutral variant can be baseline.
      val neutralClasses = residueClasses.get(entry.mainModule)
      val baseline = neutralClasses == null || (neutralClasses.plans(entry.product) && neutralClasses.isBaseline(entry.product))
      val decidesSection = baseline && decidedPlugins.add(entry.mainModule)
      val packaging = classifySimplePluginPackaging(
        entry = entry,
        descriptorInput = distDescriptorInputId(entry.mainModule),
        contentModuleNames = draft?.contentModuleNames.orEmpty(),
        ownDescriptorDeclared = verdicts.ownDescriptorTarget(entry.mainModule, "") != null,
        contentModuleJarModules = verdicts.contentModuleJarLabels.keys,
        decidesSection = decidesSection,
        refusedContentModules = draft?.refusedContentModules.orEmpty(),
        index = index,
        relocatedModules = relocatedContentModuleJarCalls.keys,
        explicitContentModuleJarModules = contentModuleJarCalls.keys,
        contentModuleJarLabel = ::contentModuleJarLabel,
      )
      ClassifiedPluginPlanEntry(entry = entry, decidesSection = decidesSection, packaging = packaging)
    }
    val byPlugin = TreeMap<String, DistSimplePackaging?>()
    for ((entry, decidesSection, packaging) in classified) {
      if (decidesSection) {
        byPlugin.put(entry.mainModule, packaging)
      }
    }
    for ((entry, _, packaging) in classified) {
      if (packaging == null && entry.mainModule in byPlugin) {
        byPlugin.put(entry.mainModule, null)
      }
    }
    for ((entry, _, packaging) in classified) {
      check(entry.mainModule in byPlugin) { "Plugin '${entry.mainModule}' has no entry of a baseline product" }
      val first = byPlugin.get(entry.mainModule) ?: continue
      if (packaging == null || packagingDifference(first, packaging) == null) continue
      check(divergentPackagings.put(divergentPackagingKey(entry.mainModule, entry.product), packaging) == null) {
        "Two plans of '${entry.product}' pack '${entry.mainModule}'"
      }
    }
    simplePackagings.putAll(byPlugin)
    bindIjPluginComponents(entries = ordered, packagings = byPlugin)
    for ((mainModule, draft) in pendingSections) {
      if (mainModule in ijPluginComponents) {
        continue
      }
      renderedDevSections.put(mainModule, draft.render(simplePackagings.get(mainModule)).body)
    }
    renderedResourceFilegroups.putAll(renderResourceFilegroups())
  }

  /**
   * Checks the `ij_plugin` conformance of every plugin of [packagings], and takes the `ij_plugin` target as the component
   * of each conforming plugin outside [ijPluginComponentHoldOuts]. Such a plugin renders no section, and its plans name
   * no resource statement, see [selectIjPluginComponents].
   */
  private fun bindIjPluginComponents(entries: List<DistPluginPlanEntry>, packagings: Map<String, DistSimplePackaging?>) {
    val productsByPlugin = entries.groupBy(keySelector = { it.mainModule }, valueTransform = { it.product })
    val libraryJars = libraryJarFileNames(index.targets)
    val moduleFacts = DistIjPluginModuleFacts()
    for ((mainModule, packaging) in packagings) {
      val productPackages = if (packaging == null || mainModule !in residueClasses) {
        emptyList()
      }
      else {
        productsByPlugin.get(mainModule).orEmpty().filter { readsProductPackage(mainModule, it) }
      }
      ijPluginConformances.put(mainModule, checkIjPluginConformance(
        mainModule = mainModule,
        declaration = ijPluginDeclaration(mainModule),
        packaging = packaging,
        section = pendingSections.get(mainModule),
        baseline = residueClasses.get(mainModule)?.baseline,
        foreign = mainModule in foreignSections,
        productPackages = productPackages,
        index = index,
        libraryJars = { libraryTokenJarNames(it, libraryJars) },
        moduleFacts = moduleFacts,
      ))
    }
    ijPluginComponents.putAll(selectIjPluginComponents(ijPluginConformances.values, ijPluginComponentHoldOuts))
    droppedContentModuleJarCalls.addAll(unusedContentModuleJarCalls())
  }

  /**
   * The modules of this half whose `content_module_jar` call only the plugins of [ijPluginComponents] read, sorted.
   *
   * The bridge packs a content module of such a plugin itself, so the call has no reader. A call stays when another
   * plugin plan reuses the jar, or when a product packs the module into its platform. A community module keeps its call,
   * because the community half cannot see the ultimate plugins that reuse the jar. A relocated call stays too.
   */
  private fun unusedContentModuleJarCalls(): Set<String> {
    if (ijPluginComponents.isEmpty()) {
      return emptySet()
    }
    val readers = HashMap<String, MutableSet<String>>()
    for ((key, record) in completedPluginPlans) {
      for (planned in record.plan.selectedPlan().assets) {
        val module = planned.artifact?.module ?: continue
        readers.computeIfAbsent(module) { HashSet() }.add(key.plugin)
      }
    }
    val platformModules = HashSet<String>()
    platformJars.platformJars.flatMapTo(platformModules) { it.members }
    platformJars.platformContentModules.mapTo(platformModules) { it.module }
    val result = TreeSet<String>()
    for (mainModule in ijPluginComponents.keys) {
      for (module in pendingSections.get(mainModule)?.contentModuleNames.orEmpty()) {
        if (module in contentModuleJarCalls && module !in relocatedContentModuleJarCalls && module !in platformModules &&
            index.isCommunity(module) == false && readers.get(module).orEmpty().all { it in ijPluginComponents }) {
          result.add(module)
        }
      }
    }
    return result
  }

  /** [IjPluginModuleFacts] over the descriptors and the `BUILD.bazel` files of this run, each read once. */
  private inner class DistIjPluginModuleFacts : IjPluginModuleFacts {
    private val buildFiles = HashMap<Path, String>()

    override fun hasPackageAttribute(module: String): Boolean? {
      val label = index.conventionalDescriptorLabel(module) ?: return null
      val packagePath = label.substringAfter("//").substringBefore(':')
      val root = if (label.startsWith(COMMUNITY_REPOSITORY_PREFIX)) index.communityRoot else index.projectRoot
      val file = root.resolve(packagePath).resolve(label.substringAfter(':'))
      return if (Files.isRegularFile(file)) hasPackageAttribute(file) else null
    }

    override fun declaration(module: String): IjPluginModuleDeclaration? {
      val packageDir = index.packageDir(module) ?: return null
      val file = packageDir.resolve(BUILD_FILE_NAME).takeIf { Files.isRegularFile(it) } ?: return null
      val isCommunity = index.isCommunity(module) == true
      return readIjPluginModuleDeclaration(module, buildFiles.computeIfAbsent(file) { Files.readString(it) }, packageDir) { label ->
        // A `//pkg` label of a community package names a community package.
        val root = if (label.startsWith(COMMUNITY_REPOSITORY_PREFIX) || isCommunity) index.communityRoot else index.projectRoot
        val directory = root.resolve(label.substringAfter("//"))
        val other = directory.resolve(BUILD_FILE_NAME)
        if (Files.isRegularFile(other)) buildFiles.computeIfAbsent(other) { Files.readString(it) } to directory else null
      }
    }
  }

  /** The `ij_plugin` target of [mainModule] as its `BUILD.bazel` states it, or `null` when the targets JSON names none. */
  private fun ijPluginDeclaration(mainModule: String): IjPluginDeclaration? {
    val label = index.targets.pluginDistributionTargets.get(mainModule)?.target ?: return null
    val buildFile = index.packageDir(mainModule)?.resolve(BUILD_FILE_NAME)?.takeIf { Files.isRegularFile(it) }
    return readIjPluginDeclaration(label = label, mainModule = mainModule, buildFile = buildFile?.let(Files::readString).orEmpty())
  }

  /**
   * The component label of the simple plugin of [packaging] for [product]: the `ij_plugin` target of a plugin of
   * [selectIjPluginComponents], else its `dev_plugin`, see [devPluginLabel]. The label is in the recorded form.
   */
  fun pluginComponentLabel(packaging: DistSimplePackaging, product: String): String {
    return ijPluginComponents.get(packaging.mainModule) ?: devPluginLabel(packaging, product)
  }

  /** Whether the component of [mainModule] is its `ij_plugin` target, see [pluginComponentLabel]. */
  fun isIjPluginComponent(mainModule: String): Boolean = ijPluginComponents.containsKey(mainModule)

  /** The main modules of the plugins whose component is their `ij_plugin` target, sorted. */
  val ijPluginComponentModules: Set<String>
    get() {
      check(boundPluginPlanEntries != null) { "The ij_plugin components are known after the plugin plan entries are bound" }
      return Collections.unmodifiableSet(ijPluginComponents.keys)
    }

  /**
   * The resource statements of every package a plan names, keyed by the module whose section carries them.
   *
   * The plan of every registered plugin takes part, whatever its tier. A plugin whose component is its `ij_plugin`
   * target takes no part, because it has no `dev` section to read them. A complex plugin's chain reads the inputs through
   * its plan file, and a simple plugin's `dev_plugin` reads them through its `files`, so both need the same statements.
   */
  private fun renderResourceFilegroups(): Map<String, String> {
    val statements = DistResourceStatements()
    for ((absolutePackage, packageRelativePath) in halfStatements.resourceDirectories) {
      statements.addDirectory(absolutePackage = absolutePackage, packageRelativePath = packageRelativePath, requester = "the ${half.name} asset binder")
    }
    for ((key, record) in completedPluginPlans) {
      if (key.plugin in ijPluginComponents) {
        continue
      }
      statements.addPlanInputs(plugin = key.plugin, inputs = record.plan.requiredRawInputs)
    }
    for ((plugin, sources) in registrySourceTrees) {
      for ((_, absolutePackage, _, packageRelativePath) in sources) {
        statements.addDirectory(absolutePackage = absolutePackage, packageRelativePath = packageRelativePath, requester = plugin)
      }
    }
    resourceStatements = statements
    return statements.render(index)
  }

  /** Whether a plan names a resource filegroup or an exported resource file that the section of [module] declares. */
  fun ownsResourceFilegroup(module: String): Boolean = renderedResourceFilegroups.containsKey(module)

  /** The resource statements of every package a plan names, see [renderResourceFilegroups]. */
  private val renderedResourceStatements: DistResourceStatements
    get() = checkNotNull(resourceStatements) { "The resource statements render after the plugin plan entries are bound" }

  /**
   * What the half that renders second reads of this half, see [DistUpstreamHalf]. [productClasses],
   * [ownPackagePlans], [indexProducts] and [moduleSets] come from the plan and the plugin executions over these sections.
   */
  fun upstreamSummary(
    productClasses: Map<String, String>,
    ownPackagePlans: DistOwnPackagePlans,
    moduleSets: List<ModuleSetData>,
  ): DistUpstreamHalf {
    return DistUpstreamHalf(
      halfName = half.name,
      contentModuleJarCalls = contentModuleJarCalls,
      devSections = devSections,
      resourceStatements = renderedResourceStatements,
      productClasses = productClasses,
      ownPackagePlans = ownPackagePlans,
      moduleSets = moduleSets,
    )
  }

  /**
   * Fails when a plan of this run names a resource filegroup or an exported file of a community package that
   * [upstream] does not declare. The ultimate half writes no community section, so the community half must declare
   * every such statement. The message names the package, the missing statements and the layouts that need them.
   */
  fun requireResourcesDeclaredBy(upstream: DistUpstreamHalf) {
    val own = renderedResourceStatements
    val declared = upstream.resourceStatements
    val missing = TreeMap<String, List<String>>()
    for (absolutePackage in own.packages) {
      val owner = index.modulesInPackage(absolutePackage).firstOrNull() ?: continue
      if (index.isCommunity(owner) != true) continue
      val gaps = own.missingIn(declared, absolutePackage)
      if (gaps.isNotEmpty()) missing.put(absolutePackage, gaps)
    }
    check(missing.isEmpty()) {
      missing.entries.joinToString(
        prefix = "The ${half.name} half needs resource statements of community packages that the ${upstream.halfName} half does not declare:\n",
        separator = "\n",
      ) { (absolutePackage, gaps) -> "$absolutePackage: $gaps, for the layouts ${own.requesters(absolutePackage)}" }
    }
  }

  /**
   * The label of the `content_module_jar` target of [module] as the plans of this run name it: a label of the product
   * package for a relocated call, see [relocatedContentModuleJarCalls], and the label of the own package otherwise.
   */
  fun contentModuleJarLabel(module: String): String? {
    return verdicts.contentModuleJarLabels.get(module)?.label ?: index.contentModuleJarLabel(module, dependentIsCommunity = index.planPackageIsCommunity)
  }

  /**
   * Binds the rendered plugin executions to the sections, once, before the first [sectionBody] read.
   *
   * The `dev` section of a complex plugin holds its own `dist_complex_plugin` calls after the `dist_plugin`
   * call, and its package loads the macro in the spelling of its half. The `dev` section of a community complex plugin
   * exports its plan files with `exports_files` when a call in the product package reads one. A call in the product package is not
   * bound here: the plan generator writes it into the product package, see [CrossHalfDescriptorPackages].
   */
  fun bindPluginExecutions(rendering: DistPluginExecutionRendering) {
    check(boundPluginPlanEntries != null) { "The plugin executions bind after the plugin plan entries" }
    check(!pluginExecutionsBound) { "The plugin executions are already bound" }
    for ((mainModule, call) in rendering.calls) {
      check(simplePackaging(mainModule) == null) { "Plugin '$mainModule' has a simple packaging and a complex plugin call" }
      val text = call.sectionText ?: continue
      val isCommunity = index.isCommunity(mainModule) ?: error("Plugin '$mainModule' has no Bazel package, so its section cannot hold a call")
      pluginExecutionCalls.put(mainModule, text)
      val loads = sectionLoadStatements.computeIfAbsent(mainModule) { ArrayList() }
      // A package loads each macro file in the spelling of its half.
      fun macroFile(file: String): String = index.respellLibraryLabel(file, dependentIsCommunity = isCommunity)
      val devPluginSymbols = buildList {
        if ("dev_plugin(" in text) add("dev_plugin")
        if ("dev_plugin_platforms(" in text) add("dev_plugin_platforms")
      }
      if (devPluginSymbols.isNotEmpty()) {
        loads.add(LoadStatement(macroFile(DEV_PLUGIN_RULE), devPluginSymbols))
      }
    }
    pluginExecutionsBound = true
  }

  /**
   * Binds the `dist_plugin_products` calls of the run, by main module and sorted, see [renderPluginProducts].
   *
   * The call of a plugin is in the `products` section of its package. The ultimate half cannot write the package of a
   * community plugin, so [foreignPluginProducts] gives these calls.
   */
  fun bindPluginProducts(calls: Map<String, String>) {
    check(pluginProductCalls == null) { "The plugin products are already bound" }
    pluginProductCalls = calls
  }

  /** Whether the package of the plugin [module] belongs to the other half, so its section cannot have its products. */
  fun isForeignPlugin(module: String): Boolean = !half.writesCommunityPackages && index.isCommunity(module) == true

  /** The bound `dist_plugin_products` calls of the plugins of the other half. */
  fun foreignPluginProducts(): Map<String, String> = boundPluginProducts().filterKeys(::isForeignPlugin)

  /** The bound `dist_plugin_products` calls of the plugins of this half. */
  fun ownPluginProducts(): Map<String, String> = boundPluginProducts().filterKeys { !isForeignPlugin(it) }

  private fun boundPluginProducts(): Map<String, String> = checkNotNull(pluginProductCalls) { "The plugin products are not bound yet" }

  /**
   * Whether the section of [module] holds a statement that only this half states: a target of the binder of [half] or a
   * frontend root descriptor jar.
   */
  fun ownsHalfStatements(module: String): Boolean {
    return halfStatements.statements.get(module).orEmpty().isNotEmpty() ||
           module == half.embeddedFrontend?.descriptorModule && frontendRootDescriptorJars.isNotEmpty()
  }

  /** Whether the section of [module] holds `dev_plugin` / `dev_plugin_platforms` calls. */
  fun ownsPluginExecution(module: String): Boolean {
    check(pluginExecutionsBound) { "The plugin executions are not bound yet" }
    return pluginExecutionCalls.containsKey(module)
  }

  /**
   * The simple packaging of [mainModule] that its own section states, or `null` for a plugin that keeps its plan file.
   * The products of the baseline residue class read it; a divergent product reads [simplePackaging] with its name.
   */
  fun simplePackaging(mainModule: String): DistSimplePackaging? {
    check(boundPluginPlanEntries != null) { "The plugin plan entries are not bound yet" }
    return simplePackagings.get(mainModule)
  }

  /**
   * The simple packaging of [mainModule] for [product]: the one its product package states when the product packs the
   * plugin differently from the first product of the baseline class, else the one of its own section. `null` for a
   * plugin that keeps its plan file.
   */
  fun simplePackaging(mainModule: String, product: String): DistSimplePackaging? {
    val baseline = simplePackaging(mainModule) ?: return null
    return divergentPackagings.get(divergentPackagingKey(mainModule, product)) ?: baseline
  }

  /** The residue classes of the neutral entry of [mainModule], which is the entry a simple plugin's `dev_plugin` reads. */
  fun neutralResidueClasses(mainModule: String): DescriptorResidueClasses {
    return checkNotNull(residueClasses.get(mainModule)) { "Plugin '$mainModule' has no neutral descriptor entry" }
  }

  /**
   * The `dev_plugin` label of a simple plugin for [product], in the ultimate spelling the component index uses.
   *
   * A product that reads another descriptor leaf or packs the plugin differently reads a product package, see
   * [devPluginPackageProduct]. That package states the product's packaging over the leaf of the product's class.
   */
  fun devPluginLabel(packaging: DistSimplePackaging, product: String): String {
    val name = "${packaging.mainModule}$DEV_PLUGIN_TARGET_SUFFIX"
    if (readsProductPackage(packaging.mainModule, product)) {
      return crossHalfPackageLabel(mainModule = packaging.mainModule, product = devPluginPackageProduct(packaging.mainModule, product), name = name)
    }
    if (packaging.crossHalf) {
      return crossHalfPackageLabel(mainModule = packaging.mainModule, product = null, name = name)
    }
    val prefix = index.bazelPackagePrefix(packaging.mainModule) ?: error("Plugin '${packaging.mainModule}' has no Bazel package prefix")
    return "$prefix:$name"
  }

  /**
   * Whether [product] reads the `dev_plugin` of [mainModule] from a product package: it is outside the baseline residue
   * class, so it reads another leaf, or it packs the plugin differently from the first product of the baseline class.
   */
  fun readsProductPackage(mainModule: String, product: String): Boolean {
    return !neutralResidueClasses(mainModule).isBaseline(product) || divergentPackagings.containsKey(divergentPackagingKey(mainModule, product))
  }

  /**
   * The product whose product package holds the `dev_plugin` of [mainModule] for [product], which [readsProductPackage].
   *
   * That is the first product in product order that reads the same descriptor leaf and packs the plugin alike, so one
   * target serves them all, as a divergent class shares its home ([DescriptorResidueClasses.home]).
   */
  fun devPluginPackageProduct(mainModule: String, product: String): String {
    val classes = neutralResidueClasses(mainModule)
    val leafHome = classes.home(product)
    val packaging = checkNotNull(simplePackaging(mainModule, product)) { "Plugin '$mainModule' has no simple packaging for '$product'" }
    for (candidate in half.splitProducts) {
      if (candidate == product) return product
      if (!classes.plans(candidate) || classes.home(candidate) != leafHome) continue
      val other = checkNotNull(simplePackaging(mainModule, candidate)) { "Plugin '$mainModule' has no simple packaging for '$candidate'" }
      if (packagingDifference(other, packaging) == null) return candidate
    }
    return product
  }

  /**
   * Computes one private plan from the original layout and fully bound execution facts, and registers nothing.
   * The owner supplies the index and canonical recipes from its own rendering run.
   * A distribution must use its operating system's built-in libc enum so the retained variant cannot change.
   * A complete [preparationRecipe] must match every selected preparation. A null recipe retains an inert record.
   * The generator computes the plans of different plugins beside each other, then registers each one with
   * [registerPluginPlan] after it binds all callback inputs.
   *
   * The plan itself belongs to a plan unit, see [PluginPlanUnitKey]. The first product of a unit computes it, and every
   * other product of the unit reads it. The record stays per product, over the product's own layout. A run with
   * `verifyPlanUnits` computes the plan of every request too, and fails when it differs from the plan of its unit.
   */
  fun computePluginPlan(
    product: String,
    layout: PluginLayout,
    project: JpsProject,
    descriptorFacts: PluginSymbolicDescriptorFacts,
    preparationFacts: PluginSymbolicPreparationFacts,
    variant: PluginSymbolicVariant,
    catalogueFacts: DistPluginCatalogueFacts,
    nativePolicy: PluginSymbolicNativePolicy?,
    preparationRecipe: DevPluginPreparationRecipe? = null,
    preparationRecipeFactory: ((DistPluginBuildPlan) -> DevPluginPreparationRecipe)? = null,
  ): DistPluginPlanRecord {
    require(product.isNotBlank()) { "A plugin plan requires a product identity" }
    val originalLayout = DistPluginOriginalLayout(layout)
    variant.distribution?.let { distribution ->
      val supportedLibc = when (distribution.os) {
        OsFamily.MACOS -> distribution.libcImpl is MacLibcImpl
        OsFamily.WINDOWS -> distribution.libcImpl is WindowsLibcImpl
        OsFamily.LINUX -> distribution.libcImpl is LinuxLibcImpl
        OsFamily.OHOS -> distribution.libcImpl is OhosLibcImpl
      }
      require(supportedLibc) { "Plugin variant '${variant.id}' requires a built-in libc implementation for ${distribution.os}" }
    }
    val inputs = projectInputs.computeIfAbsent(project) { DistProjectInputs(it, index) }
    fun computePlan(): DistPluginBuildPlan {
      return snapshotDistPluginPlan(computeDistPluginBuildPlan(
        layout = layout,
        project = project,
        index = index,
        descriptorFacts = descriptorFacts,
        preparationFacts = preparationFacts,
        variant = variant,
        catalogueFacts = catalogueFacts,
        nativePolicy = nativePolicy,
        canonicalOwnerIndex = canonicalOwnerIndex,
        projectInputs = inputs,
      ))
    }
    val key = PluginPlanUnitKey(
      layout = planUnitLayoutKey(layout),
      project = project,
      descriptorFacts = descriptorFacts,
      preparationFacts = preparationFacts,
      variant = variant,
      catalogueFacts = catalogueFacts,
      nativePolicy = nativePolicy,
    )
    val plan = planUnits.computeIfAbsent(key) { lazy(::computePlan) }.value
    if (verifyPlanUnits) {
      check(hasSameBuildPlan(plan, computePlan())) {
        "The plan unit of '${layout.mainModule}' on '${variant.id}' differs from the plan of '$product'. The unit key misses an input."
      }
    }
    originalLayout.requireUnchanged(layout)
    require(preparationRecipe == null || preparationRecipeFactory == null) {
      "A plugin plan must declare one preparation recipe source"
    }
    val selectedRecipe = preparationRecipeFactory?.invoke(plan) ?: preparationRecipe
    return DistPluginPlanRecord(variant, plan, selectedRecipe, originalLayout)
  }

  /**
   * Registers [record] under [key]. A repeated graph returns the existing record. A conflicting graph changes no record.
   */
  fun registerPluginPlan(key: DistPluginPlanKey, record: DistPluginPlanRecord): DistPluginPlanRecord {
    val previous = completedPluginPlans.get(key)
    check(previous == null || previous.hasSameGraph(record)) { "Conflicting plugin plan for $key" }
    if (previous != null) {
      previous.requireSameOriginalLayoutState(record)
      return previous
    }
    completedPluginPlans.put(key, record)
    return record
  }

  /**
   * The body of the `dev <module>` section of [module], or `null` when the module states nothing.
   *
   * The call comes first, then the resource filegroup, then the plugin section, then the `dist_complex_plugin`
   * calls of an ultimate complex plugin or the plan file exports of a community one. The statements of the half follow,
   * and the frontend root descriptor jars of the embedded descriptor module come last. One blank line separates the
   * statements, as `BuildFile.render` separates targets. [bindPluginExecutions] runs before the first read.
   */
  fun sectionBody(module: String): String? {
    check(pluginExecutionsBound) { "The dev sections render after the plugin executions are bound" }
    val call = contentModuleJarCalls.get(module)?.takeIf { module !in droppedContentModuleJarCalls }
    val filegroup = renderedResourceFilegroups.get(module)
    val section = devSections.get(module)
    val complexPluginCalls = pluginExecutionCalls.get(module)
    val frontendRootDescriptors = frontendRootDescriptorJars.takeIf { module == half.embeddedFrontend?.descriptorModule && it.isNotEmpty() }
      ?.joinToString("\n") { it.render() }
    val statements = buildList {
      addAll(listOfNotNull(call, filegroup, section, complexPluginCalls))
      addAll(halfStatements.statements.get(module).orEmpty())
      frontendRootDescriptors?.let(::add)
    }
    if (statements.isEmpty()) {
      return null
    }
    return statements.joinToString(separator = "\n\n") { it.trim() }
  }

  companion object {
    /**
     * The sections of [inputs]. A plugin of [foreignSections] declares no own leaf.
     *
     * [foreignSections] names the community plugins whose community `dev` section states another leaf or packaging
     * than this run. Only the ultimate half names any, see [foreignCommunitySections]. The run writes the leaf and the
     * `dev_plugin` of such a plugin into the product package of the plugin.
     *
     * [reuse] is a fold of the same [inputs]. A plugin outside [foreignSections] reads its plans from [reuse], see
     * [registerGeneratedDistPluginPlans]. The records of the other plugins are equal in both folds, so their plan
     * inputs are equal too.
     */
    fun fold(inputs: DistSectionInputs, foreignSections: Set<String>, reuse: DistBuildSections?): DistBuildSections {
      require(reuse == null || reuse.descriptorPlans === inputs.descriptorPlans) { "A fold reuses only a fold of the same inputs" }
      return buildSpan("dev sections: fold") { foldSpan ->
        foldSpan.setAttribute("foreignSections", foreignSections.size.toLong())
        val pluginRecords = TreeMap<String, DevSectionRecord>()
        for ((mainModule, outcome) in inputs.sectionOutcomes) {
          // The ultimate half cannot reuse the community section of a foreign plugin, so the plugin declares no leaf of
          // its own here. Its leaf and its `dev_plugin` go to the product package, see `collectCrossHalfDescriptorPackages`.
          pluginRecords.put(mainModule, if (mainModule in foreignSections) DevSectionRecord(descriptorTargets = emptyMap()) else outcome.record)
        }
        val verdicts = DistToolVerdicts(
          contentModuleJarLabels = inputs.contentModuleJarLabels,
          pluginRecords = pluginRecords,
          population = inputs.population,
          frontendRootDescriptorJars = inputs.frontendRootDescriptorJars,
        )
        val index = inputs.index
        val crossHalfDescriptorPackages = buildSpan("dev sections: cross-half descriptor packages") {
          collectCrossHalfDescriptorPackages(
            verdicts = verdicts,
            classes = inputs.residueClasses,
            planLabel = index::planLabel,
            conventionalLabel = index::conventionalDescriptorLabel,
            moduleLabel = index::planModuleLabel,
            half = inputs.half,
          )
        }
        val result = DistBuildSections(
          contentModuleJarCalls = inputs.contentModuleJarCalls,
          pendingSections = inputs.pendingSections,
          sectionLoadStatements = inputs.copyLoadStatements(),
          verdicts = verdicts,
          descriptorPlans = inputs.descriptorPlans,
          residueClasses = inputs.residueClasses,
          crossHalfDescriptorPackages = crossHalfDescriptorPackages,
          platformJars = inputs.platformJars,
          pluginRequests = inputs.pluginRequests,
          index = index,
          half = inputs.half,
          halfStatements = inputs.halfStatements,
          frontendRootDescriptorJars = inputs.renderedFrontendRootDescriptorJars,
          verifyPlanUnits = inputs.verifyPlanUnits,
          relocatedContentModuleJarCalls = inputs.relocatedContentModuleJarCalls,
          registrySourceTrees = inputs.registrySourceTrees,
          updatePluginModules = inputs.updatePluginModules,
          foreignSections = foreignSections,
          hasPackageAttribute = inputs.hasPackageAttribute,
        )
        buildSpan("dev sections: register plugin plans") { span ->
          val reusedGroups = registerGeneratedDistPluginPlans(
            owner = result,
            outputProvider = inputs.outputProvider,
            layoutBindings = inputs.layoutBindings,
            hasPackageAttribute = inputs.hasPackageAttribute,
            reuse = reuse,
            recomputed = foreignSections,
          )
          span.setAttribute("requests", inputs.pluginRequests.size.toLong())
          span.setAttribute("planUnits", result.planUnitCount.toLong())
          span.setAttribute("reusedGroups", reusedGroups.toLong())
        }
        result
      }
    }

    internal fun create(
      pendingSections: Map<String, PendingDevSection>,
      verdicts: DistToolVerdicts,
      descriptorPlans: List<PluginDescriptorPlan>,
      residueClasses: Map<String, DescriptorResidueClasses>,
      crossHalfDescriptorPackages: CrossHalfDescriptorPackages,
      index: DistBazelIndex,
      half: DistHalf,
    ): DistBuildSections {
      return DistBuildSections(
        contentModuleJarCalls = emptyMap(),
        pendingSections = pendingSections,
        sectionLoadStatements = TreeMap(),
        verdicts = verdicts,
        descriptorPlans = descriptorPlans,
        residueClasses = residueClasses,
        crossHalfDescriptorPackages = crossHalfDescriptorPackages,
        platformJars = DistPlatformJars(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
        pluginRequests = emptyList(),
        index = index,
        half = half,
        halfStatements = DistHalfSectionStatements(),
        frontendRootDescriptorJars = emptyList(),
        verifyPlanUnits = false,
      )
    }
  }
}

/**
 * The inputs of the `dev` sections of one half that no set of foreign plugins changes, computed once, see
 * [DistBuildSections.fold].
 *
 * The ultimate half folds them twice. Both folds read the same [descriptorPlans] and the same entries, so the descriptor
 * declarations of both owners key the same objects. [sectionOutcomes] holds the draft and the record of every plugin
 * with a Bazel package, keyed by main module, in the order of [PluginPackingDerivation.plugins]. A registry layout
 * outside the population that no request plans has no outcome. [pendingSections] holds the drafts, sorted. [loadStatements] holds the load lines of
 * every stated module, the draft loads included, before a fold binds its plugin executions. [layoutBindings] holds the bindings of every request, keyed by request.
 */
internal class DistSectionInputs private constructor(
  @JvmField val outputProvider: ModuleOutputProvider,
  @JvmField val half: DistHalf,
  @JvmField val index: DistBazelIndex,
  @JvmField val verifyPlanUnits: Boolean,
  @JvmField val pluginRequests: List<DistPluginRequest>,
  @JvmField val layoutBindings: Map<DistPluginPlanKey, DistPluginLayoutBindings>,
  @JvmField val hasPackageAttribute: (Path) -> Boolean,
  @JvmField val halfStatements: DistHalfSectionStatements,
  @JvmField val registrySourceTrees: Map<String, List<DeclaredResourceSource>>,
  @JvmField val descriptorPlans: List<PluginDescriptorPlan>,
  @JvmField val residueClasses: Map<String, DescriptorResidueClasses>,
  @JvmField val contentModuleJarCalls: Map<String, String>,
  @JvmField val relocatedContentModuleJarCalls: Map<String, String>,
  @JvmField val contentModuleJarLabels: Map<String, DistModuleJarArtifact>,
  private val loadStatements: Map<String, List<LoadStatement>>,
  @JvmField val sectionOutcomes: Map<String, DevSectionOutcome>,
  @JvmField val pendingSections: Map<String, PendingDevSection>,
  @JvmField val platformJars: DistPlatformJars,
  @JvmField val population: Set<String>,
  @JvmField val frontendRootDescriptorJars: Map<String, String>,
  @JvmField val renderedFrontendRootDescriptorJars: List<Target>,
  /** The planned update plugins of each updater product, without the hold-outs, see [DistHalf.updatePluginModules]. */
  @JvmField val updatePluginModules: Map<String, List<String>> = emptyMap(),
) {
  /** A copy of [loadStatements] that a fold owns. [DistBuildSections.bindPluginExecutions] adds the loads of its calls. */
  fun copyLoadStatements(): TreeMap<String, MutableList<LoadStatement>> {
    val result = TreeMap<String, MutableList<LoadStatement>>()
    for ((module, loads) in loadStatements) {
      result.put(module, ArrayList(loads))
    }
    return result
  }

  companion object {
    /**
     * Computes the inputs of the `content_module_jar` calls and the `dev` sections of every module the converter
     * writes them for.
     *
     * [derivation] is the one [derivePluginPackings] result of the run, so a plugin has one
     * [com.intellij.platform.buildScripts.pluginModelTool.DerivedPluginPacking] here and in the plugin table.
     * The labels come from `build/bazel-targets.json` through [sourceIndex]. The descriptor half reads the plan
     * entries [collectPluginDescriptorPlans] builds for the split products over [walk], which is the one descriptor
     * walk of the run. [files] answers the `build` skip marker of a module. [half] is the half of the run, and
     * [testPlugins] are the Product DSL test plugins that a run-configuration module can name.
     *
     * A module the JSON does not place writes no `BUILD.bazel` section, so it is not in any map. The plan reads the
     * same computation through [DistBuildSections.verdicts], so the plan and the sections state one label per target.
     *
     * Every descriptor entry states the refusals of every stated mode. The community half plans every plugin of its
     * population and every layout of its registry that no split product composes, in the registry tier, see
     * [enumerateRegistryDistPluginRequests]. A plugin without an explicit layout gets an automatic layout. A registry
     * layout that the layout bindings reject prints one census line and renders no section. [upstream] is the upstream
     * summary of the community half, which the ultimate half reads. A `content_module_jar` call of a community module
     * that differs from the one of [upstream] goes to the product package, see
     * [DistBuildSections.relocatedContentModuleJarCalls].
     */
    fun compute(
      outputProvider: ModuleOutputProvider,
      bundledPluginModulesResolver: BundledPluginModulesResolver,
      products: List<DiscoveredProduct>,
      walk: DescriptorWalk,
      derivation: PluginPackingDerivation,
      sourceIndex: DistBazelIndex,
      files: DistBuildFiles,
      half: DistHalf,
      testPlugins: List<TestPluginSpec>,
      verifyPlanUnits: Boolean = false,
      upstream: DistUpstreamHalf? = null,
    ): DistSectionInputs {
      val index = snapshotDistBazelIndex(sourceIndex)

      // Every rejection site stops the run, for a bundled and an additional plugin alike. The run-configuration reader
      // rejects a module the project does not have or that has no plugin descriptor. The request enumeration rejects a
      // module without a layout or a platform variant. The layout bindings reject an undeclared callback or resource.
      // The descriptor plan rejects a layout fact that is code. A registry request that the layout bindings reject does
      // not stop the run. A plugin that only the update set names does not stop it at once: each stage collects its
      // refusal, and the run fails once at the end, see `DistUpdateRefusals`.
      val additionalModulesByProduct = derivation.runConfigurations.modulesByProduct
      val refusals = DistUpdateRefusals()
      val allPluginRequests = buildSpan("dev sections: plugin requests") { span ->
        // Only the community half has registry plugins. A plugin that a split product bundles or names keeps that tier.
        val composedRequests = enumerateGeneratedDistPluginRequests(
          products = products,
          outputProvider = outputProvider,
          bundledPluginModulesResolver = bundledPluginModulesResolver,
          additionalModulesByProduct = additionalModulesByProduct,
          half = half,
          testPlugins = testPlugins,
          contextPluginModules = derivation.contextPluginModules,
          updatePluginModules = derivation.updatePluginModules,
          refusals = refusals,
        )
        val registryPlugins = if (half.writesCommunityPackages) {
          val testPluginModules = if (testPlugins.isEmpty()) {
            emptySet()
          }
          else {
            resolveDistTestPlugins(derivation.population + derivation.registryLayouts, testPlugins, outputProvider).keys
          }
          distRegistryPlugins(
            population = derivation.population,
            registryLayouts = derivation.registryLayouts,
            composed = composedRequests.mapTo(HashSet()) { it.layout.mainModule },
            isPlaced = { index.location(it) != null },
            findModule = outputProvider::findModule,
            testPluginModules = testPluginModules,
          )
        }
        else {
          emptyList()
        }
        val registryRequests = if (registryPlugins.isEmpty()) {
          emptyList()
        }
        else {
          val productsByName = LinkedHashMap<String, ProductProperties>(products.size)
          for (product in products) {
            val properties = product.properties as? ProductProperties ?: continue
            productsByName.put(product.name, properties)
          }
          enumerateRegistryDistPluginRequests(
            registryPlugins = registryPlugins,
            productOrder = half.splitProducts,
            productsByName = productsByName,
          )
        }
        (if (registryRequests.isEmpty()) composedRequests else composedRequests + registryRequests)
          .also { span.setAttribute("count", it.size.toLong()) }
      }
      printUpdateCensus(half = half, products = products, derivation = derivation, refusals = refusals)
      fun testPluginsByProduct(requests: List<DistPluginRequest>): Map<String, Map<String, TestPluginSpec>> {
        return requests.groupBy(DistPluginRequest::product).mapValues { (_, ofProduct) ->
          val result = LinkedHashMap<String, TestPluginSpec>()
          for (request in ofProduct) {
            val testPlugin = request.testPlugin ?: continue
            val previous = result.putIfAbsent(request.layout.mainModule, testPlugin)
            check(previous == null || previous == testPlugin) {
              "Plugin '${request.layout.mainModule}' has different Product DSL test-plugin specifications"
            }
          }
          result
        }
      }

      // Before the layout bindings, because a layout that embeds the frontend names the descriptor action of its home.
      val embeddedFrontend = half.embeddedFrontend
      val embeddedClasses = if (embeddedFrontend == null) {
        NoDistEmbeddedFrontendClasses
      }
      else {
        buildSpan("dev sections: embedded descriptor classes") {
          embeddedFrontend.collectClasses(
            products = products,
            embeddingProducts = products.filter {
              it.name in half.splitProducts && (it.properties as? ProductProperties)?.embeddedFrontendProperties != null
            }.mapTo(HashSet()) { it.name },
            productOrder = half.splitProducts,
            outputProvider = outputProvider,
          )
        }
      }

      val layoutBindings = buildSpan("dev sections: layout bindings") { span ->
        bindGeneratedDistPluginLayouts(
          requests = allPluginRequests,
          index = index,
          outputProvider = outputProvider,
          half = half,
          tolerated = { it.tier == DistPluginTier.REGISTRY },
          refusals = refusals,
        ).also { span.setAttribute("count", it.bindings.size.toLong()) }
      }
      for ((mainModule, reason) in layoutBindings.dropped) {
        println("registry layout $mainModule is not planned: $reason")
      }
      val boundRequests = allPluginRequests.filter {
        it.layout.mainModule !in layoutBindings.dropped && !refusals.isRefused(it.product, it.layout.mainModule)
      }
      val unfilteredPlans = buildSpan("dev sections: descriptor plans") {
        collectPluginDescriptorPlans(
          walk = walk,
          index = index,
          outputProvider = outputProvider,
          products = products,
          requestLayoutsByProduct = boundRequests.groupBy(DistPluginRequest::product).mapValues { (_, ofProduct) ->
            val seen = Collections.newSetFromMap(IdentityHashMap<PluginLayout, Boolean>())
            ofProduct.mapNotNull { request -> if (seen.add(request.layout)) request.layout else null }
          },
          testPluginsByProduct = testPluginsByProduct(boundRequests),
          half = half,
          embeddedClasses = embeddedClasses,
          updateOnlyByProduct = boundRequests.filter { it.updateOnly }.groupBy(DistPluginRequest::product).mapValues { (_, ofProduct) ->
            ofProduct.mapTo(HashSet()) { it.layout.mainModule }
          },
          refusals = refusals,
          publishedLayoutsByProduct = boundRequests.filter { it.published }.groupBy(DistPluginRequest::product).mapValues { (_, ofProduct) ->
            ofProduct.mapTo(Collections.newSetFromMap(IdentityHashMap())) { it.layout }
          },
        )
      }
      // A refused update plugin and a hold-out leave before the residue classes, so neither renders a plan file.
      val holdOuts = updatePluginHoldOuts(half)
      fun leaves(product: String, mainModule: String): Boolean {
        return refusals.isRefused(product, mainModule) || holdOuts.get(product)?.containsKey(mainModule) == true
      }
      val pluginRequests = boundRequests.filter { !leaves(it.product, it.layout.mainModule) }
      val plans = unfilteredPlans.map { plan ->
        if (plan.plugins.none { leaves(plan.platformPrefix, it.mainModule) }) {
          plan
        }
        else {
          PluginDescriptorPlan(
            platformPrefix = plan.platformPrefix,
            mode = plan.mode,
            plugins = plan.plugins.filter { !leaves(plan.platformPrefix, it.mainModule) },
            productDescriptor = plan.productDescriptor,
            embeddedProductDescriptor = plan.embeddedProductDescriptor,
            moduleSets = plan.moduleSets,
          )
        }
      }
      if (half.writesCommunityPackages) {
        // A registry request without an explicit layout of its product has the automatic layout.
        val registryRequests = pluginRequests.filter { it.tier == DistPluginTier.REGISTRY }
        val automatic = registryRequests.filter { request ->
          request.properties.productLayout.pluginLayouts.value.none { it === request.layout }
        }
        println(
          "${half.name} half: ${registryRequests.mapTo(HashSet()) { it.layout.mainModule }.size} registry plugins get a request, " +
          "${automatic.mapTo(HashSet()) { it.layout.mainModule }.size} of them with an automatic layout"
        )
      }
      // A registry layout outside the population that no kept request plans renders no section and has no record.
      val planned = pluginRequests.mapTo(HashSet()) { it.layout.mainModule }
      val unplannedRegistryLayouts = derivation.registryLayouts.filterTo(HashSet()) { it !in derivation.population && it !in planned }
      val halfStatements = half.assetBinder.sectionStatements(pluginRequests, index)
      val registrySourceTrees = if (index.planPackageIsCommunity) {
        collectRegistrySourceTrees(products = products, index = index, outputProvider = outputProvider, half = half)
      }
      else {
        emptyMap()
      }

      val candidacy = buildSpan("dev sections: content module jar candidacy") {
        deriveContentModuleJarCandidacy(
          pluginCandidacies = derivation.plugins.map { it.packing.candidacy },
          contentVetoes = collectContentVetoModules(products),
          platform = derivation.platformJars,
        )
      }
      files.preload(candidacy.candidates.keys.mapNotNullTo(LinkedHashSet(), files::buildFile))
      val statements = ContentModuleJarStatements(
        candidacy = candidacy,
        outputProvider = outputProvider,
        index = index,
        isBuildSectionSkipped = files::isBuildSectionSkipped,
      )
      val contentModuleJarCalls = TreeMap<String, String>()
      val relocatedCalls = TreeMap<String, String>()
      val contentModuleJarLabels = TreeMap<String, DistModuleJarArtifact>()
      val loadStatements = TreeMap<String, MutableList<LoadStatement>>()
      for ((module, loads) in halfStatements.loadStatements) {
        loadStatements.computeIfAbsent(module) { ArrayList() }.addAll(loads)
      }
      buildSpan("dev sections: content module jar calls") {
        for (module in statements.modules) {
          val jar = checkNotNull(statements.computeJar(module))
          val label = if (jar.isTrivial) {
            // Trivial modules need no explicit `content_module_jar` target: `content_module_jar_aspect` packs them
            // directly from their `jvm_library` target.
            index.dependencyLabel(module = module, dependentIsCommunity = index.planPackageIsCommunity)
            ?: error("Module '$module' has no dependency label")
          }
          else {
            val call = statements.renderFor(module) ?: continue
            contentModuleJarCalls.put(module, call)
            loadStatements.computeIfAbsent(module) { ArrayList() }.add(statements.loadStatement(module))
            // The ultimate half reuses the call of the community half when the texts are equal. It writes any other call of
            // a community module into its product package, see `relocatedContentModuleJarCall`.
            val relocated = isRelocatedContentModuleJarCall(module, call, upstream?.contentModuleJarCalls, index)
            if (upstream != null && relocated) {
              val reason = if (upstream.contentModuleJarCalls.containsKey(module)) "the community half states another call" else "the community half states no call"
              println("relocated the content_module_jar call of $module: $reason")
              relocatedCalls.put(module, relocatedContentModuleJarCall(module, jar, index))
            }
            // As a plan package of this pass writes it, which is the spelling the plan files of the pass need.
            if (relocated) {
              relocatedContentModuleJarLabel(module)
            }
            else {
              index.contentModuleJarLabel(module = module, dependentIsCommunity = index.planPackageIsCommunity)
              ?: error("Module '$module' gets a content_module_jar call and has no label")
            }
          }
          contentModuleJarLabels.put(module, DistModuleJarArtifact(
            label = label,
            canonicalArtifact = ReusableJarArtifact(module = module, recipe = snapshotDistJarRecipe(jar.recipe)),
          ))
        }
      }

      // The section of a plugin states the baseline entry of every variant. A divergent product's entry renders into
      // its product package instead, see `collectCrossHalfDescriptorPackages`.
      val residueClasses = buildSpan("dev sections: descriptor residue classes") {
        computeDescriptorResidueClasses(plans = plans, productOrder = half.splitProducts)
      }
      val descriptorEntries = HashMap<String, MutableList<PluginDescriptorEntry>>()
      for (classes in residueClasses.values) {
        if (!classes.ownsHome) continue
        val leaf = classes.baseline
        descriptorEntries.computeIfAbsent(leaf.mainModule) { ArrayList() }.add(leaf)
      }
      val pendingSections = TreeMap<String, PendingDevSection>()
      val sectionOutcomes = LinkedHashMap<String, DevSectionOutcome>()
      buildSpan("dev sections: plugin sections") {
        val sectionPlugins = derivation.plugins.filter { plugin ->
          index.location(plugin.mainModule) != null && plugin.mainModule !in unplannedRegistryLayouts
        }
        // Phase one computes the sections beside each other. Phase two merges them, prints the warnings and throws
        // the first failure in plugin order.
        val computedSections = sectionPlugins.mapConcurrent { plugin ->
          val warnings = DevSectionWarnings()
          try {
            val outcome = computeDevSection(
              mainModule = plugin.mainModule,
              packing = plugin.packing,
              descriptorEntries = descriptorEntries.get(plugin.mainModule).orEmpty(),
              index = index,
              outputProvider = outputProvider,
              warn = warnings,
            )
            ComputedDevSection(outcome = outcome, failure = null, warnings = warnings)
          }
          catch (e: RuntimeException) {
            ComputedDevSection(outcome = null, failure = e, warnings = warnings)
          }
        }
        for ((plugin, computed) in sectionPlugins.zip(computedSections)) {
          val mainModule = plugin.mainModule
          computed.warnings.flush()
          computed.failure?.let { throw it }
          val outcome = checkNotNull(computed.outcome)
          check(sectionOutcomes.put(mainModule, outcome) == null) { "Duplicate plugin declaration '$mainModule'" }
          val draft = outcome.draft ?: continue
          pendingSections.put(mainModule, draft)
          loadStatements.computeIfAbsent(mainModule) { ArrayList() }.addAll(draft.loadStatements)
        }
      }
      refusals.check(holdOuts = holdOuts, updatePluginModules = derivation.updatePluginModules)
      return DistSectionInputs(
        outputProvider = outputProvider,
        half = half,
        index = index,
        verifyPlanUnits = verifyPlanUnits,
        pluginRequests = java.util.List.copyOf(pluginRequests),
        layoutBindings = layoutBindings.bindings,
        hasPackageAttribute = walk.collector::hasPackageAttribute,
        halfStatements = halfStatements,
        registrySourceTrees = registrySourceTrees,
        descriptorPlans = plans,
        residueClasses = residueClasses,
        contentModuleJarCalls = Collections.unmodifiableMap(contentModuleJarCalls),
        relocatedContentModuleJarCalls = Collections.unmodifiableMap(relocatedCalls),
        contentModuleJarLabels = Collections.unmodifiableMap(contentModuleJarLabels),
        loadStatements = loadStatements,
        sectionOutcomes = Collections.unmodifiableMap(sectionOutcomes),
        pendingSections = Collections.unmodifiableMap(pendingSections),
        platformJars = derivation.platformJars,
        population = derivation.population,
        frontendRootDescriptorJars = embeddedClasses.frontendRootDescriptorJars(),
        renderedFrontendRootDescriptorJars = embeddedClasses.renderFrontendRootDescriptorJars(),
        updatePluginModules = derivation.updatePluginModules.mapValues { (product, modules) ->
          modules.filter { holdOuts.get(product)?.containsKey(it) != true }
        },
      )
    }
  }
}

/** The hold-outs of each updater product of [half], keyed by product, see [SplitDistribution.updatePluginHoldOuts]. */
private fun updatePluginHoldOuts(half: DistHalf): Map<String, Map<String, String>> {
  val result = LinkedHashMap<String, Map<String, String>>()
  for ((product, distribution) in half.splitDistributions) {
    if (distribution.updatePlugins != DistUpdatePlugins.NONE) {
      result.put(product, distribution.updatePluginHoldOuts)
    }
  }
  return result
}

/**
 * Prints one census line for each updater product of [half]: the published rows of its mode, the bundled rows, the
 * update plugins that the `additional` tier already held, the new ones, the hold-outs, the refusals of the enumeration
 * and the configured plugins whose layout the published layout replaces.
 */
private fun printUpdateCensus(half: DistHalf, products: List<DiscoveredProduct>, derivation: PluginPackingDerivation, refusals: DistUpdateRefusals) {
  for ((product, modules) in derivation.updatePluginModules) {
    val distribution = half.splitDistributions.getValue(product)
    val properties = products.first { it.name == product }.properties as ProductProperties
    val rows = updatePluginRows(distribution.updatePlugins, properties, publishedRowsByProduct(derivation.platformJars).get(product).orEmpty())
    val configured = LinkedHashSet(half.extraPluginModules(product, derivation.contextPluginModules).orEmpty())
    configured.addAll(derivation.runConfigurations.modulesByProduct.get(product).orEmpty())
    val already = modules.filter(configured::contains)
    val layoutChanged = already.filter { module ->
      val bundled = getPluginLayoutsByJpsModuleNames(listOf(module), properties.productLayout).toList()
      val published = getPluginLayoutsByJpsModuleNames(listOf(module), properties.productLayout, toPublish = true).toList()
      bundled.map { it.bundlingRestrictions } != published.map { it.bundlingRestrictions }
    }
    println(
      "update plugins of $product (${distribution.updatePlugins}): ${rows.size} rows, ${rows.size - modules.size} bundled, " +
      "${already.size} already additional, ${modules.size - already.size} new, ${distribution.updatePluginHoldOuts.size} held out, " +
      "${refusals.refused(product).size} refused by the enumeration; layout changed: $layoutChanged"
    )
  }
}

/** The section outcome or the failure of one plugin, with the warnings of its computation. */
private class ComputedDevSection(
  @JvmField val outcome: DevSectionOutcome?,
  @JvmField val failure: RuntimeException?,
  @JvmField val warnings: DevSectionWarnings,
)

/**
 * The warnings of one plugin section. They are kept until [flush] prints them in their order.
 * After [flush], a warning is printed at once.
 */
private class DevSectionWarnings : (String) -> Unit {
  private var kept: ArrayList<String>? = ArrayList()

  override fun invoke(line: String) {
    val lines = kept
    if (lines == null) {
      println(line)
    }
    else {
      lines.add(line)
    }
  }

  fun flush() {
    checkNotNull(kept) { "The warnings are already printed" }.forEach(::println)
    kept = null
  }
}

/** The key of a product's own packaging: the plugin and the product, which together name its product package. */
private fun divergentPackagingKey(mainModule: String, product: String): String = "$mainModule/$product"

/**
 * One folded entry with its classification. [decidesSection] says whether [entry]'s product is the first product of the
 * baseline residue class, whose packaging the plugin's own section states.
 */
private data class ClassifiedPluginPlanEntry(
  @JvmField val entry: DistPluginPlanEntry,
  @JvmField val decidesSection: Boolean,
  @JvmField val packaging: DistSimplePackaging?,
)

/** The first packaging fact that differs between two classifications of one plugin, or `null` when they agree. */
private fun packagingDifference(first: DistSimplePackaging, second: DistSimplePackaging): String? {
  val facts = listOf<Triple<String, Any?, Any?>>(
    Triple("mainModule", first.mainModule, second.mainModule),
    Triple("pluginDirectory", first.pluginDirectory, second.pluginDirectory),
    Triple("jars", first.jars, second.jars),
    Triple("moduleJarPaths", first.moduleJarPaths, second.moduleJarPaths),
    Triple("reusedModules", first.reusedModules, second.reusedModules),
    Triple("crossHalf", first.crossHalf, second.crossHalf),
    Triple("contentModuleJarLabels", first.contentModuleJarLabels, second.contentModuleJarLabels),
    Triple("classpathJars", first.classpathJars, second.classpathJars),
    Triple("files", first.files, second.files),
    Triple("filePrefixes", first.filePrefixes, second.filePrefixes),
    Triple("executables", first.executables, second.executables),
    Triple("treeFiles", first.treeFiles, second.treeFiles),
  )
  val (name, a, b) = facts.firstOrNull { (_, a, b) -> a != b } ?: return null
  return "$name: $a vs $b"
}

/** The name suffix of a `dev_plugin` target. `dist_plugin.bzl` derives the same name for a plugin's own section. */
internal const val DEV_PLUGIN_TARGET_SUFFIX: String = "_dev_plugin"

/** The `.bzl` file that exports `dist_complex_plugin`. The `dev` section of an ultimate complex plugin loads it. */

/** The `.bzl` file that exports `dev_plugin`. A product package loads it for a simple plugin. */
internal const val DEV_PLUGIN_RULE: String = "@community//platform/build-scripts/bazel-rules:dev_plugin.bzl"

/** The `.bzl` file that exports `dist_plugin`. The `dev` section of a plugin loads it in the spelling of its half. */
internal const val DIST_PLUGIN_RULE: String = "@community//platform/build-scripts/bazel-rules:dist_plugin.bzl"

/** The `.bzl` file that exports `dist_plugin_descriptor`. A product package loads it for a cross-half descriptor leaf. */
internal const val DIST_PLUGIN_DESCRIPTOR_RULE: String = "@community//platform/build-scripts/bazel-rules:dist_plugin_descriptor.bzl"

/**
 * The `.bzl` file that exports `dist_embedded_product_descriptor`. The `dev` section of the plugin that embeds the
 * frontend loads it.
 */
internal const val DIST_EMBEDDED_PRODUCT_DESCRIPTOR_RULE: String =
  "@community//platform/build-scripts/bazel-rules:dist_embedded_product_descriptor.bzl"

/** The `.bzl` file that exports `dist_frontend_application_info` for the helper of a divergent product that embeds the frontend. */
internal const val DIST_FRONTEND_APPLICATION_INFO_RULE: String =
  "@community//platform/build-scripts/bazel-rules:dist_frontend_application_info.bzl"

/**
 * The directory of the product packages, one per plugin, and of one class package per divergent (plugin, product).
 * `distCrossHalfDescriptorPackage.kt` writes them.
 */
internal const val CROSS_HALF_PACKAGE_ROOT: String = "build/dist-descriptors"

/**
 * The community plugins that [ultimate] plans and whose `dev` section differs from the one of [upstream], sorted.
 *
 * The community half writes every community section. The ultimate half reuses the leaf and the `dev_plugin` of such a section when it renders the same body. Both halves
 * state the refusals of every stated mode, so the whole bodies compare. The community half plans every layout of its
 * registry that it can bind. A registry layout that it cannot bind has no community section, so it is in the result.
 */
internal fun foreignCommunitySections(upstream: DistUpstreamHalf, ultimate: DistBuildSections): Set<String> {
  val planned = ultimate.pluginPlanEntries.mapTo(TreeSet()) { it.mainModule }.filter { ultimate.index.isCommunity(it) == true }
  return divergentDevSections(plugins = planned, sections = ultimate.devSections, otherSections = upstream.devSections)
}

/** The plugins of [plugins] whose section body in [sections] differs from the one in [otherSections], sorted. A missing body is `null`. */
internal fun divergentDevSections(plugins: Collection<String>, sections: Map<String, String>, otherSections: Map<String, String>): Set<String> {
  return plugins.filterTo(TreeSet()) { sections.get(it) != otherSections.get(it) }
}

/**
 * Whether the ultimate half writes the `content_module_jar` call [call] of [module] into its product package. That is
 * the case for a community module when [upstreamCalls], the calls of the community half, state no call or another text
 * for it. `null` [upstreamCalls] says that no community result is read, and then no call moves.
 */
internal fun isRelocatedContentModuleJarCall(module: String, call: String, upstreamCalls: Map<String, String>?, index: DistBazelIndex): Boolean {
  return upstreamCalls != null && index.isCommunity(module) == true && upstreamCalls.get(module) != call
}

/** The package of the `content_module_jar` calls that the ultimate half relocates, relative to the monorepo root. */
internal const val DIST_CONTENT_MODULE_JARS_PACKAGE: String = "build/dist-content-module-jars"

/** The name of the relocated `content_module_jar` target of [module]. The JPS name keeps two modules of one target name apart. */
private fun relocatedContentModuleJarTargetName(module: String): String = module + "_content_module_jar"

/** The label of the relocated `content_module_jar` target of [module], see [DIST_CONTENT_MODULE_JARS_PACKAGE]. */
internal fun relocatedContentModuleJarLabel(module: String): String {
  return "//$DIST_CONTENT_MODULE_JARS_PACKAGE:${relocatedContentModuleJarTargetName(module)}"
}

/**
 * The `content_module_jar` call of the community module [module] in the product package of the ultimate half.
 *
 * [jar] spells its labels for the package of the module, so this call spells each `//` label as `@community//`. The
 * call names the module by its full label and states the name, because the macro derives the name from the target of
 * the module, and two modules of one target name share the package.
 */
internal fun relocatedContentModuleJarCall(module: String, jar: ContentModuleJarTarget, index: DistBazelIndex): String {
  val location = checkNotNull(index.location(module)) { "Module '$module' has no Bazel package, so it gets no call" }
  check(location.half == RepositoryHalf.COMMUNITY) { "Only the call of a community module moves to $DIST_CONTENT_MODULE_JARS_PACKAGE: '$module'" }
  fun respell(label: String): String = if (label.startsWith("//")) "@community$label" else label
  val target = Target("content_module_jar")
  target.option("name", relocatedContentModuleJarTargetName(module))
  if (jar.libraryTargetLabels.isNotEmpty()) {
    target.option("libraries", jar.libraryTargetLabels.map(::respell).unsorted())
  }
  target.option("module", "${location.absolutePackage}:${location.targetName}")
  if (jar.modulesAfter.isNotEmpty()) {
    target.option("modules_after", jar.modulesAfter.map(::respell).unsorted())
  }
  if (jar.modulesBefore.isNotEmpty()) {
    target.option("modules_before", jar.modulesBefore.map(::respell).unsorted())
  }
  jar.nativeLib?.let { target.option("native_lib", it) }
  jar.nativeLibDir?.let { target.option("native_lib_dir", it) }
  return target.render()
}

/**
 * The `BUILD.bazel` of [DIST_CONTENT_MODULE_JARS_PACKAGE] over [calls], keyed by module, or `null` when no call is
 * relocated.
 */
internal fun renderRelocatedContentModuleJarPackage(calls: Map<String, String>, half: DistHalf): String? {
  if (calls.isEmpty()) {
    return null
  }
  return buildString {
    append(half.generatedByHeader)
    append("#\n")
    append("# The `content_module_jar` calls of the community modules that the ultimate products pack differently from the\n")
    append("# community products. The community half writes the call of the community products in the package of the module.\n")
    append("\n")
    append("load(\"@community").append(CONTENT_MODULE_JAR_BZL).append("\", \"content_module_jar\")\n")
    for (module in calls.keys.sorted()) {
      append("\n")
      append(calls.getValue(module))
    }
  }
}

/**
 * The source trees that the layouts of the registry of [half] declare with `withDistSourceTree`, keyed by main module
 * and sorted. The registry is the plugin layouts of the split products of [half], planned or not.
 *
 * A target of another layout reads such a tree, and a glob cannot cross a package, so the half of the package declares
 * its filegroup. A tree that breaks the resource rule stops the run, see [DistResourceSources].
 */
internal fun collectRegistrySourceTrees(
  products: List<DiscoveredProduct>,
  index: DistBazelIndex,
  outputProvider: ModuleOutputProvider,
  half: DistHalf,
): Map<String, List<DeclaredResourceSource>> {
  val resources = DistResourceSources(index, outputProvider)
  val result = TreeMap<String, List<DeclaredResourceSource>>()
  for ((product, _, productProperties) in products) {
    if (product !in half.splitDistributions) continue
    val properties = productProperties as? ProductProperties ?: continue
    for (layout in properties.productLayout.pluginLayouts.value) {
      if (layout.distSourceTrees.isEmpty() || layout.mainModule in result) continue
      result.put(layout.mainModule, layout.distSourceTrees.map { tree ->
        resources.declaredResourceSource(mainModule = layout.mainModule, moduleName = tree.moduleName, resourcePath = tree.path)
      })
    }
  }
  return result
}

/**
 * The inputs of one plugin plan that are not the same for the whole run.
 *
 * Products that pack a plugin alike give equal keys, so the plan of the plugin is computed once for all of them. The
 * product itself is no input: a plan reads it only to require that it is set. [layout] is [planUnitLayoutKey], because
 * each product holds its own layout objects. The facts are values, so equal facts of two products give one key.
 */
private data class PluginPlanUnitKey(
  @JvmField val layout: Any?,
  @JvmField val project: JpsProject,
  @JvmField val descriptorFacts: PluginSymbolicDescriptorFacts,
  @JvmField val preparationFacts: PluginSymbolicPreparationFacts,
  @JvmField val variant: PluginSymbolicVariant,
  @JvmField val catalogueFacts: DistPluginCatalogueFacts,
  @JvmField val nativePolicy: PluginSymbolicNativePolicy?,
)

/** Whether two plans state the same graph, which is what a plan unit must give every product of the unit. */
private fun hasSameBuildPlan(a: DistPluginBuildPlan, b: DistPluginBuildPlan): Boolean {
  return a.projection == b.projection &&
         a.catalogue == b.catalogue &&
         a.requiredRawInputs == b.requiredRawInputs &&
         a.requiredLibraries == b.requiredLibraries &&
         a.reusableArtifacts == b.reusableArtifacts
}

/**
 * Writes the `dev <module>` section of every placed module into its `BUILD.bazel`, through a deferred writer.
 *
 * The result holds every visited file, the unchanged ones included, so the generation summary can state how many
 * files it covers. [finish][DistPlanCompute.finish] writes or reports the changed files.
 *
 * [writesPackage] answers whether the run writes the package of a directory relative to [projectRoot], the root of the
 * half of the run, see [DistHalf.ownsPackage]. The run leaves the file of another package alone.
 */
internal fun writeDistBuildSectionFiles(
  projectRoot: Path,
  sections: DistBuildSections,
  index: DistBazelIndex,
  files: DistBuildFiles,
  writesPackage: (String) -> Boolean = { true },
): DistPlanCompute {
  val updater = DeferredFileUpdater(projectRoot)
  val results = writeDistBuildSections(
    projectRoot = projectRoot,
    sections = sections,
    index = index,
    files = files,
    updater = updater,
    writesPackage = writesPackage,
  )
  return DistPlanCompute(updater = updater, files = results)
}

/**
 * Edits the `dev <module>` and the `products <module>` section of every module [index] places, one `BUILD.bazel` at a time.
 *
 * A module with a section body gets its section stated. A module without one gets a stale section removed, and so does
 * a module the JSON no longer places. A module whose file carries the `dev` skip marker is left alone. The load lines follow the converter's rule, see
 * [DistBuildFileEditor.result]. A package whose `BUILD.bazel` does not exist is reported and skipped: the converter
 * creates the file, and the tool only edits it.
 */
private fun writeDistBuildSections(
  projectRoot: Path,
  sections: DistBuildSections,
  index: DistBazelIndex,
  files: DistBuildFiles,
  updater: DeferredFileUpdater,
  writesPackage: (String) -> Boolean,
): List<DistPlanFileResult> {
  val modulesByFile = TreeMap<Path, MutableList<String>>()
  for (module in index.targets.modules.keys) {
    val file = files.buildFile(module) ?: continue
    modulesByFile.computeIfAbsent(file) { ArrayList() }.add(module)
  }
  // The other half writes the sections of its packages. A statement that only this half states cannot sit there.
  for ((file, modules) in modulesByFile.entries.toList()) {
    val relativePath = projectRoot.relativize(file).invariantSeparatorsPathString
    if (writesPackage(relativePath.substringBeforeLast('/', missingDelimiterValue = ""))) {
      continue
    }
    val owners = modules.filter(sections::ownsHalfStatements).sorted()
    check(owners.isEmpty()) { "The ${sections.half.name} half cannot write $relativePath, and the sections of $owners need its statements there" }
    modulesByFile.remove(file)
  }

  val pluginProducts = sections.ownPluginProducts()
  val unplacedPlugins = pluginProducts.keys - modulesByFile.values.flatten().toSet()
  check(unplacedPlugins.isEmpty()) { "The plugins $unplacedPlugins have no package that the ${sections.half.name} half writes" }
  checkPluginModulesAreListed(projectRoot, pluginProducts.keys)

  files.preload(modulesByFile.keys)
  val results = ArrayList<DistPlanFileResult>(modulesByFile.size)
  for ((file, modules) in modulesByFile) {
    val relativePath = projectRoot.relativize(file).invariantSeparatorsPathString
    val editor = files.editor(file)
    if (editor == null) {
      val owners = modules.filter(sections::ownsResourceFilegroup).sorted()
      check(owners.isEmpty()) { "$relativePath does not exist, and a plan names the resource filegroup of $owners" }
      val complexPlugins = modules.filter(sections::ownsPluginExecution).sorted()
      check(complexPlugins.isEmpty()) { "$relativePath does not exist, and the complex plugins $complexPlugins state their calls or plan files in it" }
      val plugins = modules.filter(pluginProducts::containsKey).sorted()
      check(plugins.isEmpty()) { "$relativePath does not exist, and it states the products of the plugins $plugins" }
      println("WARN: $relativePath does not exist, so the dev sections of ${modules.sorted()} are not written")
      continue
    }
    val loadSymbols = HashMap<String, MutableSet<String>>()
    for (module in modules.sorted()) {
      val products = pluginProducts.get(module)
      if (products == null) {
        editor.removeSection("$PRODUCTS_SECTION_PREFIX$module")
      }
      else {
        editor.setSection(sectionName = "$PRODUCTS_SECTION_PREFIX$module", body = products)
        val macroFile = index.respellLibraryLabel(DIST_PLUGIN_PRODUCTS_RULE, dependentIsCommunity = sections.half.writesCommunityPackages)
        loadSymbols.computeIfAbsent(macroFile) { HashSet() }.add("dist_plugin_products")
      }
      val sectionName = "dev $module"
      if (editor.isSectionSkipped(sectionName)) {
        check(!sections.ownsResourceFilegroup(module)) { "The section `$sectionName` is skipped, and a plan names its resource filegroup" }
        check(!sections.ownsPluginExecution(module)) { "The section `$sectionName` is skipped, and the complex plugin states its calls or plan files in it" }
        continue
      }
      val body = sections.sectionBody(module)
      if (body == null) {
        editor.removeSection(sectionName)
        continue
      }
      editor.setSection(sectionName = sectionName, body = body)
      for ((bzlFile, symbols) in sections.loadStatements.get(module).orEmpty()) {
        loadSymbols.computeIfAbsent(bzlFile) { HashSet() }.addAll(symbols)
      }
    }
    // A module that left the project keeps no section. The converter drops its `build` and `iml` sections, and the tool
    // drops the `dev` one, so a renamed or deleted module leaves no statement behind.
    val placed = modules.toHashSet()
    for (stale in editor.sectionModules(DEV_SECTION_PREFIX).filterNot { it in placed }) {
      editor.removeSection("$DEV_SECTION_PREFIX$stale")
    }
    for (stale in editor.sectionModules(PRODUCTS_SECTION_PREFIX).filterNot { it in placed }) {
      editor.removeSection("$PRODUCTS_SECTION_PREFIX$stale")
    }
    val newContent = editor.result(loadSymbols)
    results.add(DistPlanFileResult(
      relativePath = relativePath,
      status = updater.writeIfChanged(path = file, oldContent = editor.original, newContent = newContent),
    ))
  }
  return results
}

/** The name of the filegroup a plugin names for the `withResource*` directories of a package. `dev_plugin.bzl` reads its files. */
internal const val DIST_RESOURCES_TARGET: String = "dist_resources"

/** The name of the filegroup of one filtered package-relative directory: [DIST_RESOURCES_TARGET], `_`, and the path with `_` for `/`. */
internal fun filteredResourcesTarget(packageRelativePath: String): String {
  return "${DIST_RESOURCES_TARGET}_${packageRelativePath.replace('/', '_')}"
}

/**
 * The package-relative directory a source tree prefix names, or `null` when the prefix is not below the package.
 * [absolutePackage] is `@community//pkg` or `//pkg`; a root package has an empty path.
 */
@ApiStatus.Internal
fun resourceDirectoryBelowPackage(absolutePackage: String, sourceTreePrefix: String): String? {
  val packagePath = absolutePackage.substringAfter("//")
  return when {
    packagePath.isEmpty() -> sourceTreePrefix
    sourceTreePrefix.startsWith("$packagePath/") -> sourceTreePrefix.removePrefix("$packagePath/")
    else -> null
  }
}

/** Whether [id] is the raw input of a `withResource*` declaration: `module-resource:<index>:source`. */
private fun isModuleResourceInputId(id: String): Boolean = id.startsWith("module-resource:") && id.endsWith(":source")

/**
 * The resource statements the plans of one run name, collected per package.
 *
 * A plan names `<package>:dist_resources` for each `withResource*` directory, and the reader takes the files below
 * the prefix of each id. The filegroup globs those directories. A plan names a `withResource*` file by its source-file
 * label, and `exports_files` makes it a public target. So a plan names only what a section declares. The tier of the
 * plugin plays no part: a complex plugin's chain and a simple plugin's `files` read the same labels. A package without
 * a module has no section: it declares its filegroup by hand, and [DistResourceSources] admits a directory of such
 * a package only when the filegroup is there.
 *
 * A directory with exclusions gets a filegroup of its own, see [filteredResourcesTarget]. Its glob leaves the excluded
 * files out, so they are no inputs of the plan, and the plan copies the tree as it is.
 */
internal class DistResourceStatements {
  private val directoriesByPackage = TreeMap<String, TreeSet<String>>()
  private val filteredDirectoriesByPackage = TreeMap<String, TreeMap<String, DevPluginResourceExclusions>>()
  private val filesByPackage = TreeMap<String, TreeSet<String>>()
  private val requestersByPackage = TreeMap<String, TreeSet<String>>()

  /** Every package that a statement of this collection names, `@community//pkg` or `//pkg`, sorted. */
  val packages: Set<String>
    get() = TreeSet<String>().also {
      it.addAll(directoriesByPackage.keys)
      it.addAll(filteredDirectoriesByPackage.keys)
      it.addAll(filesByPackage.keys)
    }

  /** The layouts and the binders that added a statement of [absolutePackage], sorted. */
  fun requesters(absolutePackage: String): Set<String> = requestersByPackage.get(absolutePackage).orEmpty()

  /**
   * The statements of [absolutePackage] that this collection holds and [declared] does not, as text, in the order
   * directories, filtered directories, files. [declared] may spell the package of a community module as `//pkg`.
   */
  fun missingIn(declared: DistResourceStatements, absolutePackage: String): List<String> {
    val declaredPackage = when {
      declared.packages.contains(absolutePackage) -> absolutePackage
      absolutePackage.startsWith(COMMUNITY_REPOSITORY_PREFIX) -> "//" + absolutePackage.removePrefix(COMMUNITY_REPOSITORY_PREFIX)
      else -> absolutePackage
    }
    val result = ArrayList<String>()
    val directories = declared.directoriesByPackage.get(declaredPackage).orEmpty()
    directoriesByPackage.get(absolutePackage).orEmpty().filterNot { it in directories }.mapTo(result) { "directory $it" }
    val filtered = declared.filteredDirectoriesByPackage.get(declaredPackage).orEmpty()
    for ((directory, exclusions) in filteredDirectoriesByPackage.get(absolutePackage).orEmpty()) {
      if (filtered.get(directory) != exclusions) result.add("filtered directory $directory")
    }
    val files = declared.filesByPackage.get(declaredPackage).orEmpty()
    filesByPackage.get(absolutePackage).orEmpty().filterNot { it in files }.mapTo(result) { "file $it" }
    return result
  }

  /** Adds the directory [packageRelativePath] of [absolutePackage] to the package filegroup. [requester] names who needs it. */
  fun addDirectory(absolutePackage: String, packageRelativePath: String, requester: String? = null) {
    directoriesByPackage.computeIfAbsent(absolutePackage) { TreeSet() }.add(packageRelativePath)
    requester?.let { requestersByPackage.computeIfAbsent(absolutePackage) { TreeSet() }.add(it) }
  }

  /** Adds every `withResource*` input of the plan of [plugin]. An input of another kind is not a package resource. */
  fun addPlanInputs(plugin: String, inputs: List<DistPluginRawInput>) {
    for (input in inputs) {
      if (!isModuleResourceInputId(input.id)) {
        continue
      }
      val absolutePackage = input.label.substringBeforeLast(':')
      requestersByPackage.computeIfAbsent(absolutePackage) { TreeSet() }.add(plugin)
      val prefix = input.sourceTreePrefix
      if (prefix == null) {
        filesByPackage.computeIfAbsent(absolutePackage) { TreeSet() }.add(input.label.substringAfterLast(':'))
        continue
      }
      val directory = resourceDirectoryBelowPackage(absolutePackage = absolutePackage, sourceTreePrefix = prefix)
                      ?: error("The source tree '${input.id}' of '$plugin' has the prefix '$prefix' outside its package '$absolutePackage'")
      val exclusions = input.sourceTreeExclusions
      val target = if (exclusions.isEmpty()) DIST_RESOURCES_TARGET else filteredResourcesTarget(directory)
      check(input.label.substringAfterLast(':') == target) {
        "The source tree '${input.id}' of '$plugin' names '${input.label}' instead of the filegroup '$target' of its package"
      }
      if (exclusions.isEmpty()) {
        addDirectory(absolutePackage = absolutePackage, packageRelativePath = directory)
        continue
      }
      val previous = filteredDirectoriesByPackage.computeIfAbsent(absolutePackage) { TreeMap() }.putIfAbsent(directory, exclusions)
      check(previous == null || previous == exclusions) {
        "The directory '$directory' of '$absolutePackage' has two sets of exclusions: $previous and, from '$plugin', $exclusions"
      }
    }
  }

  /**
   * The statements of every package, keyed by the module whose section carries them. A package with two modules gets
   * one set of statements, in the section of its first module by name. A package without a module gets none: its
   * hand-written filegroup serves the directories, and a file of it has no owner.
   */
  fun render(index: DistBazelIndex): Map<String, String> {
    val result = TreeMap<String, String>()
    val packages = TreeSet<String>()
    packages.addAll(directoriesByPackage.keys)
    packages.addAll(filteredDirectoriesByPackage.keys)
    packages.addAll(filesByPackage.keys)
    for (absolutePackage in packages) {
      val owner = index.modulesInPackage(absolutePackage).firstOrNull()
      val filtered = filteredDirectoriesByPackage.get(absolutePackage).orEmpty()
      if (owner == null) {
        check(!filesByPackage.containsKey(absolutePackage)) {
          "The package '$absolutePackage' holds a plugin resource file and has no module, so no dev section can export it"
        }
        check(filtered.isEmpty()) {
          "The package '$absolutePackage' holds a filtered plugin resource directory and has no module, so no dev section can declare its filegroup"
        }
        continue
      }
      val names = filtered.keys.groupBy(::filteredResourcesTarget).filterValues { it.size > 1 }
      check(names.isEmpty()) { "The filtered directories of '$absolutePackage' share a filegroup name: $names" }
      val statements = buildList {
        directoriesByPackage.get(absolutePackage)?.let { add(renderResourceFilegroup(it)) }
        for ((directory, exclusions) in filtered) {
          add(renderFilteredResourceFilegroup(directory, exclusions))
        }
        filesByPackage.get(absolutePackage)?.let { add(renderResourceFileExports(it)) }
      }
      result.put(owner, statements.joinToString(separator = "\n"))
    }
    return result
  }
}

/**
 * The `exports_files` call over the given package-relative files, sorted. A plan names a checkout file by its
 * source-file label, and a source file is a target only when its package exports it or a rule of the package reads it.
 */
@ApiStatus.Internal
fun renderResourceFileExports(files: Collection<String>): String {
  val sorted = files.sorted()
  return buildString {
    appendLine("exports_files(")
    if (sorted.size == 1) {
      appendLine("$INDENT[${quoteStarlarkString(sorted.single())}],")
    }
    else {
      appendLine("$INDENT[")
      for (file in sorted) {
        appendLine("$INDENT$INDENT${quoteStarlarkString(file)},")
      }
      appendLine("$INDENT],")
    }
    appendLine("${INDENT}visibility = [\"//visibility:public\"],")
    appendLine(")")
  }
}

/** The `filegroup` call over the given package-relative directories, sorted, one recursive glob pattern each. */
@ApiStatus.Internal
fun renderResourceFilegroup(directories: Collection<String>): String {
  val target = Target("filegroup")
  target.option("name", DIST_RESOURCES_TARGET)
  target.option("srcs", GlobCall(directories.sorted().map { "$it/**" }))
  target.visibility(arrayOf("//visibility:public"))
  return target.render()
}

/** The `filegroup` call over one package-relative [directory] without the files its [exclusions] leave out. */
@ApiStatus.Internal
fun renderFilteredResourceFilegroup(directory: String, exclusions: DevPluginResourceExclusions): String {
  val target = Target("filegroup")
  target.option("name", filteredResourcesTarget(directory))
  target.option("srcs", GlobCall(listOf("$directory/**"), exclude = exclusions.bazelExcludes(directory)))
  target.visibility(arrayOf("//visibility:public"))
  return target.render()
}
