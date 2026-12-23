// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.openapi.application.ArchivedCompilationContextUtil
import com.intellij.platform.buildScripts.concurrency.Subtask
import com.intellij.platform.buildScripts.concurrency.TaskScope
import com.intellij.platform.buildScripts.pluginModelTool.ProductDerivation
import com.intellij.platform.buildScripts.pluginModelTool.deriveProducts
import com.intellij.platform.buildScripts.pluginModelTool.loadGeneratorJpsProject
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.buildSpan
import org.jetbrains.intellij.build.impl.BazelModuleOutputProvider
import org.jetbrains.intellij.build.impl.BazelModuleOutputProviderState
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.intellij.build.impl.BundledPluginModulesResolver
import org.jetbrains.intellij.build.productLayout.TestPluginSpec
import org.jetbrains.intellij.build.productLayout.discovery.DiscoveredProduct
import org.jetbrains.intellij.build.productLayout.model.error.FileDiff
import org.jetbrains.intellij.build.productLayout.stats.DistPlanFileResult
import org.jetbrains.jps.model.JpsProject
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeSet

/**
 * Starts the distribution renders of one generator run beside the product-model pipeline: the plan of the
 * community half, and then the plugin packings, the `dev` sections and the plan of [half].
 *
 * Each half writes the generated files of its own packages, see [DistHalf.ownsPackage]. The community half renders
 * first from the community model. [half] renders second, and it reads the upstream summary of the community half, see
 * [DistUpstreamHalf]. It reuses a community target when its own text is equal, and else it writes a product package
 * outside `community/`.
 *
 * The renders read the product model of [productDerivation] and no pipeline output. Only the write decision reads the
 * errors of the pipeline, so [DistHalvesRun.finish] takes it afterwards. A run without `bazel-targets.json` forks no
 * section and no plan render. Both halves read that file, see [computeCommunityDistFiles]. A fork carries the current
 * context, so a span that a render starts nests under the span of the run.
 *
 * [projectRoot] is the monorepo root, and [half] has it as its root. The community half renders against its own root,
 * see [DistHalf.root]. [testPlugins] are the Product DSL test plugins that a run-configuration module of [half] can
 * be. The community half reads none, see [computeCommunityHalf].
 */
@ApiStatus.Internal
fun TaskScope.forkDistHalves(
  half: DistHalf,
  projectRoot: Path,
  outputProvider: ModuleOutputProvider,
  productDerivation: ProductDerivation,
  testPlugins: List<TestPluginSpec>,
  verifyPlanUnits: Boolean,
): DistHalvesRun {
  val root = half.root(projectRoot)
  val products = productDerivation.products
  // The derivation carries no Bazel label, so it runs on every checkout. The dev sections and the plan need
  // `bazel-targets.json`. Both read one plugin packing derivation, so they state one packing per plugin. The plan
  // reads the labels the dev sections decide, so it renders after them.
  val derivationTask = fork("derive plugin packings") {
    buildSpan("derive plugin packings") {
      derivePluginPackings(half = half, root = root, outputProvider = outputProvider, derivation = productDerivation)
    }
  }
  var bazelTask: Subtask<DistBazelComputes>? = null
  var communityTask: Subtask<DistBazelComputes>? = null
  // The community half renders first, and the half of this run reads its upstream summary.
  if (distPlanInputExists(projectRoot)) {
    val upstreamTask = fork("generate community distribution plan") {
      buildSpan("generate community distribution plan") {
        computeCommunityDistFiles(projectRoot = projectRoot, verifyPlanUnits = verifyPlanUnits)
      }
    }
    communityTask = upstreamTask
    bazelTask = fork("generate distribution build sections and plan") {
      computeDistBazelFiles(
        half = half,
        root = root,
        outputProvider = outputProvider,
        bundledPluginModulesResolver = productDerivation.bundledPluginModulesResolver,
        products = products,
        derivation = derivationTask.await(),
        verifyPlanUnits = verifyPlanUnits,
        targets = BazelTargetsInfo.loadBazelTargetsJson(projectRoot),
        testPlugins = testPlugins,
        upstream = upstreamTask.await().upstream,
      )
    }
  }
  return DistHalvesRun(
    half = half,
    projectRoot = projectRoot,
    outputProvider = outputProvider,
    bundledPluginModulesResolver = productDerivation.bundledPluginModulesResolver,
    products = products,
    testPlugins = testPlugins,
    verifyPlanUnits = verifyPlanUnits,
    derivationTask = derivationTask,
    bazelTask = bazelTask,
    communityTask = communityTask,
  )
}

/** The distribution renders that [forkDistHalves] started. */
@ApiStatus.Internal
class DistHalvesRun internal constructor(
  private val half: DistHalf,
  /** The monorepo root. */
  private val projectRoot: Path,
  private val outputProvider: ModuleOutputProvider,
  private val bundledPluginModulesResolver: BundledPluginModulesResolver,
  private val products: List<DiscoveredProduct>,
  private val testPlugins: List<TestPluginSpec>,
  private val verifyPlanUnits: Boolean,
  private val derivationTask: Subtask<PluginPackingDerivation>,
  private val bazelTask: Subtask<DistBazelComputes>?,
  private val communityTask: Subtask<DistBazelComputes>?,
) {
  /**
   * Writes the dev sections and the plans of both halves when [commitPlan], and otherwise reports them as diffs.
   *
   * The caller sets [commitPlan] only when the run commits and the whole product model is clean. The files reach the
   * result even when they changed nothing, so the `All files unchanged` line counts them too.
   */
  fun finish(commitPlan: Boolean): DistHalvesFiles {
    val derivation = derivationTask.await()
    // This run has no `bazel-targets.json` when no task was forked. A validating run reports nothing rather than failing
    // on the missing file: the same validation also runs under Bazel, where the file is a declared input, and that run is
    // what catches a stale plan. A committing run is the converter's own, so there a missing file is a setup error, and
    // the community render below fails and says so. That render is sequential, and it costs nothing: it is the run that fails.
    val communityFiles = communityTask?.await() ?: if (commitPlan) computeCommunityDistFiles(projectRoot, verifyPlanUnits) else null
    val bazelFiles = bazelTask?.await() ?: communityFiles?.let { upstream ->
      computeDistBazelFiles(
        half = half,
        root = half.root(projectRoot),
        outputProvider = outputProvider,
        bundledPluginModulesResolver = bundledPluginModulesResolver,
        products = products,
        derivation = derivation,
        verifyPlanUnits = verifyPlanUnits,
        targets = BazelTargetsInfo.loadBazelTargetsJson(projectRoot),
        testPlugins = testPlugins,
        upstream = upstream.upstream,
      )
    }
    val results = listOfNotNull(communityFiles, bazelFiles).flatMap { listOf(it.sections.finish(commitChanges = commitPlan), it.plan.finish(commitChanges = commitPlan)) }
    return DistHalvesFiles(files = results.flatMap { it.files }, diffs = results.flatMap { it.diffs })
  }
}

/** The distribution files of one run and, for a run that does not write them, their diffs. */
@ApiStatus.Internal
class DistHalvesFiles(
  @JvmField val files: List<DistPlanFileResult>,
  @JvmField val diffs: List<FileDiff>,
)

/**
 * The two distribution outputs that need `bazel-targets.json`: the `BUILD.bazel` dev sections and the plan.
 *
 * [upstream] is what the half that renders second reads of this half. The computation of the sections is not part of
 * the result, so it is unreachable once [computeDistBazelFiles] returns.
 */
internal class DistBazelComputes(
  @JvmField val sections: DistPlanCompute,
  @JvmField val plan: DistPlanCompute,
  @JvmField val upstream: DistUpstreamHalf,
)

/**
 * What the ultimate half reads of the community half, and nothing else. The rules are those of decision 2026-09-30-the-dist-generator-lives-in-community.
 *
 * - [contentModuleJarCalls] are the `content_module_jar` calls, keyed by module. An ultimate call with another text is
 *   relocated, see R3 and [isRelocatedContentModuleJarCall].
 * - [devSections] are the bodies of the `dev` sections, keyed by main module. A plugin with another body gets a product
 *   package, see R2 and [foreignCommunitySections].
 * - [resourceStatements] are the declared resource statements. The ultimate half fails on a statement outside them,
 *   see R5 and [DistBuildSections.requireResourcesDeclaredBy].
 * - [productClasses] are the classes of the product properties of the planned products, keyed by the `dev-build.json`
 *   key. They name the community products, see [distCommunityProducts].
 * - [ownPackagePlans] are the plan files and the calls of the own packages of community plugins, see R6.
 * - [indexProducts] are the distribution index facts of the planned products, keyed by the `dev-build.json` key. The
 *   index of the second half reads them for a community product, see [renderDistDistributionIndex].
 * - [moduleSets] is the module-set table, with each label in the recorded form. The table of the second half loads it
 *   and writes only each set that it states with other facts, see [renderModuleSets].
 *
 * [halfName] is the name of the half, for a failure message.
 */
internal class DistUpstreamHalf(
  @JvmField val halfName: String,
  @JvmField val contentModuleJarCalls: Map<String, String>,
  @JvmField val devSections: Map<String, String>,
  @JvmField val resourceStatements: DistResourceStatements,
  @JvmField val productClasses: Map<String, String>,
  @JvmField val ownPackagePlans: DistOwnPackagePlans,
  @JvmField val moduleSets: List<ModuleSetData>,
)

/**
 * Walks the descriptors once, renders the dev sections, the plugin executions, and then the plan over the labels the
 * sections decide.
 *
 * The plan reads [DistBuildSections.verdicts], so it renders after the sections. The plugin executions render
 * between the sections and their write, because the `dev` section of a complex plugin holds its
 * `dist_complex_plugin` calls or exports its plan files, see [computeDistPluginExecutions]. The walk and each
 * render get a span of their own. The JSON is read once, and the index gives it to every render. The descriptor walk
 * runs once, and every render reads it.
 *
 * [root] is the root of [half], and every path of the run is relative to it, see [DistHalf.root]. [upstream] is the
 * upstream summary of the community half, which the ultimate half reads. It is `null` for the community half, which
 * renders first. The result holds the upstream summary of [half] and not the computation of its sections.
 * [testPlugins] are the Product DSL test plugins that a run-configuration module can be.
 */
internal fun computeDistBazelFiles(
  half: DistHalf,
  root: Path,
  outputProvider: ModuleOutputProvider,
  bundledPluginModulesResolver: BundledPluginModulesResolver,
  products: List<DiscoveredProduct>,
  derivation: PluginPackingDerivation,
  verifyPlanUnits: Boolean,
  targets: BazelTargetsInfo.TargetsFile,
  testPlugins: List<TestPluginSpec>,
  upstream: DistUpstreamHalf? = null,
): DistBazelComputes {
  check(upstream == null || !half.writesCommunityPackages) { "The ${half.name} half renders first, so it reads no upstream summary" }
  val index = DistBazelIndex(
    targets = targets,
    projectRoot = root,
    communityRoot = half.communityRoot(root),
    planPackageIsCommunity = half.writesCommunityPackages,
  )
  val files = DistBuildFiles(index)
  val walk = buildSpan("walk distribution descriptors") {
    walkDescriptors(
      projectRoot = root,
      outputProvider = outputProvider,
      bundledPluginModulesResolver = bundledPluginModulesResolver,
      products = products,
    )
  }
  val sections = buildSpan("generate distribution build sections") {
    val inputs = DistSectionInputs.compute(
      outputProvider = outputProvider,
      bundledPluginModulesResolver = bundledPluginModulesResolver,
      products = products,
      walk = walk,
      derivation = derivation,
      sourceIndex = index,
      files = files,
      half = half,
      testPlugins = testPlugins,
      verifyPlanUnits = verifyPlanUnits,
      upstream = upstream,
    )
    if (upstream == null) DistBuildSections.fold(inputs, foreignSections = emptySet(), reuse = null) else computeUpstreamAwareSections(upstream, inputs)
  }
  upstream?.let(sections::requireResourcesDeclaredBy)
  if (ijPluginReportRequested()) {
    print(renderIjPluginConformanceReport(halfName = half.name, conformances = sections.ijPluginConformance.values, holdOuts = IJ_PLUGIN_COMPONENT_HOLD_OUTS))
  }
  val communityProducts = if (upstream == null) {
    emptySet()
  }
  else {
    distCommunityProducts(distProductClasses(products).filterKeys { it in half.splitProducts }, upstream.productClasses)
  }
  val executions = buildSpan("generate distribution plugin executions") {
    computeDistPluginExecutions(
      sections = sections,
      upstreamPackagePlans = upstream?.ownPackagePlans,
      communityProducts = communityProducts,
    )
  }
  checkUpdaterProducts(products, updaterProducts = sections.updatePluginModules.keys)
  sections.bindPluginProducts(renderPluginProducts(
    components = executions.rendering.components,
    communityProducts = communityProducts,
    groups = distProductGroups(products),
    testPlugins = executions.rendering.testPlugins,
    updatePlugins = sections.updatePluginModules,
    callPackage = { module -> if (sections.isForeignPlugin(module)) "//$COMMUNITY_PLUGIN_PRODUCTS_PACKAGE" else pluginPackageLabel(module, index) },
    pluginPackage = { module -> pluginPackageLabel(module, index) },
    planLabel = index::planLabel,
  ))
  val sectionFiles = buildSpan("write distribution build sections") {
    writeDistBuildSectionFiles(projectRoot = root, sections = sections, index = index, files = files, writesPackage = half::ownsPackage)
  }
  val plan = buildSpan("generate distribution plan") {
    computeDistPlan(
      half = half,
      outputProvider = outputProvider,
      bundledPluginModulesResolver = bundledPluginModulesResolver,
      products = products,
      walk = walk,
      sections = sections,
      executions = executions,
      targets = index.targets,
      runConfigurationRows = derivation.runConfigurations.rows,
      communityProducts = communityProducts,
      upstreamModuleSets = upstream?.moduleSets,
    )
  }
  return DistBazelComputes(
    sections = sectionFiles,
    plan = plan,
    upstream = sections.upstreamSummary(
      productClasses = plan.productClasses,
      ownPackagePlans = DistOwnPackagePlans.of(executions.homes, executions.rendering, half),
      moduleSets = plan.moduleSets,
    ),
  )
}

private fun pluginPackageLabel(mainModule: String, index: DistBazelIndex): String {
  return index.planLabel(checkNotNull(index.bazelPackagePrefix(mainModule)) { "The plugin '$mainModule' has no Bazel package" })
}

/**
 * The sections of the ultimate half, folded from [inputs] once or twice, see [DistBuildSections.fold].
 *
 * The first computation finds the community plugins whose `dev` section the community half states with another text,
 * see [foreignCommunitySections]. The second computation moves their leaf and their `dev_plugin` into the product
 * package of the plugin under `build/`. It takes the plans of every other plugin from the first computation. Every other
 * community plugin reuses the targets of its community section. The second computation must find the same foreign
 * plugins, see [requireForeignFixpoint]. The census prints one line per foreign plugin and one line for the fixpoint.
 */
private fun computeUpstreamAwareSections(upstream: DistUpstreamHalf, inputs: DistSectionInputs): DistBuildSections {
  val first = DistBuildSections.fold(inputs, foreignSections = emptySet(), reuse = null)
  val foreign = foreignCommunitySections(upstream = upstream, ultimate = first)
  for (mainModule in foreign) {
    println("product package of $mainModule: the ultimate half states another leaf or packaging than its community section")
  }
  println("ultimate half: ${foreign.size} product packages of community plugins")
  if (foreign.isEmpty()) {
    return first
  }
  val second = DistBuildSections.fold(inputs, foreignSections = foreign, reuse = first)
  requireForeignFixpoint(foreign = foreign, second = foreignCommunitySections(upstream = upstream, ultimate = second))
  println("ultimate half: the second computation finds the same ${foreign.size} foreign community plugins")
  return second
}

/**
 * Fails when the second computation of the ultimate half changes the set of foreign community plugins. [foreign] is the
 * set of the first computation, and [second] is the set of the second one. The message names the plugins that join the
 * set and the plugins that leave it.
 */
internal fun requireForeignFixpoint(foreign: Set<String>, second: Set<String>) {
  check(second == foreign) {
    "The second computation of the ultimate half changes the foreign community plugins. " +
    "It adds ${second.filterTo(TreeSet()) { it !in foreign }} and removes ${foreign.filterTo(TreeSet()) { it !in second }}."
  }
}

/**
 * The community products of the half that renders second, sorted: the keys of [productClasses] that
 * [upstreamProductClasses] states with the same class.
 *
 * One key with one product class in both registries is one product. The community half plans it, and the second half
 * writes no row of it. A distribution of such a key composes the community platform set and the community bundled
 * plugins, see `intellij_dist_declarations`. [productClasses] maps each split product of the second half to the
 * class of its product properties. [upstreamProductClasses] are the classes of the products that the community half
 * planned, keyed by the `dev-build.json` key. A key with two classes, such as `AndroidStudio`, states two products, so
 * it is no community product.
 */
internal fun distCommunityProducts(productClasses: Map<String, String>, upstreamProductClasses: Map<String, String>): Set<String> {
  val result = TreeSet<String>()
  for ((product, productClass) in productClasses) {
    if (upstreamProductClasses.get(product) == productClass) {
      result.add(product)
    }
  }
  return result
}

/** The class of the product properties of each product of [products], keyed by its `dev-build.json` key. Empty for a product without properties. */
internal fun distProductClasses(products: List<DiscoveredProduct>): Map<String, String> {
  return products.associate { it.name to (it.properties?.javaClass?.name ?: "") }
}

/**
 * The community half of a monorepo run: the `dev` sections and the plan of the community products over the community
 * JPS model, written under `community/` of the monorepo root [projectRoot].
 *
 * The half reads the community rows of the monorepo `bazel-targets.json`, see [communityTargetsOf]. The jar paths of
 * that file are relative to the monorepo root, so the provider keeps [projectRoot] as its project home. The run fails
 * when the file does not exist, and the message names the converter that writes it.
 */
internal fun computeCommunityDistFiles(projectRoot: Path, verifyPlanUnits: Boolean): DistBazelComputes {
  check(distPlanInputExists(projectRoot)) {
    "The distribution plan needs ${ArchivedCompilationContextUtil.getBazelTargetsJsonPath(projectRoot)}. Run ./build/jpsModelToBazel.cmd first."
  }
  val communityRoot = CommunityDistHalf.root(projectRoot)
  val project = loadGeneratorJpsProject(communityRoot)
  val targets = communityTargetsOf(targets = BazelTargetsInfo.loadBazelTargetsJson(projectRoot), project = project)
  return computeCommunityHalf(communityRoot = communityRoot, projectHome = projectRoot, project = project, targets = targets, verifyPlanUnits = verifyPlanUnits)
}

/**
 * The rows of [targets] that the community JPS model [project] names: the module rows and the `imlTargets` of its
 * modules, the plugin distributions of its main modules, and the rows of its project libraries.
 *
 * The monorepo converter writes a row of a community module as the community converter does, with two differences.
 * A jar path is relative to the monorepo, and a generated file holds no jar path. A module library label starts with
 * `@community//`, and the community converter writes `//`. A plan names that label as it is, so the rows get the `//`
 * form, see [communityModuleLibrary]. So the rows render the community half that the community targets JSON renders.
 * The rows keep the order of [targets].
 */
@ApiStatus.Internal
fun communityTargetsOf(targets: BazelTargetsInfo.TargetsFile, project: JpsProject): BazelTargetsInfo.TargetsFile {
  val moduleNames = project.modules.mapTo(HashSet()) { it.name }
  val libraryNames = project.libraryCollection.libraries.mapTo(HashSet()) { it.name }
  return BazelTargetsInfo.TargetsFile(
    modules = targets.modules.filterKeys { it in moduleNames }.mapValues { (_, module) ->
      if (module.moduleLibraries.isEmpty()) module else module.copy(moduleLibraries = module.moduleLibraries.mapValues { communityModuleLibrary(it.value) })
    },
    // The index keys an `imlTargets` entry by the file name of its iml, see `DistBazelIndex.bazelPackagePrefix`.
    imlTargets = targets.imlTargets.filter { it.substringAfterLast(':').substringAfterLast('/').removeSuffix(".iml") in moduleNames },
    projectLibraries = targets.projectLibraries.filterKeys { it in libraryNames },
    pluginDistributionTargets = targets.pluginDistributionTargets.filterKeys { it in moduleNames },
  )
}

/**
 * [library] with its target and its jar targets in the form of the community converter: `//pkg` for `@community//pkg`.
 * Its jar paths stay relative to the monorepo.
 */
private fun communityModuleLibrary(library: BazelTargetsInfo.LibraryDescription): BazelTargetsInfo.LibraryDescription {
  fun respell(label: String): String = if (label.startsWith(COMMUNITY_REPOSITORY_PREFIX)) "//" + label.removePrefix(COMMUNITY_REPOSITORY_PREFIX) else label
  return library.copy(target = respell(library.target), jarTargets = library.jarTargets.map(::respell))
}

/**
 * The community half over the community checkout [communityRoot]. The monorepo run and the community binary both call
 * it, so both write the same bytes.
 *
 * The half renders against [communityRoot]: its JPS model, its registry, its run configurations and every path of its
 * outputs are relative to it, see [DistHalf.root]. [project] is the JPS model of [communityRoot]. [targets] holds the
 * rows of the community modules, and its jar paths are relative to [projectHome]. A generated file holds no jar path, so
 * [projectHome] changes no byte of the output.
 *
 * The community model states no Product DSL test product, so the half reads no test plugin.
 */
internal fun computeCommunityHalf(
  communityRoot: Path,
  projectHome: Path,
  project: JpsProject,
  targets: BazelTargetsInfo.TargetsFile,
  verifyPlanUnits: Boolean,
): DistBazelComputes {
  val half = CommunityDistHalf
  val outputProvider = BazelModuleOutputProvider(
    state = BazelModuleOutputProviderState(
      modules = project.modules,
      projectHome = projectHome,
      bazelTargetsLoader = { targets },
    ),
    lifetime = null,
    useTestCompilationOutput = true,
  )
  val derivation = deriveProducts(communityRoot, outputProvider)
  val packings = buildSpan("derive community plugin packings") {
    derivePluginPackings(half = half, root = communityRoot, outputProvider = outputProvider, derivation = derivation)
  }
  return computeDistBazelFiles(
    half = half,
    root = communityRoot,
    outputProvider = outputProvider,
    bundledPluginModulesResolver = derivation.bundledPluginModulesResolver,
    products = derivation.products,
    derivation = packings,
    verifyPlanUnits = verifyPlanUnits,
    targets = targets,
    testPlugins = emptyList(),
  )
}

/**
 * Renders the community half over the community checkout [communityRoot], see [computeCommunityHalf], and writes it when
 * [commit]. Otherwise, the result reports each changed file as a diff.
 */
@ApiStatus.Internal
fun renderCommunityHalf(
  communityRoot: Path,
  projectHome: Path,
  project: JpsProject,
  targets: BazelTargetsInfo.TargetsFile,
  commit: Boolean,
  verifyPlanUnits: Boolean,
): DistHalvesFiles {
  val half = computeCommunityHalf(communityRoot = communityRoot, projectHome = projectHome, project = project, targets = targets, verifyPlanUnits = verifyPlanUnits)
  val results = listOf(half.sections.finish(commitChanges = commit), half.plan.finish(commitChanges = commit))
  return DistHalvesFiles(files = results.flatMap { it.files }, diffs = results.flatMap { it.diffs })
}

private val BAZEL_TARGETS_JSON = Json { ignoreUnknownKeys = true }

/** Parses the targets JSON [file]. A test reads a targets JSON that no property of the run names. */
@ApiStatus.Internal
fun readBazelTargetsJson(file: Path): BazelTargetsInfo.TargetsFile {
  return BAZEL_TARGETS_JSON.decodeFromString<BazelTargetsInfo.TargetsFile>(Files.readString(file))
}
