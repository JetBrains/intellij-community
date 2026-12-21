@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.util.putMoreLikelyPluginJarsFirst
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.dev.DevPluginPreparationOperation
import org.jetbrains.intellij.build.dist.JarWriterRecipe
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS
import org.jetbrains.intellij.build.impl.SupportedDistribution
import java.nio.file.FileSystems
import java.nio.file.Path
import java.util.Collections
import java.util.TreeSet

/**
 * The plans of one plugin in one product, with the platform axis folded.
 *
 * [records] and [layouts] are keyed by the variant id. A plugin whose six platform plans agree holds one record keyed
 * by the empty string. A plugin with a platform-specific asset or layout holds one record per platform.
 */
internal class DistPluginPlanEntry(
  @JvmField val product: String,
  @JvmField val tier: DistPluginTier,
  @JvmField val mainModule: String,
  layouts: Map<String, PluginLayout>,
  records: Map<String, DistPluginPlanRecord>,
  /** Whether the entry holds the published variant of the plugin, see [DistPluginRequest.published]. */
  @JvmField val published: Boolean = false,
) {
  @JvmField val layouts: Map<String, PluginLayout> = Collections.unmodifiableMap(LinkedHashMap(layouts))
  @JvmField val records: Map<String, DistPluginPlanRecord> = Collections.unmodifiableMap(LinkedHashMap(records))

  init {
    require(layouts.keys == records.keys && records.isNotEmpty()) { "Plugin '$mainModule' has records and layouts for different variants" }
    require(layouts.values.all { it.mainModule == mainModule }) { "Plugin '$mainModule' has a layout of another plugin" }
  }

  val isNeutral: Boolean
    get() = records.keys == setOf("")

  fun key(variant: String): DistPluginPlanKey = DistPluginPlanKey(product, mainModule, variant, published)

  /** The product of the plan texts and the chain class of the entry, see [DistPluginPlanKey.planProduct]. */
  val planProduct: String
    get() = key("").planProduct

  fun layout(variant: String): PluginLayout = requireNotNull(layouts.get(variant)) { "Plugin '$mainModule' has no layout for variant '$variant'" }
}

/**
 * The packaging of a plugin that Bazel declares in Starlark and packs without a plan file.
 *
 * [jars] maps each packed destination to its ordered source tokens. A token is a JPS module name, a library container
 * label, or one jar file label. Labels use the ultimate spelling. [moduleJarPaths] names the destination of a reused
 * content module jar that is not `lib/modules/<module>.jar`. [reusedModules] are the content modules whose
 * `content_module_jar` jar the plugin takes as is.
 *
 * [files] maps the destination of each verbatim copy to the label of its source, in the ultimate spelling. A destination
 * in [filePrefixes] is a directory copy, and the value is the repository-relative prefix of the source tree. A destination
 * in [treeFiles] copies the one directory artifact of its label. Every other destination is a single file.
 *
 * [executables] are the `java.nio` globs, relative to the plugin directory, of the files with the executable bit: the
 * patterns of [pluginExecutables] for every distribution, and each single-file copy of mode 493.
 */
internal class DistSimplePackaging(
  @JvmField val mainModule: String,
  @JvmField val pluginDirectory: String,
  @JvmField val jars: Map<String, List<String>>,
  @JvmField val moduleJarPaths: Map<String, String>,
  @JvmField val reusedModules: List<String>,
  /** Whether the plugin's own package cannot state a token, so the ultimate product package declares the packaging. */
  @JvmField val crossHalf: Boolean,
  /**
   * The label of each reused jar whose `content_module_jar` call is relocated, keyed by module and sorted. The own
   * section states it, because the macro derives any other label from the package of the module.
   */
  @JvmField val contentModuleJarLabels: Map<String, String>,
  /**
   * The classpath order of every jar, or empty when the rule's default order sorts to the same classpath.
   * The default order is the packed jars in `jars` order, then the reused jars in their declaration order.
   */
  @JvmField val classpathJars: List<String>,
  @JvmField val files: Map<String, String>,
  @JvmField val filePrefixes: Map<String, String>,
  @JvmField val executables: List<String>,
  @JvmField val treeFiles: List<String>,
  /**
   * The module tokens that name a test-only module, in token order. The jar of such a module is its `_test_lib.jar`
   * output.
   */
  @JvmField val testModules: List<String>,
  /** Why the packaging is [crossHalf], sorted. Empty for a packaging that its own section states. */
  @JvmField val crossHalfCauses: Set<DistCrossHalfCause> = emptySet(),
) {
  /** Every module a token names, the main module included. */
  val moduleTokens: List<String>
    get() = jars.values.flatten().filter { !isLabelToken(it) }.distinct()

  /** Every library container or jar file label a token names. */
  val labelTokens: List<String>
    get() = jars.values.flatten().filter(::isLabelToken).distinct()
}

internal fun isLabelToken(token: String): Boolean = "//" in token

/** Why the own section of a plugin cannot state its packaging, so a product package states it, see [DistSimplePackaging.crossHalf]. */
internal enum class DistCrossHalfCause {
  /** A jar merges a test-only module, and the own section states only production labels. */
  TEST_MODULES,

  /** The own package declares no descriptor leaf, see [PendingDevSection.leafLeftOut]. */
  NO_OWN_DESCRIPTOR,

  /** The plugin reuses the jar of a content module of the other half, which a community section cannot name. */
  OTHER_HALF_REUSE,

  /** The reused jars differ from the content modules of the section for another reason. */
  REUSE_DIFFERS,

  /** A community plugin reuses a jar whose `content_module_jar` call is relocated. */
  RELOCATED_REUSE,

  /** A jar of a community plugin names a module of the other half. */
  OTHER_HALF_MODULE,

  /** A jar of a community plugin names a library that a community package cannot name. */
  OTHER_HALF_LIBRARY,

  /** A community plugin copies a file that a community package cannot name. */
  OTHER_HALF_FILE,
}

/** The plugin directory the descriptor rule derives when the layout states none. */
internal fun derivedPluginDirectoryName(mainModule: String): String {
  return mainModule.removePrefix("intellij.").removeSuffix(".plugin").replace('.', '-')
}

/** The writer every distribution jar takes: entities merged, and a library manifest kept only for one meaningful source. */
private val DEFAULT_WRITER = JarWriterRecipe(mergeEntities = true)

/**
 * Classifies one folded plan as simple, or returns `null` for a plugin that keeps its plan file.
 *
 * Simple means: one neutral record, no preparation, every asset a jar of mode 420 on the classpath or a plain copy, the
 * default writer, sources that are single-root modules, library containers, single archives and one descriptor patch,
 * and a reuse set that covers the section's content modules minus the modules the jars name. The last rule lets the
 * macro infer reuse from `content_modules` without a second list. A plugin that reuses more is declared cross-half.
 * A plain copy is a `withResource*` file or directory, or a layout callback of one file or one directory, see [plainCopy].
 * No destination sits below another, because the rule refuses a copy that overlaps a jar or another copy.
 *
 * A jar can merge a test-only module of the catalogue. The index must name the test jar of that module. A plugin with
 * such a module is cross-half.
 *
 * [decidesSection] says whether the product is the first product of the baseline residue class of the plugin. The
 * plugin's own section states the packaging of that product. Another product states a different packaging in its product
 * package, which lists every reused jar, so its reuse set may cover fewer content modules than the section names: a
 * frontend product packs no backend content module.
 *
 * [refusedContentModules] are content modules the baseline descriptor refuses. They stay in the section list, and the
 * packer does not ship them. They are not part of the reuse set the section must cover.
 *
 * [relocatedModules] are the modules whose `content_module_jar` call sits in the product package of the ultimate half,
 * see [DistBuildSections.relocatedContentModuleJarCalls]. An ultimate section states the label of such a jar in
 * [DistSimplePackaging.contentModuleJarLabels]. A community section cannot name that package, so a community plugin
 * that reuses such a jar is declared cross-half. [contentModuleJarLabel] gives the label of the jar of a reused module.
 */
internal fun classifySimplePluginPackaging(
  entry: DistPluginPlanEntry,
  descriptorInput: String,
  contentModuleNames: List<String>,
  ownDescriptorDeclared: Boolean,
  contentModuleJarModules: Set<String>,
  index: DistBazelIndex,
  decidesSection: Boolean,
  refusedContentModules: Set<String> = emptySet(),
  relocatedModules: Set<String> = emptySet(),
  explicitContentModuleJarModules: Set<String> = relocatedModules,
  contentModuleJarLabel: (String) -> String? = { index.contentModuleJarLabel(it, dependentIsCommunity = index.planPackageIsCommunity) },
): DistSimplePackaging? {
  if (!entry.isNeutral) return null
  val record = entry.records.getValue("")
  val plan = record.plan
  val projection = plan.projection
  if (projection.operations.isNotEmpty() || projection.preparationRoots.isNotEmpty()) return null
  val testModules = plan.catalogue.testModules
  val mainModule = entry.mainModule
  val jars = LinkedHashMap<String, List<String>>()
  val moduleJarPaths = LinkedHashMap<String, String>()
  val reused = ArrayList<String>()
  val files = LinkedHashMap<String, String>()
  val filePrefixes = LinkedHashMap<String, String>()
  val executables = TreeSet<String>(pluginExecutables(entry.layout(""), distribution = null, assets = plan.selectedPlan().assets.map { it.asset }))
  val treeFiles = ArrayList<String>()
  val rawInputs = plan.requiredRawInputs.associateBy { it.id }
  var descriptorJars = 0
  for (planned in plan.selectedPlan().assets) {
    val asset = planned.asset
    val recipe = asset.recipe
    if (recipe == null) {
      val copy = plainCopy(asset, rawInputs) ?: return null
      files.put(copy.destination, copy.label)
      copy.prefix?.let { filePrefixes.put(copy.destination, it) }
      if (copy.executable) {
        // A destination is a literal pattern only when it holds no glob character.
        if (copy.destination.any { it in GLOB_CHARACTERS }) return null
        executables.add(copy.destination)
      }
      if (copy.tree) treeFiles.add(copy.destination)
      continue
    }
    if (asset.kind != "file" || asset.mode != 420 || asset.symlinkTarget != null || !asset.classPath) return null
    val artifact = planned.artifact
    if (artifact != null) {
      val owner = artifact.module.takeIf { it in contentModuleJarModules } ?: return null
      if (asset.destination != "lib/modules/$owner.jar") moduleJarPaths.put(owner, asset.destination)
      reused.add(owner)
      continue
    }
    val tokens = ArrayList<String>()
    var sawLibrary = false
    var hasDescriptor = false
    for ((position, source) in recipe.sources.withIndex()) {
      if (source.options.isNotEmpty() && source.kind != "file") return null
      if (source.preparedManifest != null) return null
      when (source.kind) {
        "module" -> {
          if (source.filter != "module-v1" || source.entry.isNotEmpty() || ':' in source.input) return null
          if (index.location(source.input) == null) return null
          // The rule packs a test-only module from its test jar, so the index must name one.
          if (source.input in testModules && testModuleJarTarget(source.input, index.targets) == null) return null
          // The writer puts every module output before the libraries, so a module after a library is not a token order.
          if (sawLibrary) return null
          tokens.add(source.input)
        }
        "library", "archive" -> {
          if (source.filter != "library-v1" || source.entry.isNotEmpty() || !isLabelToken(source.input)) return null
          sawLibrary = true
          if (source.kind == "archive" && !source.input.endsWith(".jar")) return null
          if (source.kind == "library" && source.input.endsWith(".jar")) return null
          tokens.add(source.input)
        }
        "file" -> {
          val next = recipe.sources.getOrNull(position + 1)
          if (source.input != descriptorInput || source.entry != PLUGIN_XML_RELATIVE_PATH || source.options != listOf("patch") ||
              next == null || next.kind != "module" || next.input != mainModule) return null
          hasDescriptor = true
        }
        else -> return null
      }
    }
    if (tokens.isEmpty()) return null
    if (recipe.writer != DEFAULT_WRITER) return null
    if (hasDescriptor) descriptorJars++
    jars.put(asset.destination, tokens)
  }
  if (descriptorJars != 1) return null
  val moduleTokens = jars.values.flatten().filterTo(LinkedHashSet()) { !isLabelToken(it) }
  if (mainModule !in moduleTokens) return null
  fun reusedDestination(module: String): String = moduleJarPaths.get(module) ?: "lib/modules/$module.jar"
  // The rule refuses a destination below another one: a copy under a copied directory, or a copied directory over a jar.
  val destinations = jars.keys + reused.map(::reusedDestination) + files.keys
  if (destinations.any { below -> destinations.any { above -> below.startsWith("$above/") } }) return null
  // The section infers reuse as its content modules minus the modules the jars name. A reused module the section
  // cannot name is a cross-repository member, and the product package then lists every reused jar explicitly.
  // A refused module stays in the section list and is not packed, so it is not part of the reuse set.
  val sectionReuse = contentModuleNames.filterTo(HashSet()) { it !in moduleTokens && it !in refusedContentModules }
  val reusedSet = reused.toSet()
  if (reused.size != reusedSet.size) return null
  if (decidesSection && !reusedSet.containsAll(sectionReuse)) return null
  val sectionIsCommunity = index.isCommunity(mainModule) ?: return null
  val labelTokens = jars.values.flatten().filter(::isLabelToken)
  val relocatedReuse = reused.filter { it in relocatedModules }.sorted()
  val explicitReuse = reused.filter { it in explicitContentModuleJarModules }.sorted()
  val declaredTestModules = moduleTokens.filter { it in testModules }
  // The own section states the production label of each module, and a test module has no production jar.
  val crossHalfCauses = java.util.EnumSet.noneOf(DistCrossHalfCause::class.java)
  if (declaredTestModules.isNotEmpty()) crossHalfCauses.add(DistCrossHalfCause.TEST_MODULES)
  if (!ownDescriptorDeclared) crossHalfCauses.add(DistCrossHalfCause.NO_OWN_DESCRIPTOR)
  if (reusedSet != sectionReuse) {
    // A community section leaves out a content module of the other half, see `sectionContentModuleNames`.
    val otherHalfOnly = sectionIsCommunity && reusedSet.containsAll(sectionReuse) &&
                        (reusedSet - sectionReuse).all { index.isCommunity(it) != true }
    crossHalfCauses.add(if (otherHalfOnly) DistCrossHalfCause.OTHER_HALF_REUSE else DistCrossHalfCause.REUSE_DIFFERS)
  }
  if (sectionIsCommunity) {
    if (relocatedReuse.isNotEmpty()) crossHalfCauses.add(DistCrossHalfCause.RELOCATED_REUSE)
    if (moduleTokens.any { index.isCommunity(it) != true }) crossHalfCauses.add(DistCrossHalfCause.OTHER_HALF_MODULE)
    if (labelTokens.any { !index.canName(it, dependentIsCommunity = true) }) crossHalfCauses.add(DistCrossHalfCause.OTHER_HALF_LIBRARY)
    if (files.values.any { !index.canName(it, dependentIsCommunity = true) }) crossHalfCauses.add(DistCrossHalfCause.OTHER_HALF_FILE)
  }
  val crossHalf = crossHalfCauses.isNotEmpty()
  val pluginDirectory = entry.layout("").directoryName
  // The product package lists the reused jars sorted by the recorded label, so both halves give one order. The own
  // section lists them in content order.
  val declaredReuse = if (crossHalf) {
    reused.sortedBy { index.recordedLabel(contentModuleJarLabel(it) ?: error("Module '$it' has no content_module_jar label")) }
  }
  else {
    contentModuleNames.filter { it in reusedSet }
  }
  // A copy never enters the classpath, so only the jars take part in the order.
  val planDestinations = projection.assets.filter { it.classPath }.map { it.destination }
  val planOrder = orderedClasspath(pluginDirectory, planDestinations)
  val defaultOrder = orderedClasspath(pluginDirectory, jars.keys.toList() + declaredReuse.map(::reusedDestination))
  return DistSimplePackaging(
    mainModule = mainModule,
    pluginDirectory = pluginDirectory,
    jars = Collections.unmodifiableMap(jars),
    moduleJarPaths = Collections.unmodifiableMap(moduleJarPaths),
    reusedModules = java.util.List.copyOf(reused),
    crossHalf = crossHalf,
    contentModuleJarLabels = if (crossHalf) {
      emptyMap()
    }
    else {
      Collections.unmodifiableMap(explicitReuse.associateWithTo(LinkedHashMap()) {
        val label = contentModuleJarLabel(it) ?: error("Module '$it' has no content_module_jar label")
        index.respellLibraryLabel(label, dependentIsCommunity = sectionIsCommunity)
      })
    },
    classpathJars = if (planOrder == defaultOrder) emptyList() else java.util.List.copyOf(planDestinations),
    files = Collections.unmodifiableMap(files),
    filePrefixes = Collections.unmodifiableMap(filePrefixes),
    executables = java.util.List.copyOf(executables),
    treeFiles = java.util.List.copyOf(treeFiles),
    testModules = java.util.List.copyOf(declaredTestModules),
    crossHalfCauses = Collections.unmodifiableSet(crossHalfCauses),
  )
}

/** The characters that the glob subset of `executables` reads as more than a literal. */
private const val GLOB_CHARACTERS = "*?[]{},\\"

/**
 * The executable patterns of a plugin component, without repeats, sorted: the patterns of [layout] for [distribution],
 * or for every supported distribution when [distribution] is `null`, as a component that serves every platform needs.
 *
 * Only a macOS or a Linux build applies the patterns of a plugin, so a Windows distribution adds none. A pattern stays
 * only when one of [assets] can place a file that it matches: a file asset at a matching destination, or a tree asset
 * that the pattern can reach into. So an asset that the distribution omits takes its patterns with it. The collector
 * fails for a stated pattern that matches no file.
 */
internal fun pluginExecutables(layout: PluginLayout, distribution: SupportedDistribution?, assets: List<PluginPackingAsset>): List<String> {
  val distributions = if (distribution == null) SUPPORTED_DISTRIBUTIONS else listOf(distribution)
  val patterns = distributions.filter { it.os != OsFamily.WINDOWS }.flatMapTo(TreeSet()) { layout.executableFiles(it) }
  return patterns.filter { pattern -> assets.any { canPlaceMatch(pattern, it) } }
}

internal fun matchesExecutableGlob(pattern: String, destination: String): Boolean {
  return FileSystems.getDefault().getPathMatcher("glob:$pattern").matches(Path.of(destination))
}

private fun canPlaceMatch(pattern: String, asset: PluginPackingAsset): Boolean {
  return when (asset.kind) {
    "file" -> asset.symlinkTarget == null && matchesExecutableGlob(pattern, asset.destination)
    "tree" -> {
      val tree = asset.destination
      val literal = pattern.substringBefore('*').substringBefore('{')
      tree.isEmpty() || literal.startsWith("$tree/") || "$tree/".startsWith(literal)
    }
    else -> false
  }
}

/**
 * One non-conditional plain-copy file asset of a complex plugin that `dist_complex_plugin` passes directly to
 * `dev_plugin_component` (`files = ...`), bypassing `dev-plan.json` and `plugin-remainder-packer`.
 */
internal class DirectPlainCopyFile(
  @JvmField val destination: String,
  @JvmField val inputId: String,
  @JvmField val label: String,
  @JvmField val executable: Boolean,
)

/**
 * The result of lifting direct plain-copy files out of a complex plugin plan:
 * - [files]: the plain-copy files passed directly to `dist_complex_plugin(files = ...)`.
 * - [liftedAssetIndexes]: indexes in `plan.projection.assets` removed from `dev-plan.json`.
 * - [liftedOperationIds]: operation IDs removed from `dev-plan.json` (`layout-assets` tree operations whose every
 *   entry is a plain-copy file).
 */
internal class DirectPlainCopyExtraction(
  @JvmField val files: List<DirectPlainCopyFile>,
  @JvmField val liftedAssetIndexes: Set<Int>,
  @JvmField val liftedOperationIds: Set<String>,
) {
  companion object {
    val EMPTY: DirectPlainCopyExtraction = DirectPlainCopyExtraction(emptyList(), emptySet(), emptySet())
  }
}

/**
 * Extracts non-conditional plain-copy file assets (both top-level `kind == "file"` assets and pure plain-copy
 * `layout-assets` tree operations with `transform == null`) that can bypass `dev-plan.json` and
 * `plugin-remainder-packer`.
 *
 * Excludes conditional assets, directory/source-tree assets, assets with glob characters when executable, compiled
 * module outputs, and any destination that lies at or below a remaining tree asset of [plan] (so `DistPlacementInfo`
 * stays valid).
 */
internal fun extractDirectPlainCopyFiles(
  plan: DistPluginBuildPlan,
  operations: List<DevPluginPreparationOperation> = plan.projection.operations,
): DirectPlainCopyExtraction {
  val selected = plan.selectedPlan()
  val rawInputs = plan.requiredRawInputs.associateBy { it.id }
  val compiled = plan.catalogue.moduleRoots.values.flatten().toHashSet()

  // Step 1: find pure plain-copy `layout-assets` tree operations (`format == "tree"`, every entry `transform == null`).
  val candidateOps = ArrayList<Triple<Int, String, List<DirectPlainCopyFile>>>()
  val operationsByOutput = operations.associateBy { it.output }
  for ((assetIndex, planned) in selected.assets.withIndex()) {
    if (planned.artifact != null) continue
    val asset = planned.asset
    if (asset.kind != "tree" || asset.recipe != null || asset.classPath) continue
    val outputId = asset.inputs.singleOrNull() ?: continue
    val operation = operationsByOutput.get(outputId) ?: continue
    if (operation.kind != "layout-assets") continue
    val layoutAssets = operation.layoutAssets ?: continue
    if (layoutAssets.format != "tree" || layoutAssets.assets.isEmpty() || asset.destination != layoutAssets.root) continue
    // The operation's output must be consumed only by this single tree asset.
    val otherAssetUses = selected.assets.withIndex().any { (i, other) -> i != assetIndex && outputId in other.asset.inputs }
    val otherOpUses = operations.any { it.id != operation.id && it.inputs.any { ref -> ref.artifact == outputId } }
    if (otherAssetUses || otherOpUses) continue

    val opFiles = ArrayList<DirectPlainCopyFile>(layoutAssets.assets.size)
    val seenDestinations = HashSet<String>()
    var allPlain = true
    for (layoutAsset in layoutAssets.assets) {
      if (layoutAsset.transform != null || layoutAsset.destination.isEmpty() || layoutAsset.mode !in setOf(0, 420, 493)) {
        allPlain = false
        break
      }
      val fullDestination = if (layoutAssets.root.isEmpty()) layoutAsset.destination else "${layoutAssets.root}/${layoutAsset.destination}"
      val executable = layoutAsset.mode == 493
      if (executable && fullDestination.any { it in GLOB_CHARACTERS }) {
        allPlain = false
        break
      }
      val sourceIndex = layoutAsset.sources.singleOrNull()
      val ref = sourceIndex?.let { operation.inputs.getOrNull(it) }
      if (ref == null || ref.path.isNotEmpty()) {
        allPlain = false
        break
      }
      val input = rawInputs.get(ref.artifact)?.takeIf { it.condition == null }
      if (input == null || input.kind == "directory" || input.sourceTreePrefix != null || input.id in compiled) {
        allPlain = false
        break
      }
      if (!seenDestinations.add(fullDestination)) {
        allPlain = false
        break
      }
      opFiles.add(DirectPlainCopyFile(destination = fullDestination, inputId = input.id, label = input.label, executable = executable))
    }
    if (allPlain) {
      candidateOps.add(Triple(assetIndex, operation.id, opFiles))
    }
  }

  val liftedAssetIndexes = HashSet<Int>()
  val liftedOperationIds = HashSet<String>()
  val candidateOpAssetIndexes = candidateOps.mapTo(HashSet()) { it.first }
  val remainingTreeDestinations = selected.assets.withIndex().mapNotNull { (index, planned) ->
    planned.asset.destination.takeIf { planned.asset.kind == "tree" && index !in candidateOpAssetIndexes }
  }
  val remainingNonOpDestinations = selected.assets.withIndex().mapNotNullTo(HashSet()) { (index, planned) ->
    planned.asset.destination.takeIf { index !in candidateOpAssetIndexes && planned.asset.kind != "tree" }
  }

  val result = ArrayList<DirectPlainCopyFile>()
  val liftedDestinations = HashSet<String>()
  for ((assetIndex, opId, opFiles) in candidateOps) {
    val safe = opFiles.all { file ->
      file.destination !in liftedDestinations &&
      file.destination !in remainingNonOpDestinations &&
      remainingTreeDestinations.none { tree -> tree.isEmpty() || file.destination == tree || file.destination.startsWith("$tree/") }
    }
    if (safe) {
      liftedAssetIndexes.add(assetIndex)
      liftedOperationIds.add(opId)
      for (file in opFiles) {
        liftedDestinations.add(file.destination)
        result.add(file)
      }
    }
  }

  // Recompute remaining tree destinations in case any candidate op was not lifted.
  val finalTreeDestinations = selected.assets.withIndex().mapNotNull { (index, planned) ->
    planned.asset.destination.takeIf { planned.asset.kind == "tree" && index !in liftedAssetIndexes }
  }

  // Step 2: find top-level plain-copy `kind == "file"` assets that do not sit below a remaining tree.
  for ((assetIndex, planned) in selected.assets.withIndex()) {
    if (planned.artifact != null || assetIndex in liftedAssetIndexes) continue
    val asset = planned.asset
    if (asset.kind != "file" || asset.recipe != null || asset.symlinkTarget != null || asset.classPath || asset.destination.isEmpty()) {
      continue
    }
    if (asset.mode != 420 && asset.mode != 493) continue
    val executable = asset.mode == 493
    if (executable && asset.destination.any { it in GLOB_CHARACTERS }) continue
    val input = asset.inputs.singleOrNull()?.let(rawInputs::get)?.takeIf { it.condition == null } ?: continue
    if (input.kind == "directory" || input.sourceTreePrefix != null || input.id in compiled) continue
    if (asset.destination in liftedDestinations) continue
    if (finalTreeDestinations.any { tree -> tree.isEmpty() || asset.destination == tree || asset.destination.startsWith("$tree/") }) {
      continue
    }
    liftedAssetIndexes.add(assetIndex)
    liftedDestinations.add(asset.destination)
    result.add(DirectPlainCopyFile(destination = asset.destination, inputId = input.id, label = input.label, executable = executable))
  }

  // Keep at least one asset in the plan file so the remainder packer always has a non-empty asset table.
  if (result.isEmpty() || liftedAssetIndexes.size == selected.assets.size) {
    return DirectPlainCopyExtraction.EMPTY
  }
  return DirectPlainCopyExtraction(files = result, liftedAssetIndexes = liftedAssetIndexes, liftedOperationIds = liftedOperationIds)
}

/** One verbatim copy of a simple plugin. [prefix] is set for a directory copy of a source tree, and [tree] for a directory artifact. */
private class PlainCopy(
  @JvmField val destination: String,
  @JvmField val label: String,
  @JvmField val prefix: String?,
  @JvmField val executable: Boolean,
  @JvmField val tree: Boolean = false,
)

/**
 * The copy a recipe-free asset states, or `null` when the packer must resolve the asset.
 *
 * A plain file copy is a file of mode 420 or 493 over one raw input that is one file, an archive included, without a
 * prefix. A plain tree copy is a tree that keeps the source modes over one raw directory input. With a prefix, the input
 * is a source tree, and the rule copies each of its files. Without a prefix, the input is one directory artifact, and the
 * collector walks it. An optional source tree, a symlink, a transform output and an overlay of two trees are not plain,
 * because a preparation or the packer resolves them. An input with a condition is not plain, because only a complex
 * plugin omits its asset.
 */
private fun plainCopy(asset: PluginPackingAsset, rawInputs: Map<String, DistPluginRawInput>): PlainCopy? {
  if (asset.recipe != null || asset.symlinkTarget != null || asset.classPath || asset.destination.isEmpty()) {
    return null
  }
  val input = asset.inputs.singleOrNull()?.let(rawInputs::get)?.takeIf { it.condition == null } ?: return null
  val prefix = input.sourceTreePrefix
  return when (asset.kind) {
    "file" -> {
      if (asset.mode != 420 && asset.mode != 493 || input.kind == "directory" || prefix != null) return null
      PlainCopy(destination = asset.destination, label = input.label, prefix = null, executable = asset.mode == 493)
    }
    "tree" -> {
      if (asset.normalizeTreeModes || input.kind != "directory" || input.optionalSourceTree) return null
      PlainCopy(destination = asset.destination, label = input.label, prefix = prefix, executable = false, tree = prefix == null)
    }
    else -> null
  }
}

/**
 * The plugin classpath the collector writes for [destinations] given in that input order.
 * Only a `lib/<name>.jar` enters the classpath, so only such jars take part in the order.
 */
internal fun orderedClasspath(pluginDirectory: String, destinations: List<String>): List<String> {
  val pluginDir = Path.of("plugins", pluginDirectory)
  val files = destinations.distinct()
    .filter { it.startsWith("lib/") && it.endsWith(".jar") && it.count { character -> character == '/' } == 1 }
    .mapTo(ArrayList()) { pluginDir.resolve(it) }
  if (files.size > 1) {
    putMoreLikelyPluginJarsFirst(pluginDirName = pluginDirectory, filesInLibUnderPluginDir = files)
  }
  return files.map { pluginDir.relativize(it).toString().replace('\\', '/') }
}
