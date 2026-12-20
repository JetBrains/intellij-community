@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicDescriptorFacts
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicModuleDescriptor
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicNativePolicy
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicPreparationFacts
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicPreparedEffect
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicPreparedSourceManifest
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicVariant
import com.intellij.platform.distributionContent.DistPlatformJars
import com.intellij.platform.productMode.ProductMode
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.dev.DEV_PLUGIN_PREPARATION_FORMAT
import org.jetbrains.intellij.build.dev.DevPluginPreparationOperation
import org.jetbrains.intellij.build.dev.DevPluginPreparationRecipe
import org.jetbrains.intellij.build.dev.DevPluginReference
import org.jetbrains.intellij.build.dev.LayoutAsset
import org.jetbrains.intellij.build.dev.LayoutAssetMapping
import org.jetbrains.intellij.build.dev.LayoutAssetOwner
import org.jetbrains.intellij.build.dev.LayoutAssetPreparation
import org.jetbrains.intellij.build.dev.LayoutAssetTransform
import org.jetbrains.intellij.build.dev.devBuildPathIdentity
import org.jetbrains.intellij.build.dev.devModePluginCandidates
import org.jetbrains.intellij.build.dist.JarSourceRecipe
import org.jetbrains.intellij.build.impl.BundledPluginModulesResolver
import org.jetbrains.intellij.build.impl.LibraryEntriesLayoutPatcher
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS
import org.jetbrains.intellij.build.impl.getLibNameBySourceFile
import org.jetbrains.intellij.build.impl.getPluginLayoutsByJpsModuleNames
import org.jetbrains.intellij.build.isTestModule
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.productLayout.TestPluginSpec
import org.jetbrains.intellij.build.productLayout.discovery.DiscoveredProduct
import org.jetbrains.intellij.build.productLayout.util.getProductionModuleDependencies
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.module.JpsModule
import java.nio.file.Path
import java.util.Collections
import java.util.TreeMap
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap

/**
 * The catalogue ID of the generated descriptor of [mainModule]. The same descriptor serves every platform and every
 * product.
 */
internal fun distDescriptorInputId(mainModule: String): String = "descriptor:$mainModule"

/**
 * Registers every selected plugin from the same Product DSL and descriptor walk as the generated declarations.
 *
 * Each plugin is planned once per platform. When the platform plans agree, one neutral plan with the empty variant
 * replaces them, so the plugin gets one declaration. A plugin with a platform-specific asset keeps one record and one
 * chain per platform. So does a plugin that reuses a natives jar, see [reusesNatives]. The records share one folded
 * plan file when they have one JSON shape.
 *
 * [layoutBindings] holds the bindings of every request of the owner, see [bindGeneratedDistPluginLayouts].
 * [hasPackageAttribute] answers whether a content module descriptor declares a `package`, see [DescriptorCollector.hasPackageAttribute].
 *
 * [reuse] is an owner of the same section inputs with bound entries, see [DistBuildSections.fold]. A `(product,
 * plugin)` group of a plugin outside [recomputed] takes its entry and its records from [reuse]. [recomputed] names the
 * plugins whose own record differs in [owner], so only their plan inputs can differ. Returns the number of reused groups.
 */
internal fun registerGeneratedDistPluginPlans(
  owner: DistBuildSections,
  outputProvider: ModuleOutputProvider,
  layoutBindings: Map<DistPluginPlanKey, DistPluginLayoutBindings>,
  hasPackageAttribute: (Path) -> Boolean,
  reuse: DistBuildSections? = null,
  recomputed: Set<String> = emptySet(),
): Int {
  val reusedEntries = reuse?.pluginPlanEntries?.associateBy { PluginPlanGroupKey(it.product, it.mainModule, it.published) }
  val plans = owner.descriptorPlans.associateBy(PluginDescriptorPlan::platformPrefix)
  val allVariants = owner.pluginRequests.mapTo(LinkedHashSet()) { it.variant.id }
  val requestsByPlugin = LinkedHashMap<PluginPlanGroupKey, MutableList<DistPluginRequest>>()
  for (request in owner.pluginRequests) {
    requestsByPlugin.computeIfAbsent(PluginPlanGroupKey(request.product, request.layout.mainModule, request.published)) { ArrayList() }.add(request)
  }
  // The declarations are checked once, here. Nothing below changes a plan or a record, and a check per request is
  // quadratic in the number of entries.
  owner.requireDescriptorDeclarationsUnchanged()
  val facts = PluginPlanFacts(owner.platformJars, hasPackageAttribute)

  // Phase one computes the records of every plugin beside each other. It reads the owner and writes nothing to it.
  // Phase two registers the records in request order, so the owner holds them in the order a sequential run produced.
  val outcomes = requestsByPlugin.entries.toList().mapConcurrent { (group, requests) ->
    val reused = if (reusedEntries == null || group.mainModule in recomputed) {
      null
    }
    else {
      checkNotNull(reusedEntries.get(group)) { "The reused owner has no plan of '${group.mainModule}' for '${group.product}'" }
    }
    if (reused != null) {
      return@mapConcurrent reusedPluginPlanGroup(reused)
    }
    computePluginPlanGroup(
      owner = owner,
      outputProvider = outputProvider,
      plans = plans,
      allVariants = allVariants,
      layoutBindings = layoutBindings,
      facts = facts,
      requests = requests,
    )
  }
  val failures = ArrayList<String>()
  val entries = ArrayList<DistPluginPlanEntry>()
  for (outcome in outcomes) {
    val failure = outcome.failure
    if (failure != null) {
      failures.add(failure)
      continue
    }
    for ((key, record) in outcome.records) {
      owner.registerPluginPlan(key, record)
    }
    entries.add(checkNotNull(outcome.entry))
  }
  check(failures.isEmpty()) {
    "Cannot generate ${failures.size} of ${requestsByPlugin.size} dev-plugin plans:\n" + failures.joinToString("\n")
  }
  checkPluginNativeTrees(entries)
  owner.bindPluginPlanEntries(entries)
  return if (reusedEntries == null) 0 else requestsByPlugin.keys.count { it.mainModule !in recomputed }
}

/** The identity of one plan group: a plugin of a product, and whether the group holds its published variant. */
private data class PluginPlanGroupKey(val product: String, val mainModule: String, val published: Boolean)

/**
 * The plans of one `(product, plugin)` group: the entry, the records to register under their keys, or the failure.
 *
 * A neutral group holds the neutral record alone. The platform records it was decided from are not registered, which
 * is the state a sequential run reached after it dropped them.
 */
private class PluginPlanGroupOutcome(
  @JvmField val entry: DistPluginPlanEntry?,
  @JvmField val records: List<Pair<DistPluginPlanKey, DistPluginPlanRecord>>,
  @JvmField val failure: String?,
)

/** The outcome of a group that another owner of the same section inputs computed: its [entry] and the records of it. */
private fun reusedPluginPlanGroup(entry: DistPluginPlanEntry): PluginPlanGroupOutcome {
  return PluginPlanGroupOutcome(entry = entry, records = entry.records.map { (variant, record) -> entry.key(variant) to record }, failure = null)
}

private fun computePluginPlanGroup(
  owner: DistBuildSections,
  outputProvider: ModuleOutputProvider,
  plans: Map<String, PluginDescriptorPlan>,
  allVariants: Set<String>,
  layoutBindings: Map<DistPluginPlanKey, DistPluginLayoutBindings>,
  facts: PluginPlanFacts,
  requests: List<DistPluginRequest>,
): PluginPlanGroupOutcome {
  val first = requests.first()
  val mainModule = first.layout.mainModule
  try {
    check(requests.all { it.tier == first.tier }) {
      "Plugin '$mainModule' of '${first.product}' has more than one tier across the platforms: ${requests.mapTo(LinkedHashSet()) { it.tier.key }}"
    }
    val inputs = requests.map { request ->
      val bindings = requireNotNull(layoutBindings.get(request.key)) { "No layout bindings for ${request.key}" }
      pluginRequestInputs(owner, outputProvider, plans, request, request.variant, bindings, facts)
    }
    // One neutral plan serves all when these conditions hold. One layout, every platform, one descriptor for every
    // platform, equal plans, and no operation that reads the platform at run time. The plans are then equal but for the
    // variant stamp, so the neutral record is the first platform record stamped for the empty variant.
    val descriptorPlan = plans.getValue(first.product)
    val neutralShape = requests.all { it.layout === first.layout } &&
                       requests.mapTo(HashSet()) { it.variant.id } == allVariants &&
                       descriptorPlan.plugins.count { it.mainModule == mainModule && it.variant.isEmpty() && it.published == first.published } == 1
    fun neutralOutcome(firstRecord: DistPluginPlanRecord): PluginPlanGroupOutcome {
      val neutralVariant = PluginSymbolicVariant(id = "", distribution = first.variant.distribution)
      val record = firstRecord.relabel(neutralVariant)
      return PluginPlanGroupOutcome(
        entry = DistPluginPlanEntry(first.product, first.tier, mainModule, mapOf("" to first.layout), mapOf("" to record), first.published),
        records = listOf(DistPluginPlanKey(first.product, mainModule, neutralVariant.id, first.published) to record),
        failure = null,
      )
    }

    // A group whose platforms state the same inputs plans one platform, when nothing of that plan reads the platform.
    // A request without a distribution plans no platform content, see [DistPluginRequest.published].
    val firstRecord = if (neutralShape && inputs.map(PluginRequestInputs::platformMask).distinct().size == 1 &&
                          (first.variant.distribution == null || !hasPlatformLayoutContent(first.layout))) {
      inputs.first().computeRecord(owner)
    }
    else {
      null
    }
    if (firstRecord != null && !planReadsPlatform(firstRecord.second, inputs.first().nativePolicy)) {
      if (owner.verifyPlanUnits) {
        val all = inputs.map { it.computeRecord(owner).second }
        check(all.map(DistPluginPlanRecord::neutralGraph).distinct().size == 1 && all.none(::reusesNatives)) {
          "Plugin '$mainModule' of '${first.product}' was decided platform-free, and its platform plans differ"
        }
      }
      return neutralOutcome(firstRecord.second)
    }

    val records = LinkedHashMap<String, DistPluginPlanRecord>()
    val keyedRecords = ArrayList<Pair<DistPluginPlanKey, DistPluginPlanRecord>>(requests.size)
    val layouts = LinkedHashMap<String, PluginLayout>()
    for ((index, input) in inputs.withIndex()) {
      val keyedRecord = if (index == 0 && firstRecord != null) firstRecord else input.computeRecord(owner)
      keyedRecords.add(keyedRecord)
      records.put(input.variant.id, keyedRecord.second)
      layouts.put(input.variant.id, input.request.layout)
    }
    val neutral = neutralShape &&
                  records.values.map(DistPluginPlanRecord::neutralGraph).distinct().size == 1 &&
                  records.values.none(::reusesNatives)
    if (neutral) {
      return neutralOutcome(keyedRecords.first().second)
    }
    return PluginPlanGroupOutcome(
      entry = DistPluginPlanEntry(first.product, first.tier, mainModule, layouts, records, first.published),
      records = keyedRecords,
      failure = null,
    )
  }
  catch (error: Throwable) {
    if (error is InterruptedException) {
      throw error
    }
    return PluginPlanGroupOutcome(entry = null, records = emptyList(), failure = "${first.product}/$mainModule: ${error.message ?: error.javaClass.name}")
  }
}

/**
 * Whether [layout] states content for one platform: a platform resource generator or a platform custom asset. Such a
 * layout gives each platform its own inputs, so its platforms are planned one by one.
 */
internal fun hasPlatformLayoutContent(layout: PluginLayout): Boolean {
  return layout.platformResourceGenerators.isNotEmpty() || layout.customAssets.any { it.platformSpecific != null }
}

/**
 * Whether the platform can change [record], though the platform plans state the same inputs.
 *
 * The native policies of one product differ in the target alone, and only a presigned extraction reads the target.
 * A plan can meet one only in an archive of its catalogue whose library name the product presigns. A plan that
 * reuses a natives jar counts too, see [reusesNatives].
 */
private fun planReadsPlatform(record: DistPluginPlanRecord, nativePolicy: PluginSymbolicNativePolicy): Boolean {
  if (reusesNatives(record)) {
    return true
  }
  val presigned = nativePolicy.presignedLibraries
  return presigned.isNotEmpty() && record.plan.catalogue.artifacts.any { artifact ->
    artifact.kind == "archive" && getLibNameBySourceFile(Path.of(artifact.fileName)) in presigned
  }
}

/**
 * Whether [record] reuses a natives jar. The component of such a plugin places the native tree of its own platform, so
 * the plugin keeps one component per platform.
 */
private fun reusesNatives(record: DistPluginPlanRecord): Boolean {
  return record.plan.reusableArtifacts.any { it.recipe.writer.nativeLib.isNotEmpty() }
}

/**
 * The facts every plan of the run shares: the platform members of each product, and the fact of each content module
 * descriptor a plan reads. Every request of a product reads the same set, and every variant of a plugin reads the same
 * descriptors.
 */
private class PluginPlanFacts(
  private val platformJars: DistPlatformJars,
  private val hasPackageAttribute: (Path) -> Boolean,
) {
  private val platformModulesByProduct = ConcurrentHashMap<String, Set<String>>()

  fun platformModules(product: String): Set<String> {
    platformModulesByProduct.get(product)?.let { return it }
    val computed = platformJars.platformJars.asSequence()
      .filter { it.product == product }
      .flatMap { it.members.asSequence() }
      .plus(platformJars.platformContentModules.asSequence().filter { it.product == product }.map { it.module })
      .toHashSet()
    return platformModulesByProduct.putIfAbsent(product, computed) ?: computed
  }

  private val layoutsByModuleByProduct = ConcurrentHashMap<String, Map<String, List<PluginLayout>>>()

  /**
   * The plugin layouts of [product] that pack each module, keyed by module name. [properties] are the product
   * properties of [product].
   */
  fun layoutsByPackedModule(product: String, properties: ProductProperties): Map<String, List<PluginLayout>> {
    layoutsByModuleByProduct.get(product)?.let { return it }
    val computed = HashMap<String, MutableList<PluginLayout>>()
    for (layout in properties.productLayout.pluginLayouts.value) {
      for (item in layout.includedModules) {
        computed.computeIfAbsent(item.moduleName) { ArrayList() }.add(layout)
      }
    }
    return layoutsByModuleByProduct.putIfAbsent(product, computed) ?: computed
  }

  fun moduleDescriptor(file: Path): PluginSymbolicModuleDescriptor = PluginSymbolicModuleDescriptor(hasPackage = hasPackageAttribute(file))
}

/** The bindings of one request that read the layout, the index and the module outputs, and no state of the owner. */
@ApiStatus.Internal
class DistPluginLayoutBindings internal constructor(
  @JvmField internal val libraryLayout: GeneratedLibraryLayoutBindings?,
  @JvmField val layoutPatcherFacts: PluginSymbolicPreparationFacts,
  @JvmField internal val assets: GeneratedDevPluginBindings,
) {
  val preparationFacts: PluginSymbolicPreparationFacts
    get() = mergeGeneratedPreparationFacts(
      mergeGeneratedPreparationFacts(mergeGeneratedPreparationFacts(PluginSymbolicPreparationFacts(), libraryLayout?.facts), layoutPatcherFacts),
      assets.facts,
    )
}

/**
 * Binds the layout of [request] for [variant]. A layout fact the plan cannot state throws [DistUnplannableLayoutException].
 * [half] binds the closed asset sources and the embedded frontend. [embeddedHomeOf] answers the product whose embedded
 * descriptor action a layout of a product reads, see [DistEmbeddedFrontendClasses.home].
 */
internal fun bindDistPluginLayout(
  request: DistPluginRequest,
  variant: PluginSymbolicVariant,
  index: DistBazelIndex,
  outputProvider: ModuleOutputProvider,
  resources: DistResourceSources,
  half: DistHalf,
  embeddedHomeOf: (String) -> String = { it },
): DistPluginLayoutBindings {
  val descriptorInput = distDescriptorInputId(request.layout.mainModule)
  requireNoModuleExcludes(request.layout)
  val libraryLayout = generatedLibraryLayoutBindings(request, index, descriptorInput, half.embeddedFrontend, embeddedHomeOf)
  return DistPluginLayoutBindings(
    libraryLayout = libraryLayout,
    layoutPatcherFacts = generatedLayoutPatcherFacts(request.layout, libraryLayout?.handledLayoutSlots.orEmpty()),
    assets = generateDevPluginAssetBindings(request.copy(variant = variant), index, outputProvider, half.assetBinder, resources),
  )
}

/**
 * The layout bindings of the kept requests, keyed by request key, and the main modules that the bindings drop, sorted.
 * The value of [dropped] is the reason of the first rejected request of the main module. A rejected update request is
 * not in [dropped]: [DistUpdateRefusals] holds it, and the bindings leave out its plan group.
 */
internal class DistPluginLayoutBindingOutcome(
  @JvmField val bindings: Map<DistPluginPlanKey, DistPluginLayoutBindings>,
  @JvmField val dropped: Map<String, String>,
)

/**
 * Binds the layout of every request before the descriptor plan reads a plugin. A layout fact the plan cannot state
 * stops the run, for a bundled and an additional plugin alike. [registerGeneratedDistPluginPlans] reads the
 * bindings back by request key. [resources] resolves the `withResource*` declarations once for every request.
 * [half] binds the closed asset sources and the embedded frontend. [embeddedHomeOf] answers the home of the embedded
 * descriptor class of a product, see [DistEmbeddedFrontendClasses.home].
 *
 * A rejected request that [tolerated] accepts does not stop the run. The outcome drops every request of its main
 * module then, because a plan group needs the bindings of each of its requests.
 *
 * With [refusals], a rejected request that only the update set names does not stop the run either, see
 * [DistPluginRequest.updateOnly]. [refusals] takes the reason, and the outcome drops every request of the plugin of
 * that product, which is its plan group.
 */
internal fun bindGeneratedDistPluginLayouts(
  requests: List<DistPluginRequest>,
  index: DistBazelIndex,
  outputProvider: ModuleOutputProvider,
  half: DistHalf,
  resources: DistResourceSources = DistResourceSources(index, outputProvider),
  embeddedHomeOf: (String) -> String = { it },
  tolerated: (DistPluginRequest) -> Boolean = { false },
  refusals: DistUpdateRefusals? = null,
): DistPluginLayoutBindingOutcome {
  // The bindings of a request read no state of another request, so they are computed beside each other. The outcomes
  // are then read in request order, so the run stops on the first rejected request, as a sequential loop did.
  val outcomes = requests.mapConcurrent { request ->
    try {
      Result.success(bindDistPluginLayout(request, request.variant, index, outputProvider, resources, half, embeddedHomeOf))
    }
    catch (e: DistUnplannableLayoutException) {
      Result.failure(e)
    }
    catch (e: IllegalStateException) {
      // Any failure of a collected update request is a refusal, so one run names every such plugin.
      if (refusals == null || !request.updateOnly) throw e
      Result.failure(e)
    }
    catch (e: IllegalArgumentException) {
      if (refusals == null || !request.updateOnly) throw e
      Result.failure(e)
    }
  }
  val dropped = TreeMap<String, String>()
  for ((request, outcome) in requests.zip(outcomes)) {
    val failure = outcome.exceptionOrNull() ?: continue
    if (refusals != null && request.updateOnly) {
      refusals.add(request.product, request.layout.mainModule, DistUpdateRefusalStage.LAYOUT_BINDINGS, failure.message.orEmpty())
      continue
    }
    if (!tolerated(request)) {
      throw failure
    }
    dropped.putIfAbsent(request.layout.mainModule, failure.message.orEmpty())
  }
  val result = LinkedHashMap<DistPluginPlanKey, DistPluginLayoutBindings>()
  for ((request, outcome) in requests.zip(outcomes)) {
    if (request.layout.mainModule !in dropped && refusals?.isRefused(request.product, request.layout.mainModule) != true) {
      result.put(request.key, outcome.getOrThrow())
    }
  }
  return DistPluginLayoutBindingOutcome(bindings = result, dropped = Collections.unmodifiableMap(dropped))
}

/**
 * The inputs of the plan of [request] for [variant]. [computeRecord] plans them. [platformMask] states them without the
 * platform, so a group can tell before any plan whether its platforms plan alike.
 */
private class PluginRequestInputs(
  @JvmField val request: DistPluginRequest,
  @JvmField val variant: PluginSymbolicVariant,
  private val project: JpsProject,
  private val descriptorFacts: PluginSymbolicDescriptorFacts,
  private val preparationFacts: PluginSymbolicPreparationFacts,
  private val catalogueFacts: DistPluginCatalogueFacts,
  @JvmField val nativePolicy: PluginSymbolicNativePolicy,
  private val bindingOperations: List<List<DevPluginPreparationOperation>>,
  private val recipeFactory: (DistPluginBuildPlan) -> DevPluginPreparationRecipe,
) {
  /** The plan record with its key. It reads the owner and registers nothing. */
  fun computeRecord(owner: DistBuildSections): Pair<DistPluginPlanKey, DistPluginPlanRecord> {
    val record = owner.computePluginPlan(
      product = request.product,
      layout = request.layout,
      project = project,
      descriptorFacts = descriptorFacts,
      preparationFacts = preparationFacts,
      variant = variant,
      catalogueFacts = catalogueFacts,
      nativePolicy = nativePolicy,
      preparationRecipeFactory = recipeFactory,
    )
    return DistPluginPlanKey(request.product, request.layout.mainModule, variant.id, request.published) to record
  }

  /**
   * Every input without the platform: the variant without its id and distribution. The [nativePolicy] names no target,
   * so it is the same for every platform of one product.
   */
  fun platformMask(): List<Any?> = listOf(
    descriptorFacts, preparationFacts, catalogueFacts, bindingOperations,
    variant.copy(id = "", distribution = null),
    nativePolicy,
  )
}

/** The inputs of the plan of [request] for [variant]. It reads the owner and plans nothing. */
private fun pluginRequestInputs(
  owner: DistBuildSections,
  outputProvider: ModuleOutputProvider,
  plans: Map<String, PluginDescriptorPlan>,
  request: DistPluginRequest,
  variant: PluginSymbolicVariant,
  bindings: DistPluginLayoutBindings,
  facts: PluginPlanFacts,
): PluginRequestInputs {
  val descriptorPlan = requireNotNull(plans.get(request.product)) {
    "No descriptor plan exists for '${request.product}'"
  }
  val entry = descriptorPlan.pluginsOf(request.layout.mainModule).singleOrNull {
    it.published == request.published && it.servesDevPlatform(variant.id)
  } ?: error("No unique descriptor entry serves '${request.layout.mainModule}' on '${variant.id}'")
  require(entry.layout === request.layout) {
    "The descriptor plan and packing request selected different layouts"
  }
  val descriptorLabel = owner.descriptorDeclaration(descriptorPlan, entry).label
  val descriptorInput = distDescriptorInputId(request.layout.mainModule)
  val descriptorFacts = descriptorFacts(request, entry, outputProvider, facts)
    .copy(pluginXmlInput = descriptorInput)
  val libraryLayout = bindings.libraryLayout
  val assets = bindings.assets
  val preparationFacts = bindings.preparationFacts
  val descriptorRawInput = DistPluginRawInput(
    id = descriptorInput,
    label = descriptorLabel,
    kind = "file",
    fileName = "${request.layout.mainModule}.plugin.xml",
  )
  return PluginRequestInputs(
    request = request,
    variant = variant,
    project = request.propertiesProject(outputProvider),
    descriptorFacts = descriptorFacts,
    preparationFacts = preparationFacts,
    catalogueFacts = assets.catalogueFacts.copy(
      additionalInputs = listOf(descriptorRawInput) + libraryLayout?.catalogueFacts?.additionalInputs.orEmpty() +
                         assets.catalogueFacts.additionalInputs,
      additionalLibraries = (libraryLayout?.catalogueFacts?.additionalLibraries.orEmpty() + assets.catalogueFacts.additionalLibraries).distinct(),
      testModules = assets.catalogueFacts.testModules +
                    testOutputModules(request = request, entry = entry, outputProvider = outputProvider),
    ),
    nativePolicy = request.copy(variant = variant).nativePolicy(),
    bindingOperations = listOf(libraryLayout?.operations.orEmpty(), assets.operations),
    recipeFactory = {
      DevPluginPreparationRecipe(
        version = DEV_PLUGIN_PREPARATION_FORMAT,
        operations = libraryLayout?.operations.orEmpty() + assets.operations,
      )
    },
  )
}

/**
 * Selects the JPS modules of a Product DSL test plugin that are packed from test output.
 *
 * The main module joins by the rule of [isTestModule], as the reference packager applies it.
 * A content module joins when the plan reads its descriptor from test output. The main module's own descriptor states
 * where the plan reads it, not what is packed, so it adds nothing here.
 */
internal fun testOutputModules(
  request: DistPluginRequest,
  entry: PluginDescriptorEntry,
  outputProvider: ModuleOutputProvider,
): Set<String> {
  if (request.testPlugin == null) return emptySet()

  val mainModule = request.layout.mainModule
  val result = LinkedHashSet<String>()
  if (outputProvider.findRequiredModule(mainModule).isTestModule()) {
    result.add(mainModule)
  }
  for (descriptor in entry.descriptors) {
    if (!descriptor.testOutput) continue
    val moduleName = checkNotNull(descriptor.moduleName)
    if (moduleName != mainModule) {
      result.add(moduleName)
    }
  }
  return result
}

private fun generatedLayoutPatcherFacts(layout: PluginLayout, boundSlots: Set<String>): PluginSymbolicPreparationFacts {
  val omittedSlots = layout.patchers.withIndex().mapNotNullTo(LinkedHashSet()) { (index, patcher) ->
    val key = "layout-patcher:$index"
    if (key in boundSlots) return@mapNotNullTo null
    val owner = patcher as? LayoutAssetOwner ?: return@mapNotNullTo null
    require(owner.layoutAssetSpec.omitted) { "Layout patcher $index has an unsupported development asset declaration" }
    key
  }
  return PluginSymbolicPreparationFacts(omittedSlots = omittedSlots)
}

/** [operations] holds the packer-executed operations of the library-entry patchers and of the embedded frontend icons. */
internal class GeneratedLibraryLayoutBindings(
  @JvmField val facts: PluginSymbolicPreparationFacts,
  @JvmField val catalogueFacts: DistPluginCatalogueFacts,
  @JvmField val handledLayoutSlots: Set<String>,
  @JvmField val operations: List<DevPluginPreparationOperation>,
)

/**
 * Binds library-entry patchers and the two patchers of the embedded frontend to packer-executed operations and declared
 * file inputs. Another layout patcher declares an omitted asset slot, see [generatedLayoutPatcherFacts], or fails
 * generation. [embeddedFrontend] is `null` for a half without an embedded frontend.
 */
private fun generatedLibraryLayoutBindings(
  request: DistPluginRequest,
  index: DistBazelIndex,
  descriptorInput: String,
  embeddedFrontend: DistEmbeddedFrontendSupport?,
  embeddedHomeOf: (String) -> String,
): GeneratedLibraryLayoutBindings? {
  val layout = request.layout
  if (layout.patchers.isEmpty()) return null
  val effects = LinkedHashMap<String, PluginSymbolicPreparedEffect>()
  val manifests = LinkedHashMap<String, PluginSymbolicPreparedSourceManifest>()
  val modulePatches = LinkedHashMap<String, MutableList<JarSourceRecipe>>()
  val operations = ArrayList<DevPluginPreparationOperation>()
  val additionalInputs = ArrayList<DistPluginRawInput>()
  val additionalLibraries = ArrayList<DistPluginLibraryInput>()
  for ((layoutIndex, callback) in layout.patchers.withIndex()) {
    if (callback is LibraryEntriesLayoutPatcher) {
      val binding = libraryEntriesLayoutBinding(callback, layoutIndex, index)
      additionalLibraries.add(DistPluginLibraryInput(callback.libraryName, callback.libraryModuleName))
      effects.put(binding.key, binding.effect)
      // The extracted entries patch the target module. They add no meaningful source to the jar.
      manifests.put(binding.output, PluginSymbolicPreparedSourceManifest(0, listOf("keep")))
      modulePatches.computeIfAbsent(callback.targetModuleName) { ArrayList() }.add(JarSourceRecipe(binding.output, "prepared", "prepared"))
      operations.add(binding.operation)
    }
  }
  if (embeddedFrontend != null && embeddedFrontend.packsEmbeddedFrontend(layout)) {
    val binding = embeddedFrontendLayoutBinding(embeddedFrontend, request, home = embeddedHomeOf(request.product))
    effects.put(binding.key, binding.effect)
    // The copied icons patch the icons module. They add no meaningful source to the jar.
    manifests.put(binding.output, PluginSymbolicPreparedSourceManifest(0, listOf("keep")))
    operations.add(binding.operation)
    additionalInputs.addAll(binding.inputs)
    modulePatches.computeIfAbsent(embeddedFrontend.descriptorModule) { ArrayList() }.addAll(0, binding.frontendSplitSources)
    modulePatches.computeIfAbsent(embeddedFrontend.iconsModule) { ArrayList() }.add(0, JarSourceRecipe(binding.output, "prepared", "prepared"))
  }
  if (effects.isEmpty()) return null
  val descriptor = JarSourceRecipe(descriptorInput, "file", "none", PLUGIN_XML_RELATIVE_PATH, options = listOf("patch"))
  modulePatches.computeIfAbsent(layout.mainModule) { ArrayList() }.add(0, descriptor)
  return GeneratedLibraryLayoutBindings(
    facts = PluginSymbolicPreparationFacts(effects = effects, modulePatches = modulePatches, preparedSourceManifests = manifests),
    catalogueFacts = DistPluginCatalogueFacts(additionalInputs = additionalInputs, additionalLibraries = additionalLibraries),
    handledLayoutSlots = LinkedHashSet(effects.keys),
    operations = operations,
  )
}

private class LibraryEntriesLayoutBinding(
  @JvmField val key: String,
  @JvmField val output: String,
  @JvmField val effect: PluginSymbolicPreparedEffect,
  @JvmField val operation: DevPluginPreparationOperation,
)

/**
 * Binds one [LibraryEntriesLayoutPatcher] to a packer-executed `layout-assets` operation. The operation extracts the
 * entries under the patcher's prefix from the library jar. Its output is a prepared source of the target module's jar.
 * The operation names the library container, so a version bump of the jar leaves the plan as it is.
 */
private fun libraryEntriesLayoutBinding(
  callback: LibraryEntriesLayoutPatcher,
  layoutIndex: Int,
  index: DistBazelIndex,
): LibraryEntriesLayoutBinding {
  val library = requireNotNull(index.targets.modules.get(callback.libraryModuleName)?.moduleLibraries?.get(callback.libraryName)) {
    "Library layout patcher cannot resolve '${callback.libraryName}' in '${callback.libraryModuleName}'"
  }
  require(library.jarTargets.size == 1) {
    "Library layout patcher '${callback.libraryName}' requires one jar, but the model declares ${library.jarTargets.size}"
  }
  val input = library.target
  val key = "layout-patcher:$layoutIndex"
  val id = "layout-assets:$key"
  val output = "$id:output"
  val operation = DevPluginPreparationOperation(
    id = id,
    kind = "layout-assets",
    inputs = listOf(DevPluginReference(input)),
    output = output,
    manifest = "keep",
    layoutAssets = LayoutAssetPreparation(
      format = "entries",
      assets = listOf(LayoutAsset(
        destination = "",
        sources = listOf(0),
        transform = LayoutAssetTransform.archiveTree(mappings = listOf(LayoutAssetMapping(pattern = "${callback.prefix}**"))),
      )),
    ),
  )
  return LibraryEntriesLayoutBinding(key = key, output = output, effect = PluginSymbolicPreparedEffect(operation), operation = operation)
}

/**
 * The embedded frontend as the plan states it: the icons operation with its effect slot, the declared file inputs, and
 * the two patched files of the frontend jar. [frontendSplitSources] lead the sources of that jar.
 */
private class EmbeddedFrontendLayoutBinding(
  @JvmField val key: String,
  @JvmField val output: String,
  @JvmField val effect: PluginSymbolicPreparedEffect,
  @JvmField val operation: DevPluginPreparationOperation,
  @JvmField val inputs: List<DistPluginRawInput>,
  @JvmField val frontendSplitSources: List<JarSourceRecipe>,
)

/**
 * Binds the two patchers of the layout that embeds the frontend. The first is the embedded product descriptor, the
 * second is the frontend patcher of the production layout, and both declare an omitted asset slot. Two Bazel actions of
 * the descriptor tool produce the embedded descriptor and the client application info, and the frontend jar reads both
 * as patched files. The frontend product icons are a `layout-assets` operation that copies each icon under its client
 * name into the icons jar. The packer executes it, so the chain needs no Kotlin preparation.
 *
 * The application info helper and the branding tree follow the product of [request]: the baseline product keeps the unsuffixed
 * helper targets of the plugin's own `dist_plugin` call, and a divergent product reads product-suffixed helpers. The
 * embedded descriptor follows [home], the product that declares the one action of the class of the product of [request].
 */
private fun embeddedFrontendLayoutBinding(
  support: DistEmbeddedFrontendSupport,
  request: DistPluginRequest,
  home: String,
): EmbeddedFrontendLayoutBinding {
  val layout = request.layout
  require(layout.patchers.size == 2 && layout.patchers.all { (it as? LayoutAssetOwner)?.layoutAssetSpec?.omitted == true }) {
    "The layout that embeds the frontend declares the embedded product descriptor and the frontend patcher, both with an omitted asset slot"
  }
  val product = request.product
  val frontendApplicationInfoName = frontendApplicationInfoTargetName(support, product)
  val embeddedDescriptorName = embeddedProductDescriptorTargetName(support, home)
  val branding = embeddedFrontendBranding(support, request)
  val clientApplicationInfo = DistPluginRawInput(
    id = "${support.inputIdPrefix}:client-application-info",
    label = "${support.pluginPackage}:$frontendApplicationInfoName",
    kind = "file",
    fileName = "$frontendApplicationInfoName.xml",
  )
  val brandingInput = DistPluginRawInput(
    id = "${support.inputIdPrefix}:branding",
    label = branding.label,
    kind = "directory",
    fileName = "images",
    sourceTreePrefix = branding.sourceTreePrefix,
  )
  val embeddedDescriptor = DistPluginRawInput(
    id = "${support.inputIdPrefix}:embedded-product-descriptor",
    label = "${support.pluginPackage}:$embeddedDescriptorName",
    kind = "file",
    fileName = "$embeddedDescriptorName.xml",
  )
  val key = "layout-patcher:${support.frontendPatcherIndex}"
  val id = "layout-assets:$key"
  val output = "$id:output"
  val operation = DevPluginPreparationOperation(
    id = id,
    kind = "layout-assets",
    inputs = support.iconPatches.map { (source, _) -> DevPluginReference(brandingInput.id, source) },
    output = output,
    manifest = "keep",
    layoutAssets = LayoutAssetPreparation(
      format = "entries",
      assets = support.iconPatches.mapIndexed { index, (_, destination) -> LayoutAsset(destination = destination, sources = listOf(index)) },
    ),
  )
  return EmbeddedFrontendLayoutBinding(
    key = key,
    output = output,
    effect = PluginSymbolicPreparedEffect(operation),
    operation = operation,
    inputs = listOf(clientApplicationInfo, brandingInput, embeddedDescriptor),
    frontendSplitSources = listOf(
      JarSourceRecipe(embeddedDescriptor.id, "file", "none", support.descriptorLoadPath, options = listOf("patch")),
      JarSourceRecipe(clientApplicationInfo.id, "file", "none", support.clientApplicationInfoPath, options = listOf("patch")),
    ),
  )
}

/** The frontend product icons of one request, as a directory input of the icons operation. */
private class EmbeddedFrontendBranding(
  @JvmField val label: String,
  @JvmField val sourceTreePrefix: String,
)

/**
 * The branding filegroup of the product of [request] and the source-tree prefix of its frontend icons.
 *
 * The baseline product keeps the hand-written root filegroup. Every other product uses `<images package>:frontend_branding`
 * over its `imagesDirectoryPath`, so a product that embeds the frontend must declare that filegroup.
 */
private fun embeddedFrontendBranding(support: DistEmbeddedFrontendSupport, request: DistPluginRequest): EmbeddedFrontendBranding {
  requireNotNull(request.properties.imagesDirectoryPath) {
    "Product '${request.product}' embeds the frontend but declares no imagesDirectoryPath for frontend branding"
  }
  val relative = support.imagesDirectory(request.product)
  if (request.product == support.baselineProduct) {
    return EmbeddedFrontendBranding(label = support.baselineBrandingLabel, sourceTreePrefix = relative)
  }
  val packagePath = relative.substringBeforeLast('/', missingDelimiterValue = "")
  require(packagePath.isNotEmpty()) {
    "Product '${request.product}' images directory '$relative' has no parent package for a frontend_branding filegroup"
  }
  return EmbeddedFrontendBranding(label = "//$packagePath:frontend_branding", sourceTreePrefix = relative)
}

/** The helper target name of the embedded product descriptor of [product]. The baseline product keeps the unsuffixed name. */
@ApiStatus.Internal
fun embeddedProductDescriptorTargetName(support: DistEmbeddedFrontendSupport, product: String): String {
  val base = "${support.pluginMainModule}_dev_embedded_product_descriptor"
  return if (product == support.baselineProduct) base else "${base}_$product"
}

/** The helper target name of the frontend application info of [product]. The baseline product keeps the unsuffixed name. */
internal fun frontendApplicationInfoTargetName(support: DistEmbeddedFrontendSupport, product: String): String {
  val base = "${support.pluginMainModule}_dev_frontend_application_info"
  return if (product == support.baselineProduct) base else "${base}_$product"
}

internal fun mergeGeneratedPreparationFacts(
  first: PluginSymbolicPreparationFacts,
  second: PluginSymbolicPreparationFacts?,
): PluginSymbolicPreparationFacts {
  if (second == null) return first
  val effects = LinkedHashMap(first.effects)
  for ((key, effect) in second.effects) {
    require(effects.putIfAbsent(key, effect) == null) { "Duplicate generated preparation effect '$key'" }
  }
  val patches = LinkedHashMap(first.modulePatches)
  for ((module, sources) in second.modulePatches) {
    require(patches.putIfAbsent(module, sources) == null) { "Duplicate generated module patches for '$module'" }
  }
  val manifests = LinkedHashMap(first.preparedSourceManifests)
  for ((output, manifest) in second.preparedSourceManifests) {
    require(manifests.putIfAbsent(output, manifest) == null) { "Duplicate generated prepared output '$output'" }
  }
  val declaredAssets = LinkedHashMap(first.declaredAssets)
  for ((key, assets) in second.declaredAssets) {
    require(declaredAssets.putIfAbsent(key, assets) == null) { "Duplicate generated declared asset slot '$key'" }
  }
  return PluginSymbolicPreparationFacts(
    effects = effects,
    modulePatches = patches,
    dependencies = first.dependencies + second.dependencies,
    preparedSourceManifests = manifests,
    declaredAssets = declaredAssets,
    omittedSlots = first.omittedSlots + second.omittedSlots,
  )
}

/**
 * The distribution has no module filter. A directory that a module jar must not carry lives outside the resource
 * root, and the layout copies it from there, see decision 2026-10-02-two-directories-over-one-destination-are-refused.
 */
private fun requireNoModuleExcludes(layout: PluginLayout) {
  val (module, excludes) = layout.moduleExcludes.entries.firstOrNull { it.value.isNotEmpty() } ?: return
  throw DistUnplannableLayoutException(
    "Plugin '${layout.mainModule}' excludes $excludes from the module '$module'. " +
    "The distribution has no module filter: move the directory out of the resource root and copy it with withResource."
  )
}

private fun distPluginVariants(): List<PluginSymbolicVariant> {
  return SUPPORTED_DISTRIBUTIONS.map { distribution ->
    PluginSymbolicVariant(id = distHostPlatform(distribution), distribution = distribution)
  }
}

/**
 * Enumerates every supported target for each split product of [half]. [additionalModulesByProduct] holds the modules the
 * dev-server run configurations of a product name, see [distRunConfigurationModules]. A module of it without a
 * request stops the run. [testPlugins] are the Product DSL test plugins that such a module can be.
 * [contextPluginModules] holds the context plugins of each product, which join its extra plugin modules, see
 * [DistHalf.extraPluginModules]. [updatePluginModules] holds the update plugins of each updater product, see
 * [DistHalf.updatePluginModules]. [refusals] collects the refusal of each one that only the update set names. Without
 * [refusals], such a refusal stops the run.
 */
internal fun enumerateGeneratedDistPluginRequests(
  products: List<DiscoveredProduct>,
  outputProvider: ModuleOutputProvider,
  bundledPluginModulesResolver: BundledPluginModulesResolver,
  additionalModulesByProduct: Map<String, List<String>>,
  half: DistHalf,
  testPlugins: List<TestPluginSpec>,
  contextPluginModules: Map<String, List<String>> = emptyMap(),
  updatePluginModules: Map<String, List<String>> = emptyMap(),
  refusals: DistUpdateRefusals? = null,
): List<DistPluginRequest> {
  val variants = distPluginVariants()
  return products.flatMap { product ->
    enumerateDistPluginRequests(
      product = product,
      outputProvider = outputProvider,
      bundledPluginModulesResolver = bundledPluginModulesResolver,
      variants = variants,
      extraPluginModules = half.extraPluginModules(product.name, contextPluginModules) ?: return@flatMap emptyList(),
      testPlugins = testPlugins,
      additionalModules = additionalModulesByProduct.get(product.name).orEmpty(),
      updateModules = updatePluginModules.get(product.name).orEmpty(),
      refuseUpdate = { mainModule, reason ->
        checkNotNull(refusals) { reason }.add(product.name, mainModule, DistUpdateRefusalStage.ENUMERATION, reason)
      },
      plansPublishedVariants = half.splitDistributions.get(product.name)?.installer == true,
    )
  }
}

/**
 * The registry plugins of the community half, sorted: the plugins of [population] and the layouts of [registryLayouts]
 * that no request of [composed] plans.
 *
 * A registry plugin needs a JPS module, see [findModule], and a Bazel package, see [isPlaced]. The descriptor plan cannot
 * place a plugin without a package. A test plugin is planned only when a run configuration names it. A test plugin is a
 * module that [isTestModule] matches, or a module of [testPluginModules], which match a Product DSL test
 * plugin, see [resolveDistTestPlugins].
 */
internal fun distRegistryPlugins(
  population: Collection<String>,
  registryLayouts: Collection<String>,
  composed: Set<String>,
  isPlaced: (String) -> Boolean,
  findModule: (String) -> JpsModule?,
  testPluginModules: Set<String> = emptySet(),
): List<String> {
  val candidates = TreeSet(population)
  candidates.addAll(registryLayouts)
  return candidates.filter { mainModule ->
    if (mainModule in composed || mainModule in testPluginModules || !isPlaced(mainModule)) {
      return@filter false
    }
    val module = findModule(mainModule) ?: return@filter false
    !module.isTestModule()
  }
}

/**
 * Enumerates registry-tier requests for [registryPlugins] across [productsByName] in [productOrder].
 *
 * Each plugin goes to the first product of [productOrder] whose explicit layouts hold its main module. A plugin that no
 * product holds goes to the first product of [productOrder] in [productsByName], which gives it an automatic layout. A
 * product outside [productsByName] gets no plugin. A variant selects a layout where its restrictions admit it. A module
 * that no variant selects gets no request and does not stop the run.
 */
internal fun enumerateRegistryDistPluginRequests(
  registryPlugins: Collection<String>,
  productOrder: Collection<String>,
  productsByName: Map<String, ProductProperties>,
  variants: List<PluginSymbolicVariant> = distPluginVariants(),
): List<DistPluginRequest> {
  if (registryPlugins.isEmpty()) {
    return emptyList()
  }
  val layoutsByProduct = LinkedHashMap<String, Set<String>>(productsByName.size)
  for (product in productOrder) {
    val properties = productsByName.get(product) ?: continue
    layoutsByProduct.put(product, properties.productLayout.pluginLayouts.value.mapTo(HashSet()) { it.mainModule })
  }
  val fallback = layoutsByProduct.keys.firstOrNull() ?: return emptyList()
  val assignedByProduct = LinkedHashMap<String, MutableList<String>>()
  for (mainModule in registryPlugins) {
    val owner = layoutsByProduct.entries.firstOrNull { mainModule in it.value }?.key ?: fallback
    assignedByProduct.computeIfAbsent(owner) { ArrayList() }.add(mainModule)
  }
  val result = ArrayList<DistPluginRequest>()
  for (product in layoutsByProduct.keys) {
    val modules = assignedByProduct.get(product) ?: continue
    val properties = productsByName.getValue(product)
    val moduleSet = LinkedHashSet(modules)
    val layouts = getPluginLayoutsByJpsModuleNames(moduleSet, properties.productLayout).toList()
    for (variant in variants) {
      val distribution = checkNotNull(variant.distribution)
      val selected = devModePluginCandidates(
        owned = layouts,
        bundledMainModuleNames = moduleSet,
        demanded = emptySet(),
        fragmentName = "all",
        platformPrefix = product,
        os = distribution.os,
        arch = distribution.arch,
        bundledPluginDirectoriesToSkip = emptyList(),
      )
      for (layout in selected) {
        result.add(DistPluginRequest(
          product = product,
          properties = properties,
          tier = DistPluginTier.REGISTRY,
          variant = variant,
          layout = layout,
        ))
      }
    }
  }
  return result
}

/**
 * The `dist_complex_plugin` calls of one complex plugin, as top-level statements.
 *
 * [sectionText] holds the calls the plugin's own `dev` section states, or `null`. [crossHalfText] holds the calls of the
 * product package at [crossHalfPath], or `null`. A community plugin states its baseline call in its own section
 * when every label of that call is one a community package can name. Every other call of a community plugin names a
 * product in its chain class, so it sits cross-half. [exportsPlanFiles] says the section exports the plan files, because
 * a cross-half call reads one of them. One blank line separates two calls, see [renderDistPluginExecutionCalls].
 *
 * [publishedText] holds the cross-half calls of the published variants, see [DistPluginRequest.published], or `null`.
 * [crossHalfText] leaves them out, so the reuse of a community section ignores them. The product package states
 * [crossHalfText] and then [publishedText].
 */
internal class DistPluginCallRendering(
  @JvmField val sectionText: String?,
  @JvmField val crossHalfPath: String,
  @JvmField val crossHalfText: String?,
  @JvmField val publishedText: String? = null,
) {
  /** Every call of the product package: [crossHalfText] and then [publishedText], or `null` when it has none. */
  val productPackageText: String?
    get() = listOfNotNull(crossHalfText, publishedText).takeIf { it.isNotEmpty() }?.joinToString(separator = "\n")
}

/**
 * The rendered plugin executions of one run: the calls of every complex plugin keyed by main module and sorted, and the
 * `DIST_PLUGIN_COMPONENTS` map of `dist_content_sets.bzl`. [bundledModules] are the main modules of the bundled
 * tier of each product, for the distribution index, see [distBundledModules]. [testPlugins] are the main modules of
 * the test plugins of each product, for `DIST_TEST_PLUGINS`, see [distTestPluginModules]. [platformComponents] are the
 * main modules of each product whose component is one label per host platform, sorted. [publishedComponents] holds the
 * label of the published variant of each plugin, keyed by product and then by main module, both sorted, see
 * [DistPluginRequest.published]. The labels are in the recorded form, and no tier names them. [additionalModules] are
 * the main modules of the `additional` tier of each product, sorted.
 */
internal class DistPluginExecutionRendering(
  @JvmField val calls: Map<String, DistPluginCallRendering>,
  @JvmField val components: String,
  @JvmField val bundledModules: Map<String, DistBundledModules>,
  @JvmField val testPlugins: Map<String, List<String>>,
  @JvmField val platformComponents: Map<String, Set<String>> = emptyMap(),
  @JvmField val publishedComponents: Map<String, Map<String, String>> = emptyMap(),
  @JvmField val additionalModules: Map<String, Set<String>> = emptyMap(),
)

/**
 * The main modules of the bundled tier of one product. [modules] are the components that every host platform
 * composes, sorted. [platformModules] maps every other main module to its host platforms, both sorted. See
 * [DistIndexProduct].
 */
internal class DistBundledModules(
  @JvmField val modules: List<String>,
  @JvmField val platformModules: Map<String, List<String>>,
)

/**
 * The bundled [components] of one product, split as [DistBundledModules] states. A neutral component and a
 * component with a label for each [HOST_PLATFORMS] entry go into [DistBundledModules.modules].
 */
internal fun distBundledModules(components: List<GeneratedPluginComponent>): DistBundledModules {
  val modules = TreeSet<String>()
  val platformModules = TreeMap<String, List<String>>()
  for (component in components) {
    if (component.label != null || component.labels.keys.containsAll(HOST_PLATFORMS)) {
      modules.add(component.mainModule)
    }
    else {
      platformModules.put(component.mainModule, component.labels.keys.sorted())
    }
  }
  return DistBundledModules(modules = java.util.List.copyOf(modules), platformModules = Collections.unmodifiableMap(platformModules))
}

/**
 * Renders the `dist_complex_plugin` calls of every complex plugin, one chain per plan file behind them, and the
 * product and tier index that consumes every plugin component.
 *
 * The call of a plugin sits in the package its plan home names, see [DistPluginPlanHome]: the own package of an
 * ultimate plugin, and the product package of a community plugin. The call states `plan_package` when the
 * plan file sits in another package than the call.
 *
 * A plugin with a simple packaging has no chain here. Its component is the `dev_plugin` target its own section or its
 * product package declares, and the index names that label. A conforming plugin outside [IJ_PLUGIN_COMPONENT_HOLD_OUTS] has its
 * `ij_plugin` target as its component, see [DistBuildSections.pluginComponentLabel]. The component map states no bundled tier for a product
 * of [communityProducts], see [distCommunityProducts].
 */
internal fun renderGeneratedDistPluginExecutions(
  owner: DistBuildSections,
  homes: Map<String, DistPluginPlanHome>,
  productOrder: Collection<String> = owner.half.splitProducts,
  communityProducts: Set<String> = emptySet(),
): DistPluginExecutionRendering {
  val plans = owner.descriptorPlans.associateBy(PluginDescriptorPlan::platformPrefix)
  val rank = productOrder.withIndex().associate { (index, product) -> product to index }
  // The non-simple entries of every plugin, in product order, so the first group of a plugin holds its baseline product.
  val complexEntries = TreeMap<String, MutableList<DistPluginPlanEntry>>()
  for (entry in owner.pluginPlanEntries) {
    if (entry.published || owner.simplePackaging(entry.mainModule, entry.product) == null) {
      complexEntries.computeIfAbsent(entry.mainModule) { ArrayList() }.add(entry)
    }
  }
  // Each plugin renders on its own, so the plugins render concurrently. The merge below keeps the order of the main modules.
  val renderedPlugins = complexEntries.entries.toList().mapConcurrent { (mainModule, entries) ->
    renderPluginCalls(owner = owner, homes = homes, plans = plans, rank = rank, mainModule = mainModule, entries = entries)
  }
  val complexComponents = HashMap<Pair<String, String>, GeneratedPluginComponent>()
  val publishedComponents = TreeMap<String, TreeMap<String, String>>()
  val calls = TreeMap<String, DistPluginCallRendering>()
  // The chain stems of one package fold to distinct paths on a case-insensitive file system: every chain target
  // writes `<package>/<stem>...` into `bazel-out`, and two stems that differ in case only share one file there.
  val targetIdentities = HashSet<String>()
  for (rendered in renderedPlugins) {
    for (label in rendered.targetLabels) {
      check(targetIdentities.add(devBuildPathIdentity(label))) {
        "Duplicate dev-plugin target '$label', or one that folds to it on a case-insensitive file system"
      }
    }
    complexComponents.putAll(rendered.complexComponents)
    for ((product, label) in rendered.publishedComponents) {
      publishedComponents.computeIfAbsent(product) { TreeMap() }.put(rendered.mainModule, label)
    }
    calls.put(rendered.mainModule, rendered.call)
  }
  val components = groupPluginComponents(owner.pluginPlanEntries, product = { it.product }, tier = { it.tier }) { entry ->
    val packaging = owner.simplePackaging(entry.mainModule, entry.product)
    if (packaging != null) {
      GeneratedPluginComponent(
        entry.mainModule,
        label = owner.pluginComponentLabel(packaging, entry.product),
        ijPlugin = owner.isIjPluginComponent(entry.mainModule),
      )
    }
    else complexComponents.getValue(entry.product to entry.mainModule)
  }
  checkComponentMembership(components)
  return DistPluginExecutionRendering(
    calls = Collections.unmodifiableMap(calls),
    components = renderPluginComponents(components, planLabel = owner.index::planLabel, communityProducts = communityProducts) { product ->
      owner.half.compositionOrder(product)
    },
    bundledModules = components.mapValues { (_, tiers) -> distBundledModules(tiers.getValue(DistPluginTier.BUNDLED)) },
    testPlugins = distTestPluginModules(owner.pluginRequests, components, communityProducts),
    platformComponents = components.mapValues { (_, tiers) ->
      tiers.values.asSequence().flatten().filter { it.label == null }.mapTo(TreeSet()) { it.mainModule }
    },
    publishedComponents = Collections.unmodifiableMap(publishedComponents.mapValues { Collections.unmodifiableMap(it.value) }),
    additionalModules = components.mapValues { (_, tiers) -> tiers.getValue(DistPluginTier.ADDITIONAL).mapTo(TreeSet()) { it.mainModule } },
  )
}

/**
 * The calls of one complex plugin, see [renderPluginCalls].
 *
 * [targetLabels] are the component labels of every call, in call order. [complexComponents] holds the component of each
 * product, keyed by product and main module. [publishedComponents] holds the label of the published variant of each
 * product.
 */
private class RenderedPluginCalls(
  @JvmField val mainModule: String,
  @JvmField val call: DistPluginCallRendering,
  @JvmField val targetLabels: List<String>,
  @JvmField val complexComponents: Map<Pair<String, String>, GeneratedPluginComponent>,
  @JvmField val publishedComponents: List<Pair<String, String>>,
)

/** One group of [renderPluginCalls]: the entries whose calls render alike, and the grouping render of the first entry. */
private class PluginCallGroup(
  @JvmField val members: MutableList<DistPluginPlanEntry>,
  @JvmField val firstRendered: RenderedPluginCall,
  @JvmField val firstPackageLabel: String,
)

/**
 * Renders the calls of the complex plugin [mainModule] from its [entries], see [renderGeneratedDistPluginExecutions].
 *
 * It reads [owner] and [files] only, so the calls of two plugins render concurrently.
 */
private fun renderPluginCalls(
  owner: DistBuildSections,
  homes: Map<String, DistPluginPlanHome>,
  plans: Map<String, PluginDescriptorPlan>,
  rank: Map<String, Int>,
  mainModule: String,
  entries: MutableList<DistPluginPlanEntry>,
): RenderedPluginCalls {
  // A published variant comes after every other entry, so it never forms the baseline group.
  entries.sortWith(compareBy({ it.published }, { rank.get(it.product) ?: Int.MAX_VALUE }, { it.product }))
  val home = checkNotNull(homes.get(mainModule)) { "Plugin '$mainModule' has no call home" }
  val publishedHomeForEntry: DistPluginPlanHome = distPluginPlanHome(mainModule, owner.index)
  val callPackageLabel = distPluginCallPackageLabel(mainModule, home)
  val crossHalfPackageLabel = "//${crossHalfPackageDirectory(mainModule, product = null)}"
  val groups = LinkedHashMap<String, PluginCallGroup>()
  for (entry in entries) {
    val groupPackageLabel = if (entry.published) publishedHomeForEntry.packageLabel else callPackageLabel
    val rendered = renderPluginCall(owner, home, plans.getValue(entry.product), entry, groupPackageLabel, chainClass = "")
    groups.computeIfAbsent(rendered.text) { PluginCallGroup(ArrayList(), rendered, groupPackageLabel) }.members.add(entry)
  }
  val sectionTexts = ArrayList<String>()
  val crossHalfTexts = ArrayList<String>()
  val publishedTexts = ArrayList<String>()
  val targetLabels = ArrayList<String>()
  val complexComponents = HashMap<Pair<String, String>, GeneratedPluginComponent>()
  val publishedComponents = ArrayList<Pair<String, String>>()
  for ((index, group) in groups.values.withIndex()) {
    val members = group.members
    val first = members.first()
    val baseline = index == 0 && !first.published
    val chainClass = if (baseline) "" else owner.half.caseSafeProductName(first.planProduct)
    val publishedHome = if (first.published) publishedHomeForEntry else null
    val inSection = if (publishedHome != null) {
      !publishedHome.callIsCrossHalf
    }
    else {
      !home.callIsCrossHalf
    }
    val packageLabel = when {
      publishedHome != null -> publishedHome.packageLabel
      !home.callIsCrossHalf -> callPackageLabel
      inSection -> home.packageLabel
      else -> crossHalfPackageLabel
    }
    val rendered = if (chainClass.isEmpty() && packageLabel == group.firstPackageLabel) {
      group.firstRendered
    }
    else {
      renderPluginCall(owner, home, plans.getValue(first.product), first, packageLabel, chainClass)
    }
    targetLabels.addAll(rendered.labels.values)
    when {
      inSection -> sectionTexts.add(rendered.text)
      first.published -> publishedTexts.add(rendered.text)
      else -> crossHalfTexts.add(rendered.text)
    }
    if (first.published) {
      check(first.isNeutral) { "The published variant of '$mainModule' of '${first.product}' has a plan per platform" }
      for (entry in members) {
        publishedComponents.add(entry.product to rendered.labels.getValue(""))
      }
      continue
    }
    val component = if (first.isNeutral) GeneratedPluginComponent(mainModule, label = rendered.labels.getValue(""))
    else GeneratedPluginComponent(mainModule, labels = rendered.labels)
    for (entry in members) {
      complexComponents.put(entry.product to mainModule, component)
    }
  }
  val call = DistPluginCallRendering(
    sectionText = sectionTexts.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n"),
    crossHalfPath = crossHalfPackagePath(mainModule, product = null),
    crossHalfText = crossHalfTexts.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n"),
    publishedText = publishedTexts.takeIf { it.isNotEmpty() }?.joinToString(separator = "\n"),
  )
  return RenderedPluginCalls(
    mainModule = mainModule,
    call = call,
    targetLabels = targetLabels,
    complexComponents = complexComponents,
    publishedComponents = publishedComponents,
  )
}

private class RenderedPluginCall(@JvmField val text: String, @JvmField val labels: Map<String, String>)

private fun renderPluginCall(
  owner: DistBuildSections,
  home: DistPluginPlanHome,
  descriptorPlan: PluginDescriptorPlan,
  entry: DistPluginPlanEntry,
  callPackageLabel: String,
  chainClass: String,
): RenderedPluginCall {
  val labels = LinkedHashMap<String, String>()
  val variants = ArrayList<DistPluginExecutionVariant>()
  for ((variant, record) in entry.records) {
    val descriptorEntry = descriptorPlan.pluginsOf(entry.mainModule).single {
      it.published == entry.published && it.servesDevPlatform(variant)
    }
    val declaration = owner.descriptorDeclaration(descriptorPlan, descriptorEntry)
    val key = entry.key(variant)
    val platform = variant.ifEmpty { null }
    val configuration = DistPluginExecutionConfiguration(
      key = key,
      packageLabel = callPackageLabel,
      chainClass = chainClass,
      name = distChainStem(entry.mainModule, chainClass, platform),
      componentName = entry.mainModule,
      targetPlatform = platform,
      descriptorLabel = declaration.label,
      descriptorVariant = descriptorEntry.variant,
      stampClassModes = descriptorEntry.stampClassModes,
      embedContentModules = descriptorEntry.embedsContentModules,
    )
    val rendered = renderDistPluginExecutionTargets(owner, entry, record, configuration, callRepositories = home.callRepositories)
    variants.add(rendered)
    labels.put(variant, rendered.componentLabel)
  }
  val helpers = owner.half.embeddedFrontend?.let { renderEmbeddedFrontendHelpers(it, entry, descriptorPlan, owner.index) }.orEmpty()
  val callText = renderDistPluginExecutionCalls(entry.mainModule, variants)
  return RenderedPluginCall(text = if (helpers.isEmpty()) callText else helpers + "\n" + callText, labels = labels)
}

/**
 * The absolute label of the package that holds the calls of [mainModule]: the product package for a
 * community plugin, and the plan home's package otherwise.
 */
private fun distPluginCallPackageLabel(mainModule: String, home: DistPluginPlanHome): String {
  return if (home.callIsCrossHalf) "//${crossHalfPackageDirectory(mainModule, product = null)}" else home.packageLabel
}

/**
 * The standalone embedded frontend helper macros of one product, or the empty string for every other plugin.
 *
 * The embedded descriptor action is one per class: only the home of the class declares it, see
 * [EmbeddedProductDescriptorPlan.home]. The baseline product keeps the unsuffixed target name. The baseline product keeps
 * the application info helper inside the plugin's own `dist_plugin` call. A divergent product cannot share that
 * helper, because the product application info differs. So that helper sits beside the product's
 * `dist_complex_plugin` call under a product-suffixed name.
 */
private fun renderEmbeddedFrontendHelpers(
  support: DistEmbeddedFrontendSupport,
  entry: DistPluginPlanEntry,
  descriptorPlan: PluginDescriptorPlan,
  index: DistBazelIndex,
): String {
  if (entry.mainModule != support.pluginMainModule) {
    return ""
  }
  val descriptorEntry = descriptorPlan.plugins.first { it.mainModule == support.pluginMainModule }
  // A frontend product packs the plugin without the embedded frontend, so its call has no helper, see `packsEmbeddedFrontend`.
  val embedded = descriptorEntry.embeddedProductDescriptor ?: return ""
  val product = entry.product
  val isBaseline = product == support.baselineProduct
  val calls = ArrayList<String>()
  if (embedded.home == product) {
    calls.add(renderEmbeddedProductDescriptorCall(
      support = support,
      embedded = embedded,
      product = product.takeUnless { isBaseline },
      index = index,
    ))
  }
  if (!isBaseline) {
    val frontend = requireNotNull(embedded.frontendApplicationInfo) {
      "Product '$product' plans '${support.pluginMainModule}' without a frontend application info"
    }
    val frontendCall = Target("dist_frontend_application_info")
    frontendCall.option("client_application_info", frontend.clientApplicationInfo)
    frontendCall.option("main_module", support.pluginMainModule)
    frontendCall.option("product", product)
    frontendCall.option("product_application_info", frontend.productApplicationInfo)
    calls.add(frontendCall.render().trim())
  }
  return calls.joinToString(separator = "\n\n", postfix = if (calls.isEmpty()) "" else "\n")
}

/**
 * The `dist_embedded_product_descriptor` call of one class home. [product] is the home, or `null` for the baseline
 * product, which keeps the unsuffixed target name. The macro composes the content over the module-set table. It takes the
 * descriptor row of each set member from the table and the row of each additional module from the record of the module.
 * So the call states the other rows.
 */
private fun renderEmbeddedProductDescriptorCall(
  support: DistEmbeddedFrontendSupport,
  embedded: EmbeddedProductDescriptorPlan,
  product: String?,
  index: DistBazelIndex,
): String {
  // The attributes in buildifier's alphabetical order, so a regenerate leaves the section unchanged.
  val dependentIsCommunity = checkNotNull(index.isCommunity(support.pluginMainModule)) {
    "Plugin '${support.pluginMainModule}' has no Bazel package, so it writes no embedded product descriptor call"
  }
  val attributes = TreeMap(embedded.content.attributes(DIST_MODULE_SETS_SYMBOL) { module ->
    productContentModuleLabel(index, module, dependentIsCommunity = dependentIsCommunity, owner = support.pluginMainModule)
  })
  putDescriptorRows(attributes, embedded.descriptors)
  if (embedded.libraryDescriptors.isNotEmpty()) {
    attributes.put("library_descriptors", LinkedHashMap(embedded.libraryDescriptors))
  }
  attributes.put("main_module", support.pluginMainModule)
  product?.let { attributes.put("product", it) }
  if (embedded.separateJar.isNotEmpty()) {
    attributes.put("separate_jar", embedded.separateJar)
  }
  val call = Target("dist_embedded_product_descriptor")
  for ((key, value) in attributes) {
    call.option(key, value)
  }
  return call.render().trim()
}

/**
 * One plugin component, keyed by its main module: one label for every platform, or one label per platform for a
 * platform-specific plugin. The component name is the main module, so it is not stated. [ijPlugin] says that [label]
 * is the `ij_plugin` target of the plugin, see [selectIjPluginComponents].
 */
internal class GeneratedPluginComponent(
  @JvmField val mainModule: String,
  @JvmField val label: String? = null,
  @JvmField val labels: Map<String, String> = emptyMap(),
  @JvmField val ijPlugin: Boolean = false,
) {
  init {
    require(!ijPlugin || label != null) { "The ij_plugin component of '$mainModule' has no label" }
  }
}
/**
 * The components of [entries], keyed by product and then by tier of [DIST_COMPONENT_TIERS]. Every product of
 * [entries] has every component tier.
 *
 * An entry of another tier, such as [DistPluginTier.REGISTRY], gets no component, and [component] does not read it.
 * The tiers keep the entry order, because the bundled tier is the composition order.
 */
internal fun <E> groupPluginComponents(
  entries: Iterable<E>,
  product: (E) -> String,
  tier: (E) -> DistPluginTier,
  component: (E) -> GeneratedPluginComponent,
): Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>> {
  val result = LinkedHashMap<String, Map<DistPluginTier, MutableList<GeneratedPluginComponent>>>()
  for (entry in entries) {
    val tiers = result.computeIfAbsent(product(entry)) { DIST_COMPONENT_TIERS.associateWithTo(LinkedHashMap()) { ArrayList() } }
    val tierComponents = tiers.get(tier(entry)) ?: continue
    tierComponents.add(component(entry))
  }
  return result
}


private fun checkComponentMembership(products: Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>>) {
  for ((product, tiers) in products) {
    check(tiers.keys == DIST_COMPONENT_TIERS.toSet()) { "Dev-plugin tiers differ for '$product': ${tiers.keys}" }
    check(tiers.getValue(DistPluginTier.BUNDLED).isNotEmpty()) { "No bundled dev-plugin component for '$product'" }
    val modules = HashSet<String>()
    val labels = HashSet<String>()
    for (components in tiers.values) {
      for (component in components) {
        check(modules.add(component.mainModule)) { "Duplicate dev-plugin module '${component.mainModule}' for '$product'" }
        check((component.label == null) != component.labels.isEmpty()) { "Component '${component.mainModule}' must state one label form" }
        for (label in listOfNotNull(component.label) + component.labels.values) {
          check(labels.add(label)) { "Duplicate dev-plugin label '$label' for '$product'" }
        }
      }
    }
  }
}

/**
 * `DIST_PLUGIN_COMPONENTS[product]` holds two tiers, `bundled` and `additional`, under the `dev-build.json`
 * product key, see [DIST_COMPONENT_TIERS]. A tier maps a plugin's main module to its component label. A
 * platform-specific plugin maps to a dict from host platform to label instead. A plugin is in one tier only. A
 * registry plugin is in no tier.
 *
 * The bundled tier is in composition order: [compositionOrder] first, then the rest in request order. A
 * distribution composes the neutral bundled entries in list order, then the platform-specific entries in list order.
 * The composer writes `plugin-classpath.txt` in that order. The fingerprint hashes that file, so a re-sort is a
 * fingerprint change. A component keeps its label in the recorded form, and [planLabel] spells it for the package of the
 * table, see [DistBazelIndex.planLabel].
 *
 * A product of [communityProducts] states only its additional tier. Its distribution composes the bundled tier of the
 * community half, see [distCommunityProducts].
 *
 * The text states the map in the compact tables of `plugin_components` in `dist_plugin_components.bzl`, which expands
 * them at load time. The component of a plugin in most products goes into `_LABELS` or `_PLATFORM_STEMS` once, see
 * [ComponentForm]. The `ij_plugin` target of a plugin of [selectIjPluginComponents] goes into `_IJ_PLUGIN_LABELS`,
 * and `plugin_components` marks such a component in its result. A product lists the main modules of each tier in order. The override tables hold each component
 * that differs from the one of the plugin. The caller writes the `load` statement.
 */
internal fun renderPluginComponents(
  products: Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>>,
  planLabel: (String) -> String,
  communityProducts: Set<String>,
  compositionOrder: (String) -> List<String>,
): String = buildString {
  val tiersByProduct = LinkedHashMap<String, Map<DistPluginTier, List<Pair<String, ComponentForm>>>>()
  val formCounts = LinkedHashMap<String, LinkedHashMap<ComponentForm, Int>>()
  for ((product, tiers) in products) {
    val stated = LinkedHashMap<DistPluginTier, List<Pair<String, ComponentForm>>>()
    for (tier in DIST_COMPONENT_TIERS) {
      if (product in communityProducts && tier == DistPluginTier.BUNDLED) {
        continue
      }
      val components = tiers.getValue(tier)
      val ordered = if (tier == DistPluginTier.BUNDLED) composedBundledComponents(product, compositionOrder(product), components) else components
      stated.put(tier, ordered.map { component ->
        val form = componentForm(component, planLabel)
        formCounts.computeIfAbsent(component.mainModule) { LinkedHashMap() }.merge(form, 1, Int::plus)
        component.mainModule to form
      })
    }
    tiersByProduct.put(product, stated)
  }
  // The form of most products. The first form wins a tie, so the choice follows the product order.
  val shared = formCounts.mapValuesTo(TreeMap()) { (_, counts) -> counts.entries.maxBy { it.value }.key }
  // `_IJ_PLUGIN_LABELS` has no override table, so an `ij_plugin` component is the component of every product.
  for ((mainModule, counts) in formCounts) {
    check(counts.keys.none { it is ComponentForm.IjPluginLabel } || counts.size == 1) {
      "The plugin '$mainModule' has its ij_plugin target as the component of some products only: ${counts.keys}"
    }
  }
  val productLabels = LinkedHashMap<String, List<Pair<String, ComponentForm>>>()
  val productPlatformStems = LinkedHashMap<String, List<Pair<String, ComponentForm>>>()
  for ((product, tiers) in tiersByProduct) {
    val differing = tiers.values.flatten().filter { (mainModule, form) -> shared.getValue(mainModule) != form }
    differing.filter { it.second !is ComponentForm.PlatformStem }.takeIf { it.isNotEmpty() }?.let { productLabels.put(product, it) }
    differing.filter { it.second is ComponentForm.PlatformStem }.takeIf { it.isNotEmpty() }?.let { productPlatformStems.put(product, it) }
  }

  append("# The component of each plugin in most products, keyed by main module.\n")
  append("_LABELS = {\n")
  for ((mainModule, form) in shared) {
    if (form !is ComponentForm.PlatformStem && form !is ComponentForm.IjPluginLabel) {
      appendComponent(mainModule, form, indent = "    ")
    }
  }
  append("}\n\n")
  append("# The platform stem of each platform-specific plugin in most products, keyed by main module.\n")
  append("_PLATFORM_STEMS = {\n")
  for ((mainModule, form) in shared) {
    if (form is ComponentForm.PlatformStem) {
      appendComponent(mainModule, form, indent = "    ")
    }
  }
  append("}\n\n")
  val ijPluginLabels = shared.filterValues { it is ComponentForm.IjPluginLabel }
  if (ijPluginLabels.isNotEmpty()) {
    append("# The `ij_plugin` target of each plugin whose component in every product is that target, keyed by main module.\n")
    append("_IJ_PLUGIN_LABELS = {\n")
    for ((mainModule, form) in ijPluginLabels) {
      appendComponent(mainModule, form, indent = "    ")
    }
    append("}\n\n")
  }
  // Greedily extract repeated contiguous plugin blocks (preserving exact composition order).
  val tokenSeqs = LinkedHashMap<Pair<String, DistPluginTier>, MutableList<String>>()
  for ((product, tiers) in tiersByProduct) {
    for ((tier, components) in tiers) {
      tokenSeqs.put(product to tier, components.mapTo(ArrayList()) { it.first })
    }
  }
  val blockDefs = ArrayList<Pair<String, List<String>>>()
  val blockNames = HashSet<String>()
  val candidateSizes = intArrayOf(40, 25, 16, 10, 6, 4)
  while (true) {
    var bestSub: List<String>? = null
    var bestScore = 0
    for (n in candidateSizes) {
      val counts = LinkedHashMap<List<String>, Int>()
      for (seq in tokenSeqs.values) {
        if (seq.size < n) continue
        val seen = HashSet<List<String>>()
        for (i in 0..seq.size - n) {
          val sub = seq.subList(i, i + n).toList()
          if (seen.add(sub)) {
            counts.merge(sub, 1, Int::plus)
          }
        }
      }
      for ((sub, count) in counts) {
        if (count < 2) continue
        val score = (count - 1) * (n - 1) - 3
        if (score > bestScore) {
          bestScore = score
          bestSub = sub
        }
      }
      if (bestScore >= 15) break
    }
    val chosen = bestSub
    if (chosen == null || bestScore < 6) break
    val blockName = "_PLUGINS_${blockDefs.size + 1}"
    blockDefs.add(blockName to chosen)
    blockNames.add(blockName)
    val n = chosen.size
    for (seq in tokenSeqs.values) {
      if (seq.size < n) continue
      val out = ArrayList<String>(seq.size)
      var i = 0
      while (i < seq.size) {
        if (i + n <= seq.size && seq.subList(i, i + n) == chosen) {
          out.add(blockName)
          i += n
        }
        else {
          out.add(seq[i])
          i++
        }
      }
      seq.clear()
      seq.addAll(out)
    }
  }

  fun StringBuilder.appendTokenExpr(tokens: List<String>, indent: String) {
    if (tokens.isEmpty()) {
      append("[]")
      return
    }
    // Group consecutive non-block tokens into list literals, separated by ` + `.
    val parts = ArrayList<Any>() // String (block name) or List<String> (literal items)
    var currentLiteral: MutableList<String>? = null
    for (token in tokens) {
      if (token in blockNames) {
        currentLiteral = null
        parts.add(token)
      }
      else {
        if (currentLiteral == null) {
          currentLiteral = ArrayList()
          parts.add(currentLiteral)
        }
        currentLiteral.add(token)
      }
    }
    for ((index, part) in parts.withIndex()) {
      if (index > 0) append(" + ")
      if (part is String) {
        append(part)
      }
      else {
        @Suppress("UNCHECKED_CAST")
        val items = part as List<String>
        append("[\n")
        for (item in items) {
          append(indent).append("    \"").append(item).append("\",\n")
        }
        append(indent).append("]")
      }
    }
  }

  for ((blockName, tokens) in blockDefs) {
    append(blockName).append(" = ")
    appendTokenExpr(tokens, indent = "")
    append("\n\n")
  }

  append("# The main modules of each tier, by product key. The bundled tier is in composition order.\n")
  append("_PRODUCTS = {\n")
  for ((product, tiers) in tiersByProduct) {
    append("    \"").append(product).append("\": {\n")
    for ((tier, _) in tiers) {
      val tokens = tokenSeqs.getValue(product to tier)
      append("        \"").append(tier.key).append("\": ")
      appendTokenExpr(tokens, indent = "        ")
      append(",\n")
    }
    append("    },\n")
  }
  append("}\n\n")
  if (productLabels.isNotEmpty()) {
    append("# The component of a plugin that differs in one product from `_LABELS` and `_PLATFORM_STEMS`.\n")
    appendProductComponents("_PRODUCT_LABELS", productLabels)
  }
  if (productPlatformStems.isNotEmpty()) {
    append("# The platform stem of a plugin that differs in one product from `_LABELS` and `_PLATFORM_STEMS`.\n")
    appendProductComponents("_PRODUCT_PLATFORM_STEMS", productPlatformStems)
  }
  append("DIST_PLUGIN_COMPONENTS = plugin_components(\n")
  append("    labels = _LABELS,\n")
  append("    platform_stems = _PLATFORM_STEMS,\n")
  append("    products = _PRODUCTS,\n")
  if (productLabels.isNotEmpty()) {
    append("    product_labels = _PRODUCT_LABELS,\n")
  }
  if (productPlatformStems.isNotEmpty()) {
    append("    product_platform_stems = _PRODUCT_PLATFORM_STEMS,\n")
  }
  if (ijPluginLabels.isNotEmpty()) {
    append("    ij_plugin_labels = _IJ_PLUGIN_LABELS,\n")
  }
  append(")\n")
}

/**
 * The spelled value of one component in the tables of `plugin_components`. A [PlatformStem] stands for the label
 * `<stem>_<platform>_component` of each [HOST_PLATFORMS] entry, which most platform-specific plugins have.
 */
private sealed interface ComponentForm {
  data class Label(@JvmField val label: String) : ComponentForm

  /** The `ij_plugin` target of the plugin, which `_IJ_PLUGIN_LABELS` states. */
  data class IjPluginLabel(@JvmField val label: String) : ComponentForm

  data class PlatformStem(@JvmField val stem: String) : ComponentForm

  data class PlatformLabels(@JvmField val labels: Map<String, String>) : ComponentForm
}

private fun componentForm(component: GeneratedPluginComponent, planLabel: (String) -> String): ComponentForm {
  component.label?.let { return if (component.ijPlugin) ComponentForm.IjPluginLabel(planLabel(it)) else ComponentForm.Label(planLabel(it)) }
  val labels = component.labels.entries.associateTo(TreeMap()) { (platform, label) -> platform to planLabel(label) }
  if (labels.keys == HOST_PLATFORMS.toSet()) {
    val (firstPlatform, firstLabel) = labels.firstEntry()
    val stem = firstLabel.removeSuffix("_${firstPlatform}_component")
    if (stem != firstLabel && labels.all { (platform, label) -> label == "${stem}_${platform}_component" }) {
      return ComponentForm.PlatformStem(stem)
    }
  }
  return ComponentForm.PlatformLabels(labels)
}

private fun StringBuilder.appendComponent(mainModule: String, form: ComponentForm, indent: String) {
  append(indent).append("\"").append(mainModule).append("\": ")
  when (form) {
    is ComponentForm.Label -> append("\"").append(form.label).append("\",\n")
    is ComponentForm.IjPluginLabel -> append("\"").append(form.label).append("\",\n")
    is ComponentForm.PlatformStem -> append("\"").append(form.stem).append("\",\n")
    is ComponentForm.PlatformLabels -> {
      append("{\n")
      for ((platform, label) in form.labels) {
        append(indent).append("    \"").append(platform).append("\": \"").append(label).append("\",\n")
      }
      append(indent).append("},\n")
    }
  }
}

private fun StringBuilder.appendProductComponents(name: String, components: Map<String, List<Pair<String, ComponentForm>>>) {
  append(name).append(" = {\n")
  for ((product, differing) in components) {
    append("    \"").append(product).append("\": {\n")
    for ((mainModule, form) in differing) {
      appendComponent(mainModule, form, indent = "        ")
    }
    append("    },\n")
  }
  append("}\n\n")
}

/**
 * The main modules of the test plugins in the tiers that [renderPluginComponents] states, keyed by product and sorted.
 * A component is a test plugin when a request of [requests] with the same product and main module has a Product DSL test
 * plugin. A product without a test plugin has no key. The bundled tier of a product of [communityProducts] is left out.
 */
internal fun distTestPluginModules(
  requests: List<DistPluginRequest>,
  components: Map<String, Map<DistPluginTier, List<GeneratedPluginComponent>>>,
  communityProducts: Set<String>,
): Map<String, List<String>> {
  val testPlugins = HashSet<Pair<String, String>>()
  for (request in requests) {
    if (request.testPlugin != null) {
      testPlugins.add(request.product to request.layout.mainModule)
    }
  }
  val result = TreeMap<String, List<String>>()
  for ((product, tiers) in components) {
    val modules = TreeSet<String>()
    for ((tier, tierComponents) in tiers) {
      if (product in communityProducts && tier == DistPluginTier.BUNDLED) {
        continue
      }
      tierComponents.mapNotNullTo(modules) { component -> component.mainModule.takeIf { (product to it) in testPlugins } }
    }
    if (modules.isNotEmpty()) {
      result.put(product, java.util.List.copyOf(modules))
    }
  }
  return Collections.unmodifiableMap(result)
}

/**
 * `DIST_TEST_PLUGINS` maps a `dev-build.json` product key to the main modules of its test plugins, see
 * [distTestPluginModules], which sorts the keys and the modules. An empty [testPlugins] renders nothing.
 */
internal fun renderTestPlugins(testPlugins: Map<String, List<String>>): String = buildString {
  if (testPlugins.isEmpty()) {
    return@buildString
  }
  append("DIST_TEST_PLUGINS = {\n")
  for ((product, modules) in testPlugins) {
    append("    \"").append(product).append("\": [\n")
    for (module in modules) {
      append("        \"").append(module).append("\",\n")
    }
    append("    ],\n")
  }
  append("}\n")
}

/**
 * The bundled components in composition order: [compositionOrder] first, then the rest in entry order. An empty order
 * keeps the registration order. A plan-named plugin is listed once, is a bundled component, and is neutral, because a
 * distribution composes every neutral component before the platform-specific ones.
 */
internal fun composedBundledComponents(
  product: String,
  compositionOrder: List<String>,
  components: List<GeneratedPluginComponent>,
): List<GeneratedPluginComponent> {
  val remaining = components.associateByTo(LinkedHashMap()) { it.mainModule }
  val result = ArrayList<GeneratedPluginComponent>(components.size)
  val listed = HashSet<String>()
  for (mainModule in compositionOrder) {
    check(listed.add(mainModule)) { "Plan-named plugin '$mainModule' of '$product' is listed twice in the composition order" }
    val component = checkNotNull(remaining.remove(mainModule)) { "Plan-named plugin '$mainModule' of '$product' is not a bundled component" }
    check(component.label != null) { "Plan-named plugin '$mainModule' of '$product' is platform-specific and cannot lead the bundled tier" }
    result.add(component)
  }
  result.addAll(remaining.values)
  return result
}

/** [facts] answers the platform members of the product of [request] and the fact of a descriptor, see [PluginPlanFacts]. */
private fun descriptorFacts(
  request: DistPluginRequest,
  entry: PluginDescriptorEntry,
  outputProvider: ModuleOutputProvider,
  facts: PluginPlanFacts,
): PluginSymbolicDescriptorFacts {
  val layout = request.layout
  val properties = request.properties
  val platformModules = facts.platformModules(request.product)
  val autoMembers = if (layout.auto) {
    outputProvider.findRequiredModule(layout.mainModule).getProductionModuleDependencies(withTests = false)
      .map { it.moduleReference.moduleName }
      .filterTo(LinkedHashSet()) { it.startsWith("${layout.mainModule.removeSuffix(".plugin")}.") }
  }
  else emptySet()
  val layoutsByPackedModule = if (autoMembers.isEmpty()) emptyMap() else facts.layoutsByPackedModule(request.product, properties)
  val packedElsewhere = autoMembers.filterTo(LinkedHashSet()) { name ->
    name in platformModules || layoutsByPackedModule.get(name).orEmpty().any { other -> other !== layout }
  }
  val testModules = testOutputModules(request = request, entry = entry, outputProvider = outputProvider)
  val moduleDescriptors = LinkedHashMap<String, PluginSymbolicModuleDescriptor?>()
  for (content in entry.contentModules) {
    val name = content.name
    if ('/' in name || moduleDescriptors.containsKey(name)) continue
    val module = outputProvider.findRequiredModule(name)
    val file = outputProvider.findFileInModuleSources(
      module = module,
      relativePath = name.replace('/', '.') + ".xml",
      onlyProductionSources = module.name !in testModules,
    )
    moduleDescriptors.put(name, file?.let(facts::moduleDescriptor))
  }
  return PluginSymbolicDescriptorFacts(
    pluginXml = contentDescriptor(entry.contentModules),
    pluginXmlInput = "unbound",
    moduleDescriptors = moduleDescriptors,
    isPluginXmlFinal = true,
    packedElsewhere = packedElsewhere,
  )
}

private fun contentDescriptor(contentModules: List<DeclaredContentModule>): String {
  val root = Element("idea-plugin")
  if (contentModules.isNotEmpty()) {
    val content = Element("content")
    for (module in contentModules) {
      val element = Element("module").setAttribute("name", module.name)
      module.loading?.let { element.setAttribute("loading", it) }
      content.addContent(element)
    }
    root.addContent(content)
  }
  return JDOMUtil.writeElement(root)
}

private fun DistPluginRequest.propertiesProject(outputProvider: ModuleOutputProvider) =
  outputProvider.findRequiredModule(properties.applicationInfoModule).project

private fun DistPluginRequest.nativePolicy(): PluginSymbolicNativePolicy {
  check(variant.distribution != null || published) { "The request of '${layout.mainModule}' on '${variant.id}' has no distribution" }
  return PluginSymbolicNativePolicy(
    handlerEnabled = true,
    macSigningEnabled = false,
    signingMode = DIST_SIGN_NATIVE_FILE_MODE,
    presignedLibraries = LinkedHashMap(properties.presignedNativeLibs),
  )
}
