@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import java.util.TreeSet
import org.jetbrains.intellij.build.dev.devBuildPathIdentity
import org.jetbrains.intellij.build.dist.NATIVE_TREE_INPUT_PREFIX
import org.jetbrains.intellij.build.dist.PluginPackingPlan
import org.jetbrains.intellij.build.dist.isNativeTreeAsset
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS

/**
 * The plan file label of one record, and the value of each `{platform:<name>}` slot of a folded plan file for the
 * record's platform. [folded] is true when the record reads a folded plan file. A folded plan file can have no slot.
 * [platformValues] is empty for a neutral record and for a platform record whose fold was refused.
 * [planClass] names the plan text in the plan file name, or is empty for the baseline text.
 */
internal data class DistPluginExecutionGraphLabels(
  @JvmField val projection: String,
  @JvmField val platformValues: Map<String, String> = emptyMap(),
  @JvmField val planClass: String = "",
  @JvmField val folded: Boolean = false,
)

/**
 * Label configuration for one plan record. The owner record supplies the original layout binding.
 * A null [targetPlatform] is a neutral record that serves every platform. [packageLabel] is the package of the call,
 * which is always a package of the main repository. [planPackage] is the package of the plan file when it differs
 * from [packageLabel], and empty otherwise. See [DistPluginPlanHome] for the rule. [chainClass] names a call that
 * differs from the baseline call of the plugin, or is empty for the baseline call. [name] is the chain stem the macro
 * derives from the main module, [chainClass] and the platform.
 */
internal class DistPluginExecutionConfiguration(
  @JvmField val key: DistPluginPlanKey,
  @JvmField val packageLabel: String,
  @JvmField val planPackage: String,
  @JvmField val chainClass: String,
  @JvmField val name: String,
  @JvmField val componentName: String,
  @JvmField val targetPlatform: String?,
  @JvmField val graph: DistPluginExecutionGraphLabels,
  @JvmField val descriptorLabel: String,
  @JvmField val descriptorVariant: String,
  /** The stamp class modes of the descriptor, see [PluginDescriptorEntry.stampClassModes]. */
  @JvmField val stampClassModes: List<String> = emptyList(),
  /**
   * Whether the descriptor embeds every content module, see [PluginDescriptorEntry.embedsContentModules]. Then the
   * descriptor part of a split remainder packs once for every mode.
   */
  @JvmField val embedContentModules: Boolean = true,
)

/**
 * The `dist_complex_plugin` arguments of one chain, rendered as Starlark, the label of its component, and the slot
 * values of its folded plan file. [platform] is null for a chain that serves every platform. [folded] is true for a
 * chain with a folded plan file. [platformValues] is empty for a chain without a folded plan file, and for a folded
 * plan file without a slot. The fold over the platforms happens in [renderDistPluginExecutionCalls].
 *
 * [executables] are the `java.nio` globs, relative to the plugin directory, of the files that the chain ships with the
 * executable bit, see [pluginExecutables]. The call states them per platform, so they take no part in the fold.
 */
internal class DistPluginExecutionVariant(
  @JvmField val platform: String?,
  @JvmField val arguments: List<Pair<String, String>>,
  @JvmField val componentLabel: String,
  @JvmField val platformValues: Map<String, String>,
  @JvmField val folded: Boolean = false,
  @JvmField val executables: List<String> = emptyList(),
  @JvmField val files: Map<String, String> = emptyMap(),
)

internal fun renderDistPluginExecutionTargets(
  owner: DistBuildSections,
  entry: DistPluginPlanEntry,
  record: DistPluginPlanRecord,
  files: DistPluginPlanFiles,
  configuration: DistPluginExecutionConfiguration,
): DistPluginExecutionVariant {
  val key = configuration.key
  require(key.product == entry.product && key.plugin == entry.mainModule && entry.records.get(key.variant) === record) {
    "The execution configuration has a stale entry or record"
  }
  require(owner.pluginPlanRecords.get(key) === record) { "The execution record does not belong to this owner and entry" }
  val originalDirectoryName = record.requireOriginalLayout(entry.layout(key.variant))
  require(
    record.variant.id == key.variant && record.plan.projection.plugin == entry.mainModule && record.plan.projection.variant == key.variant
  ) { "The execution record has a stale plugin or variant" }
  val platform = configuration.targetPlatform
  val distribution = if (platform == null) {
    require(key.variant.isEmpty()) { "A neutral execution requires the neutral record" }
    null
  }
  else {
    val distribution = requireNotNull(record.variant.distribution) { "Execution requires an exact platform variant" }
    require(distribution in SUPPORTED_DISTRIBUTIONS) { "Unsupported execution distribution: $distribution" }
    val recordPlatform = distHostPlatform(distribution)
    require(platform == recordPlatform && key.variant == platform) { "The execution target platform does not match the record: $recordPlatform" }
    distribution
  }
  checkExecutionName(entry.product)
  checkExecutionPathComponent(originalDirectoryName)
  checkExecutionName(configuration.name)
  checkExecutionName(configuration.componentName)
  val inCommunity = configuration.packageLabel.startsWith(COMMUNITY_REPOSITORY_PREFIX)
  require(configuration.packageLabel.startsWith("//") || inCommunity) { "Execution declarations must sit in a package of either half" }
  checkExecutionLabel("${configuration.packageLabel}:probe")
  val planPackage = configuration.planPackage
  require(planPackage != configuration.packageLabel) { "The plan package of ${configuration.name} is stated although it is the package of the call" }
  if (planPackage.isNotEmpty()) {
    checkExecutionLabel("$planPackage:probe")
  }
  val plan = record.plan
  requireNotNull(record.preparationRecipe) { "The execution record is incomplete: no preparation recipe" }
  val selected = plan.selectedPlan()
  val directFiles = extractDirectPlainCopyFiles(plan, record.preparationRecipe?.operations.orEmpty()).files
  val remainderSelected = record.fileProjection.plan(plan.reusableArtifacts)
  val remainderRequiredInputs = remainderSelected.requiredInputs.toHashSet()
  val executablePatterns = TreeSet<String>(pluginExecutables(entry.layout(key.variant), distribution, selected.assets.map { it.asset }))
  for (directFile in directFiles) {
    if (directFile.executable && executablePatterns.none { matchesExecutableGlob(it, directFile.destination) }) {
      executablePatterns.add(directFile.destination)
    }
  }
  val executables = executablePatterns.toList()
  files.checkExecutionGraph(key, record, configuration.graph)

  val raw = LinkedHashMap<String, DistPluginRawInput>()
  val labels = HashSet<String>()
  val directLabels = HashSet<String>()
  val identities = HashSet<String>()
  val artifacts = plan.catalogue.artifacts.associateBy { it.id }
  require(artifacts.size == plan.catalogue.artifacts.size) { "Duplicate catalogue artifact IDs" }
  for (input in plan.requiredRawInputs) {
    checkExecutionId(input.id)
    checkExecutionLabel(input.label)
    checkExecutionPathComponent(input.fileName)
    require(raw.put(input.id, input) == null && identities.add(devBuildPathIdentity(input.id))) { "Duplicate or aliased input ID: ${input.id}" }
    val labelIdentity = devBuildPathIdentity(input.label)
    labels.add(labelIdentity)
    require(input.sourceTreePrefix != null || directLabels.add(labelIdentity)) {
      "Duplicate or aliased input label: ${input.label}"
    }
    val artifact = artifacts.get(input.id)
    require(input.kind in setOf("archive", "file", "directory") && artifact?.kind == input.kind && artifact.fileName == input.fileName) {
      "The input metadata differs from its owner: ${input.id}"
    }
  }
  val libraries = plan.catalogue.libraries.filter { it.id != null }.associateBy { requireNotNull(it.id) }
  require(libraries.size == plan.catalogue.libraries.count { it.id != null }) { "Duplicate catalogue library IDs" }
  val (requiredLibraries, requiredRaw) = selected.requiredInputs.partition { it in libraries }
  require(requiredRaw == raw.keys.toList()) { "The execution record has stale ordered input ownership" }
  require(requiredLibraries == plan.requiredLibraries) { "The execution record has stale ordered library ownership" }
  // The remainder action reads every catalogue artifact, so the derivation must name each raw input and library once.
  val remainderIds = record.remainderInputs
  require(remainderIds.distinct().size == remainderIds.size && remainderIds.toSet() == raw.keys + requiredLibraries) {
    "The execution record has unowned raw inputs"
  }

  val compiled = plan.catalogue.moduleRoots.values.flatten().toHashSet()
  val resources = raw.keys.filterNotTo(LinkedHashSet()) { it in compiled }
  val descriptorLabel = configuration.descriptorLabel
  require(
    configuration.descriptorVariant.isEmpty() || platform != null && (
      configuration.descriptorVariant == platform ||
      configuration.descriptorVariant == platform.substringBeforeLast('_') ||
      configuration.descriptorVariant == platform.substringAfterLast('_'))
  ) {
    "The descriptor variant does not serve ${platform ?: "every platform"}"
  }
  checkExecutionLabel(descriptorLabel)
  val descriptorInput = raw.values.singleOrNull { it.label == descriptorLabel }
  require(descriptorInput?.kind == "file" && descriptorInput.id !in compiled) {
    "The descriptor target must be one owned generated file"
  }
  resources.add(descriptorInput.id)
  require(resources.all { it in raw && it !in compiled }) { "Resource inputs must name owned source inputs, not compiled modules or libraries" }
  // A library reaches the catalogue as its container label, which is also its ID. The catalogue rule expands it to
  // the member jars, so no member is a raw input of the same chain.
  for (library in requiredLibraries) {
    checkExecutionId(library)
    checkExecutionLabel(library)
    require(identities.add(devBuildPathIdentity(library))) { "Library and artifact IDs collide: $library" }
    require(directLabels.add(devBuildPathIdentity(library))) { "Duplicate or aliased library label: $library" }
    labels.add(devBuildPathIdentity(library))
    val member = libraries.getValue(library).files.firstOrNull { it in raw }
    require(member == null) { "Library '$library' is required as a whole, and its member '$member' is a raw input too" }
  }

  // A reused jar is keyed by its module. The chain names the `content_module_jar` target; both rules read the module
  // name from its provider. The recipe of the matched asset must equal the recipe the target packs: the verdict of the
  // section owner is the one place that states it, and this check is the generation-time guard of that equality.
  val canonical = owner.verdicts.contentModuleJarLabels
  val reused = plan.reusedModules
  require(reused.distinct().size == reused.size) { "The execution record has a duplicate reused module" }
  val independent = LinkedHashMap<String, String>()
  for (artifact in plan.reusableArtifacts) {
    val binding = requireNotNull(canonical.get(artifact.module)) { "The reused module has no content_module_jar target: ${artifact.module}" }
    require(binding.canonicalArtifact == artifact) {
      "The reused jar of '${artifact.module}' does not match the recipe its content_module_jar target packs"
    }
    checkExecutionLabel(binding.label)
    require(independent.put(binding.label, artifact.module) == null) { "Duplicate independent provider: ${binding.label}" }
    val excluded = devBuildPathIdentity(binding.label)
    require(excluded !in labels && devBuildPathIdentity(descriptorLabel) != excluded) {
      "An independent artifact overlaps a raw input or descriptor: ${binding.label}"
    }
  }
  val names = listOf("graph", "catalogue", "remainder", "component").associateWith { "${configuration.name}_$it" }
  val sourceTrees = raw.values.filter { it.sourceTreePrefix != null }
  val declarations = names.values.map { "${configuration.packageLabel}:$it" }
  val graphLabels = listOf(configuration.graph.projection)
  graphLabels.forEach(::checkExecutionLabel)
  val inputs = buildList {
    raw.values.mapTo(this) { it.label }
    addAll(requiredLibraries)
    addAll(independent.keys)
    add(descriptorLabel)
  }
  val inputIdentities = inputs.mapTo(HashSet(), ::devBuildPathIdentity)
  val graphIdentities = graphLabels.map(::devBuildPathIdentity)
  require(graphIdentities.distinct().size == graphIdentities.size && graphIdentities.none { it in inputIdentities }) {
    "A graph file collides with an input label"
  }
  val dependencies = inputs + graphLabels
  require(declarations.map(::devBuildPathIdentity).none { it in dependencies.map(::devBuildPathIdentity) }) { "An execution target collides with an input label" }
  // The macro derives the chain stem, the component name, the plan file label and the descriptor's catalogue ID. Its
  // inputs are the main module, the chain class, the plan class, the plan package, the platform and `platform_plans`.
  // The checked-in values must be what it derives, or a chain would read another plugin's plan.
  val chainClass = configuration.chainClass
  if (chainClass.isNotEmpty()) checkExecutionName(chainClass)
  require(configuration.name == distChainStem(entry.mainModule, chainClass, platform)) {
    "The chain stem of ${configuration.name} does not follow `<main module>[.<chain class>][_<platform>]`"
  }
  require(configuration.componentName == entry.mainModule) { "The component name of ${configuration.name} is not its main module" }
  val platformValues = configuration.graph.platformValues
  val folded = configuration.graph.folded
  require(platform != null || !folded) { "The chain ${configuration.name} serves every platform but reads a folded plan file" }
  require(folded || platformValues.isEmpty()) { "The chain ${configuration.name} states platform values without a folded plan file" }
  val planClass = configuration.graph.planClass
  if (planClass.isNotEmpty()) checkExecutionName(planClass)
  val planClassSuffix = if (planClass.isEmpty()) "" else ".$planClass"
  val planPackageLabel = planPackage.ifEmpty { configuration.packageLabel }
  val stem = "$planPackageLabel:${entry.mainModule}$planClassSuffix${if (platform != null && !folded) ".$platform" else ""}"
  require(configuration.graph.projection == "$stem$PLAN_FILE_SUFFIX") {
    "The plan file of ${configuration.name} does not follow `<plan package>:<main module>[.<plan class>]$PLAN_FILE_SUFFIX` for a folded or neutral plan " +
    "and `<plan package>:<main module>[.<plan class>].<platform>$PLAN_FILE_SUFFIX` for a refused fold"
  }
  require(descriptorInput.id == distDescriptorInputId(entry.mainModule)) {
    "The descriptor of ${configuration.name} has the catalogue ID ${descriptorInput.id}"
  }
  val directoryName = if (originalDirectoryName == derivedPluginDirectoryName(entry.mainModule)) "" else originalDirectoryName
  val destinations = files.assetDestinations(key, record)
  val outputs = distRemainderOutputs(remainderSelected, destinations)
  // An input with a condition reaches the chain only when its `config_setting` matches. Otherwise the chain omits each
  // asset that copies the input, by its destination. Such an asset reads no other input.
  val conditionalInputs = raw.values.filter { it.condition != null }
  for (input in conditionalInputs) {
    checkExecutionLabel(requireNotNull(input.condition))
  }
  val conditionalAssets = remainderSelected.assets.zip(destinations).mapNotNull { (planned, destination) ->
    val conditions = planned.asset.inputs.mapNotNull { raw.get(it)?.condition }
    if (conditions.isEmpty()) {
      return@mapNotNull null
    }
    require(conditions.size == planned.asset.inputs.size && conditions.distinct().size == 1 && planned.artifact == null) {
      "The asset '$destination' of ${configuration.name} reads an input with a condition, so it reads no other input"
    }
    destination to conditions.first()
  }
  require(plan.projection.preparationRoots.isEmpty()) { "The plan of ${configuration.name} states a preparation root, which has no destination" }
  // The macro reads the jar of each reused artifact from its owner label, so the owner labels are stated once. A source tree is keyed by its artifact ID, so one target can serve two IDs with different prefixes.
  // A call in a community package names a label as a community package spells it. An ID keeps its spelling, because
  // the plan file keeps it. A chain that reads a plan file of a community package spells a label-shaped ID as that
  // package does, because the ultimate half reuses such a plan file as the community half wrote it.
  val communityPass = owner.index.planPackageIsCommunity
  // The community calls state a repository of one chain with the platform token, and this chain names its platform.
  val callRepositories = files.homes.get(entry.mainModule)?.callRepositories.orEmpty()
    .mapTo(HashSet()) { if (platform == null) it else it.replace(PLATFORM_TOKEN, platform) }
  if (inCommunity) {
    require(isCommunityCallLabel(descriptorLabel, communityPass) && planPackage.isEmpty()) {
      "A community call names an ultimate descriptor or plan package: ${configuration.name}"
    }
  }
  val label: (String) -> String = { if (inCommunity) communityCallLabel(it, communityPass, callRepositories) else it }
  val planInCommunity = planPackage.ifEmpty { configuration.packageLabel }.startsWith(COMMUNITY_REPOSITORY_PREFIX)
  val id: (String) -> String = { if (planInCommunity && "//" in it) communityCallLabel(it, communityPass, callRepositories) else it }
  val arguments = listOf(
    "main_module" to executionQuote(entry.mainModule),
    "descriptor" to executionQuote(label(descriptorLabel)),
    "directory_name" to executionQuote(directoryName),
    "plan_class" to executionQuote(planClass),
    "chain_class" to executionQuote(chainClass),
    "plan_package" to executionQuote(planPackage),
    "source_tree_targets" to executionDictionary(sourceTrees.map { input -> input.id to executionQuote(label(input.label)) }),
    "source_tree_prefixes" to executionDictionary(sourceTrees.map { input -> input.id to executionQuote(requireNotNull(input.sourceTreePrefix)) }),
    "optional_source_trees" to executionStrings(sourceTrees.filter { it.optionalSourceTree }.map(DistPluginRawInput::id)),
    "artifact_inputs" to executionDictionary(raw.values.filter { it.id !in resources }.map { label(it.label) to executionQuote(it.id) }),
    "resource_inputs" to executionDictionary(
      raw.values.filter { it.id in resources && it.sourceTreePrefix == null && it.id != descriptorInput.id && it.id in remainderRequiredInputs }
        .map { label(it.label) to executionQuote(it.id) }
    ),
    "libraries" to executionDictionary(requiredLibraries.map { label(it) to executionQuote(id(it)) }),
    "independent_artifacts" to executionStrings(independent.keys.map(label)),
    "remainder_files" to executionDictionary(outputs.files.map { (destination, modules) -> destination to executionStrings(modules, indent = 8) }),
    "remainder_trees" to executionStrings(outputs.trees),
    "remainder_executables" to executionStrings(outputs.executables),
    "conditional_inputs" to executionDictionary(conditionalInputs.map { it.id to executionQuote(label(requireNotNull(it.condition))) }),
    "conditional_assets" to executionDictionary(conditionalAssets.map { (destination, condition) -> destination to executionQuote(label(condition)) }),
    "independent_destinations" to executionDictionary(outputs.independentDestinations.map { (key, destination) -> key to executionQuote(destination) }),
    "stamp_class_modes" to executionStrings(configuration.stampClassModes),
  ) + (if (configuration.embedContentModules) emptyList() else listOf("embed_content_modules" to "False"))
  return DistPluginExecutionVariant(
    platform = platform,
    arguments = arguments,
    componentLabel = "${configuration.packageLabel}:${names.getValue("component")}",
    platformValues = platformValues,
    folded = folded,
    executables = executables,
    files = directFiles.associateTo(LinkedHashMap()) { it.destination to label(it.label) },
  )
}

private const val PLATFORM_TOKEN = "{platform}"

/**
 * The outputs of one remainder, in plan order. [files] maps the destination of each file asset that the packer writes to
 * the modules of the asset. [trees] holds the destination of each tree asset that it writes. [executables] holds the
 * files with the executable mode. [independentDestinations] maps a reused module to the destination of its jar outside
 * `lib/modules/<module>.jar`, and `native-tree:<module>` to the destination of each native tree.
 */
internal class DistRemainderOutputs(
  @JvmField val files: List<Pair<String, List<String>>>,
  @JvmField val trees: List<String>,
  @JvmField val executables: List<String>,
  @JvmField val independentDestinations: List<Pair<String, String>>,
)

/**
 * The outputs of [plan], so the remainder declares each one at analysis. [destinations] holds the destination of each
 * asset as the plan file states it, so a `{platform:<name>}` slot stays a slot. A link asset and a directory asset are
 * refused, because the packer writes neither.
 */
internal fun distRemainderOutputs(plan: PluginPackingPlan, destinations: List<String>): DistRemainderOutputs {
  require(destinations.size == plan.assets.size) { "Plugin '${plan.plugin}' states ${destinations.size} destinations for ${plan.assets.size} assets" }
  val files = ArrayList<Pair<String, List<String>>>()
  val trees = ArrayList<String>()
  val executables = ArrayList<String>()
  val independent = ArrayList<Pair<String, String>>()
  for ((index, planned) in plan.assets.withIndex()) {
    val asset = planned.asset
    val destination = destinations.get(index)
    require(asset.symlinkTarget == null && asset.kind in setOf("file", "tree")) {
      "Plugin '${plan.plugin}' has the ${asset.kind} asset '${asset.destination}', and the packer writes only files and trees"
    }
    val owner = planned.artifact
    if (owner != null) {
      if (isNativeTreeAsset(asset)) {
        independent.add("$NATIVE_TREE_INPUT_PREFIX${owner.module}" to destination)
      }
      else if (destination != "lib/modules/${owner.module}.jar") {
        independent.add(owner.module to destination)
      }
      continue
    }
    if (asset.kind == "tree") {
      trees.add(destination)
      continue
    }
    files.add(destination to asset.recipe?.sources.orEmpty().filter { it.kind == "module" }.map { it.input }.distinct())
    if ((asset.mode and 0b001_001_001) != 0) {
      executables.add(destination)
    }
  }
  return DistRemainderOutputs(files = files, trees = trees, executables = executables, independentDestinations = independent)
}

/**
 * Whether a community package can name [label] in its community spelling: a label of `@community`, of `@lib`, or of a
 * repository in [callRepositories]. An ultimate label is spelled `//` here, so a community call cannot state it.
 * In the [communityPass], a `//` label is a label of the community checkout, so a community call can state it too.
 *
 * [callRepositories] are the repositories that the community calls of one plugin name, such as a `dev_launch_*`
 * download repository. Bazel loads these calls in the community module, so the community module can see each of these
 * repositories. The generator reads them from the calls and not from `community/MODULE.bazel`.
 */
internal fun isCommunityCallLabel(label: String, communityPass: Boolean = false, callRepositories: Set<String> = emptySet()): Boolean {
  return label.startsWith(COMMUNITY_REPOSITORY_PREFIX) || label.startsWith("@lib//") || communityPass && label.startsWith("//") ||
         labelRepository(label)?.let { it in callRepositories } == true
}

/** The repository that [label] names as `@<repository>//`, or `null` for a label without a repository. */
internal fun labelRepository(label: String): String? {
  if (!label.startsWith("@")) return null
  return label.substring(1).substringBefore("//", missingDelimiterValue = "").ifEmpty { null }
}

/**
 * [label] as a community package spells it: `@community//x:y` is `//x:y`, and every other label keeps its spelling. In
 * the [communityPass], every label comes from the community model, so a call can name it. Another pass can name only a
 * community call label, see [isCommunityCallLabel].
 */
private fun communityCallLabel(label: String, communityPass: Boolean, callRepositories: Set<String>): String {
  require(communityPass || isCommunityCallLabel(label, callRepositories = callRepositories)) { "A community call cannot name '$label'" }
  return if (label.startsWith(COMMUNITY_REPOSITORY_PREFIX)) "//" + label.removePrefix(COMMUNITY_REPOSITORY_PREFIX) else label
}

/**
 * The chain stem `dist_complex_plugin` derives: `<main module>[.<chain class>][_<platform>]`. The component, the
 * graph, the catalogue and the remainder of one chain add their suffix to it.
 */
internal fun distChainStem(mainModule: String, chainClass: String, platform: String?): String {
  val classSuffix = if (chainClass.isEmpty()) "" else ".$chainClass"
  return "$mainModule$classSuffix${if (platform == null) "" else "_$platform"}"
}

/** The arguments the macro substitutes the platform token in. Every other argument must not vary with the platform. */
private val PLATFORM_ARGUMENTS = java.util.Set.of(
  "descriptor", "artifact_inputs", "resource_inputs", "libraries", "source_tree_targets", "source_tree_prefixes", "optional_source_trees", "independent_artifacts",
)

/**
 * Renders the `dist_complex_plugin` calls of one plugin. The chains with a folded plan file and the chains with a plan
 * file per platform render apart, because a partial fold leaves some platforms with a file of their own. In each of the
 * two sets, one call declares every chain when the chains differ only in the platform token. Otherwise each chain
 * keeps a call of its own, so the difference stays visible in the generated file instead of hidden behind a fallback.
 * A call whose chains keep a plan file per platform states `platform_plans = True`. A call whose chains have a folded
 * plan file with slots states the slot values of each of its platforms in `platform_values`. A folded plan file
 * without a slot states neither. The calls follow the order of the first chain of each set.
 *
 * The calls are top-level statements of a `BUILD.bazel`: each ends with one newline, one blank line separates two
 * calls, and the text has no leading blank line.
 */
internal fun renderDistPluginExecutionCalls(mainModule: String, variants: List<DistPluginExecutionVariant>): String {
  require(variants.isNotEmpty()) { "Plugin '$mainModule' has no execution chain" }
  for (variant in variants) {
    for ((name, value) in variant.arguments) {
      require(PLATFORM_TOKEN !in value) { "Plugin '$mainModule' states the platform token in $name: $value" }
    }
  }
  // Every chain with a folded plan file states the same slots. A chain with a plan file per platform states none.
  require(variants.filter { it.folded }.map { it.platformValues.keys }.distinct().size <= 1) {
    "Plugin '$mainModule' states different plan slots across its chains"
  }
  require(variants.none { !it.folded && it.platformValues.isNotEmpty() }) { "Plugin '$mainModule' states plan slot values without a folded plan file" }
  val calls: List<RenderedCall> = if (variants.size == 1 && variants.single().platform == null) {
    require(variants.single().platformValues.isEmpty()) { "Plugin '$mainModule' states plan slot values on a chain that serves every platform" }
    listOf(RenderedCall(emptyList(), variants.single().arguments, variants.single().folded))
  }
  else {
    for (variant in variants) {
      requireNotNull(variant.platform) { "Plugin '$mainModule' mixes a neutral chain with platform chains" }
    }
    variants.groupBy { it.folded }.flatMap { (folded, set) ->
      val masked = set.map { variant ->
        variant.arguments.map { (name, value) ->
          name to (if (name in PLATFORM_ARGUMENTS) value.replace(requireNotNull(variant.platform), PLATFORM_TOKEN) else value)
        }
      }
      if (masked.distinct().size == 1) {
        listOf(RenderedCall(set.map { requireNotNull(it.platform) }, masked.first(), folded))
      }
      else {
        set.map { RenderedCall(listOf(requireNotNull(it.platform)), it.arguments, folded) }
      }
    }
  }
  val valuesByPlatform = variants.filter { it.platform != null }.associate { requireNotNull(it.platform) to it.platformValues }
  val executablesByPlatform = variants.associate { it.platform.orEmpty() to it.executables }
  val filesByPlatform = variants.associate { it.platform.orEmpty() to it.files }
  return buildString {
    for ((platforms, arguments, folded) in calls) {
      val platformValues = executionPlatformValues(platforms.associateWith { valuesByPlatform.getValue(it) })
      val platformPlans = if (platforms.isNotEmpty() && !folded) listOf("platform_plans" to "True") else emptyList()
      val executables = if (platforms.isEmpty()) {
        executionStrings(executablesByPlatform.getValue(""))
      }
      else {
        executionDictionary(platforms.sorted().mapNotNull { platform ->
          executablesByPlatform.getValue(platform).takeIf { it.isNotEmpty() }?.let { platform to executionStrings(it, indent = 8) }
        })
      }
      val renderedFiles = renderExecutionFiles(platforms, filesByPlatform)
      executionCall(
        "dist_complex_plugin",
        arguments + ("platforms" to executionStrings(platforms)) + ("platform_values" to platformValues) + platformPlans + ("files" to renderedFiles) + ("executables" to executables),
      )
    }
  }.removePrefix("\n")
}

/**
 * Renders `files` for a `dist_complex_plugin` call: `{dest: label}` when neutral or when all platforms of the call
 * share one map (after replacing each platform with `{platform}`), otherwise `{platform: {dest: label}}` without empty
 * platforms.
 */
private fun renderExecutionFiles(platforms: List<String>, filesByPlatform: Map<String, Map<String, String>>): String {
  if (platforms.isEmpty()) {
    return executionDictionary(filesByPlatform.getValue("").toSortedMap().map { (dest, lbl) -> dest to executionQuote(lbl) })
  }
  val present = platforms.sorted().mapNotNull { platform ->
    filesByPlatform.getValue(platform).takeIf { it.isNotEmpty() }?.let { platform to it }
  }
  if (present.isEmpty()) return "{}"
  if (present.size == platforms.size && present.all { (_, map) -> map.entries.none { PLATFORM_TOKEN in it.key || PLATFORM_TOKEN in it.value } }) {
    val masked = present.map { (platform, map) ->
      map.entries.associateTo(LinkedHashMap()) { (dest, lbl) -> dest.replace(platform, PLATFORM_TOKEN) to lbl.replace(platform, PLATFORM_TOKEN) }
    }
    if (masked.distinct().size == 1) {
      return executionDictionary(masked.first().toSortedMap().map { (dest, lbl) -> dest to executionQuote(lbl) })
    }
  }
  return executionDictionary(present.map { (platform, map) ->
    platform to executionDictionary(map.toSortedMap().map { (dest, lbl) -> dest to executionQuote(lbl) }, indent = 8)
  })
}

/**
 * The `dist_complex_plugin` calls of [calls] with each multi-line argument value that two or more calls state alike
 * written once, as a private constant before the first call.
 *
 * The constant is `_<ARGUMENT>` when the calls share one value of the argument, and `_<ARGUMENT>_<n>` otherwise, with
 * `n` counting the shared values of the argument from 1 in the order of their first call. A value that only one call
 * states stays inline, so a call states inline only what differs from the other calls. Every other statement of
 * [calls] stays as it is. [calls] is the text of [renderDistPluginExecutionCalls], and it must hold no such constant.
 */
internal fun shareComplexPluginArguments(calls: String): String {
  val lines = calls.split('\n')
  // Each call as the index of its line `dist_complex_plugin(`, and each of its arguments as the name, the value and its line range.
  class Argument(val name: String, val value: String, val first: Int, val last: Int)

  val parsedCalls = ArrayList<List<Argument>>()
  var index = 0
  while (index < lines.size) {
    if (lines.get(index) != "dist_complex_plugin(") {
      index++
      continue
    }
    val arguments = ArrayList<Argument>()
    index++
    while (lines.get(index) != ")") {
      val line = lines.get(index)
      val match = requireNotNull(Regex("^ {4}([a-z_]+) = (.*)$").matchEntire(line)) { "Not an argument line of a call: '$line'" }
      val name = match.groupValues.get(1)
      val head = match.groupValues.get(2)
      if (head.endsWith(",")) {
        arguments.add(Argument(name, head.removeSuffix(","), index, index))
        index++
        continue
      }
      val closing = if (head.endsWith("[")) "    ]," else if (head.endsWith("{")) "    }," else error("Not an argument line of a call: '$line'")
      val first = index
      while (lines.get(index) != closing) index++
      val value = (listOf(head) + lines.subList(first + 1, index + 1).map { it.removePrefix("    ") }).joinToString("\n").removeSuffix(",")
      arguments.add(Argument(name, value, first, index))
      index++
    }
    parsedCalls.add(arguments)
    index++
  }
  // The shared values of each argument in the order of their first call, with the calls that state each one.
  val owners = LinkedHashMap<String, LinkedHashMap<String, Int>>()
  for (arguments in parsedCalls) {
    for (argument in arguments) {
      if ('\n' in argument.value) {
        owners.computeIfAbsent(argument.name) { LinkedHashMap() }.merge(argument.value, 1, Int::plus)
      }
    }
  }
  val constants = LinkedHashMap<Pair<String, String>, String>()
  for ((name, values) in owners) {
    val shared = values.filterValues { it > 1 }.keys.toList()
    for ((ordinal, value) in shared.withIndex()) {
      constants.put(name to value, "_" + name.uppercase() + if (shared.size == 1) "" else "_${ordinal + 1}")
    }
  }
  if (constants.isEmpty()) {
    return calls
  }
  val replacements = HashMap<Int, Argument>()
  for (argument in parsedCalls.flatten()) {
    if (constants.containsKey(argument.name to argument.value)) {
      replacements.put(argument.first, argument)
    }
  }
  return buildString {
    for ((key, name) in constants) {
      append(name).append(" = ").append(key.second).append("\n\n")
    }
    var line = 0
    while (line < lines.size) {
      val argument = replacements.get(line)
      if (argument == null) {
        append(lines.get(line))
        if (line < lines.size - 1) append('\n')
        line++
        continue
      }
      append("    ").append(argument.name).append(" = ").append(constants.getValue(argument.name to argument.value)).append(",\n")
      line = argument.last + 1
    }
  }
}

/** One `dist_complex_plugin` call: its platforms, empty for a neutral chain, its arguments and whether its plan file is folded. */
private data class RenderedCall(
  val platforms: List<String>,
  val arguments: List<Pair<String, String>>,
  val folded: Boolean,
)

/**
 * `{platform: {slot: value}}` in `HOST_PLATFORMS` order, which is the alphabetical order of the ids, with the slots
 * sorted by name. `{}` when the platforms of the call state no slot: a folded plan file without a slot, or a plan file
 * per platform.
 */
private fun executionPlatformValues(valuesByPlatform: Map<String, Map<String, String>>): String {
  if (valuesByPlatform.values.all { it.isEmpty() }) return "{}"
  return executionDictionary(valuesByPlatform.keys.sorted().map { platform ->
    platform to executionDictionary(valuesByPlatform.getValue(platform).toSortedMap().map { (slot, value) -> slot to executionQuote(value) }, indent = 8)
  })
}

private fun checkExecutionName(value: String) {
  require(
    value.isNotBlank() && value !in setOf(".", "..") && !value.endsWith('.') &&
          value.all { it.isLetterOrDigit() || it in "._-" } &&
          !Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?").matches(value)) { "Unsafe execution name: '$value'" }
}

private fun checkExecutionPathComponent(value: String) {
  require(
    value.isNotBlank() && value == value.trim() && value !in setOf(".", "..") && !value.endsWith('.') &&
          value.none { it.isISOControl() || it.isWhitespace() && it != ' ' || it in "/\\:\"'<>|?*" } &&
          !Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?").matches(value)) { "Unsafe execution path component: '$value'" }
}

private fun checkExecutionId(value: String) {
  require(value.isNotBlank() && value == value.trim() && value.none { it.isISOControl() }) { "Unsafe input ID: '$value'" }
}

private fun checkExecutionLabel(value: String) {
  val match = Regex("(?:@[A-Za-z0-9._+-]+)?//([^:]*):([^:]+)").matchEntire(value)
  require(
    match != null && value.none { it.isWhitespace() || it.isISOControl() || it in "\\\"'" } &&
          (match.groupValues.get(1).isEmpty() || match.groupValues.get(1).split('/').none { it in setOf("", ".", "..") }) &&
          match.groupValues.get(2).split('/').none { it in setOf("", ".", "..") }) { "Unsafe execution label: '$value'" }
}

private fun executionQuote(value: String): String = quoteStarlarkString(value)

private fun executionStrings(values: List<String>, indent: Int = 4): String {
  if (values.size <= 1) return values.joinToString(", ", "[", "]", transform = ::executionQuote)
  val prefix = " ".repeat(indent)
  return values.joinToString("\n", "[\n", "\n$prefix]") { "$prefix    ${executionQuote(it)}," }
}

/** The entries stand [indent] plus four spaces deep, and the closing brace stands [indent] spaces deep. */
private fun executionDictionary(values: List<Pair<String, String>>, indent: Int = 4): String {
  if (values.isEmpty()) return "{}"
  val prefix = " ".repeat(indent)
  return values.joinToString("\n", "{\n", "\n$prefix}") { "$prefix    ${executionQuote(it.first)}: ${it.second}," }
}

/** An argument at its macro default is not stated. An empty input-id list is one such argument. */
private val DEFAULT_ARGUMENT_VALUES = java.util.Set.of("[]", "{}", "\"\"")

/**
 * The argument order of a call in a `BUILD.bazel` is the buildifier order: `name` first, and every other argument in
 * name order. So `main_module` stands among the others, and `platform_plans` and `platform_values` precede `platforms`.
 */
private const val LEADING_ARGUMENT = "name"

private fun StringBuilder.executionCall(rule: String, attributes: List<Pair<String, String>>) {
  if (!endsWith("\n\n")) append('\n')
  append("$rule(\n")
  val ordered = attributes.filterNot { it.second in DEFAULT_ARGUMENT_VALUES }
    .sortedWith(compareBy<Pair<String, String>> { it.first != LEADING_ARGUMENT }.thenBy { it.first })
  for ((name, value) in ordered) append("    $name = $value,\n")
  append(")\n")
}
