// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.intellij.build.impl.removeVersionFromJar
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/**
 * The plugins whose component is their `ij_plugin` target, by main module.
 *
 * The generator writes no `dev` section for such a plugin. The component table names the `ij_plugin` label in place of
 * `<main module>_dev_plugin`, and the bridge aspect of `ij_plugin_component.bzl` packs the plugin. A plugin of this
 * list must conform to the `ij_plugin` layout convention, see [checkIjPluginConformance], or the run fails.
 */
internal val IJ_PLUGIN_COMPONENT_PLUGINS: Set<String> = linkedSetOf(
  "intellij.cron",
  "intellij.javascript.bun",
  "intellij.vagrant",
)

/**
 * The system property that asks the run for the `ij_plugin` conformance report of each half, see
 * [renderIjPluginConformanceReport]. The run prints the report to stdout when the value is `true`.
 *
 * The ultimate tool takes it as the first argument after `--`: `--jvm_flag=-Dintellij.build.dist.ij.plugin.report=true`.
 * The launcher of a `java_binary` reads its own flags only before the first argument of the tool. The community binary
 * also takes `--report-ij-plugin-components`.
 */
internal const val IJ_PLUGIN_REPORT_PROPERTY: String = "intellij.build.dist.ij.plugin.report"

/** Whether the run prints the `ij_plugin` conformance report, see [IJ_PLUGIN_REPORT_PROPERTY]. */
internal fun ijPluginReportRequested(): Boolean = System.getProperty(IJ_PLUGIN_REPORT_PROPERTY).toBoolean()

/**
 * What the `BUILD.bazel` of a plugin states about its `ij_plugin` target.
 *
 * [label] is the `ij_plugin` target in the recorded form of the targets JSON. [directoryName] is the `directory_name`
 * attribute of the target, or `null` for `$auto`. [statesNonClasspathData] says whether the `ij_plugin_module` of the
 * main module states `non_classpath_data`.
 */
internal class IjPluginDeclaration(
  @JvmField val label: String,
  @JvmField val directoryName: String?,
  @JvmField val statesNonClasspathData: Boolean,
)

/**
 * The declaration of the `ij_plugin` target [label] of [mainModule] in the text [buildFile] of its `BUILD.bazel`.
 *
 * The converter writes `directory_name` into the `plugin <main module>` section and `non_classpath_data` into the
 * `build <main module>` section, as a person states them. So a read of the two sections finds both attributes.
 */
internal fun readIjPluginDeclaration(label: String, mainModule: String, buildFile: String): IjPluginDeclaration {
  val pluginSection = generatedSection(buildFile, "plugin $mainModule").orEmpty()
  val buildSection = generatedSection(buildFile, "build $mainModule").orEmpty()
  return IjPluginDeclaration(
    label = label,
    directoryName = DIRECTORY_NAME_ATTRIBUTE.find(pluginSection)?.groupValues?.get(1)?.takeIf { it != "\$auto" },
    statesNonClasspathData = buildSection.contains("ij_plugin_module(") && NON_CLASSPATH_DATA_ATTRIBUTE.containsMatchIn(buildSection),
  )
}

private val DIRECTORY_NAME_ATTRIBUTE = Regex("""\bdirectory_name\s*=\s*"([^"]*)"""")

private val NON_CLASSPATH_DATA_ATTRIBUTE = Regex("""\bnon_classpath_data\s*=""")

/** The text of the generated section [sectionName] of [buildFile], or `null` when the file has no such section. */
private fun generatedSection(buildFile: String, sectionName: String): String? {
  val startToken = "### auto-generated section `$sectionName` start"
  val endToken = "### auto-generated section `$sectionName` end"
  val start = buildFile.indexOf(startToken)
  if (start == -1) {
    return null
  }
  val end = buildFile.indexOf(endToken, start)
  return if (end == -1) null else buildFile.substring(start + startToken.length, end)
}

/**
 * The module declaration in the `build <module>` section of its `BUILD.bazel`. [packedDeps] says whether the section
 * states `packed_deps`. The converter writes that attribute for a module whose libraries the plugin packs.
 */
internal class IjPluginModuleDeclaration(@JvmField val packedDeps: Boolean)

/** The module declaration of [module] in the text [buildFile], or `null` when the file has no `build <module>` section. */
internal fun readIjPluginModuleDeclaration(module: String, buildFile: String): IjPluginModuleDeclaration? {
  val section = generatedSection(buildFile, "build $module") ?: return null
  return IjPluginModuleDeclaration(packedDeps = section.contains("ij_plugin_module(") && PACKED_DEPS_ATTRIBUTE.containsMatchIn(section))
}

private val PACKED_DEPS_ATTRIBUTE = Regex("""\bpacked_deps\s*=""")

/** What the descriptors and the `BUILD.bazel` files of the run state about a module of a plugin. */
internal interface IjPluginModuleFacts {
  /** Whether the `<module>.xml` of [module] declares `package`, or `null` when the run finds no such file. */
  fun hasPackageAttribute(module: String): Boolean?

  /** The module declaration of [module], or `null` when its package has no `build <module>` section. */
  fun declaration(module: String): IjPluginModuleDeclaration?
}

/**
 * One way in which the layout of a plugin differs from what the bridge aspect over `ij_plugin` produces.
 *
 * [text] is one of a closed set, so the report ranks the reasons by the number of plugins each one stops. The
 * convention is the one of `IjPluginPackager`: the main jar is the main module name without `intellij.`, with `.`
 * replaced by `-`. Each jar of a packed library of the main module is its own `lib/` jar without the version. A content
 * module jar is `lib/<module>.jar` for an `embedded` module and `lib/modules/<module>.jar` for any other. The bridge
 * merges a content module into the main jar when it is not `embedded`, its `<module>.xml` declares `package`, and it has
 * one jar, as `IjPluginPackager` does. A module has one jar when its build section states no `packed_deps`.
 *
 * A community plugin whose `<content>` names a module of the other half conforms, although its packaging is cross-half.
 * A community section cannot name such a module, and the `ij_plugin` target binds it through a `select`. Outside the
 * monorepo, the bridge skips the unbound optional module, which the descriptor entry of the community half refuses.
 */
internal enum class IjPluginDeviation(@JvmField val text: String) {
  NO_IJ_PLUGIN_TARGET("no ij_plugin target, because the plugin.xml has no BUILD_USING_BAZEL_MARKER"),
  COMPLEX_CHAIN("a complex chain, because the plugin keeps its plan file"),
  NO_SECTION("no dist_plugin call, because the plugin states no content module and no descriptor"),
  CROSS_HALF("a cross-half dev_plugin in the product package"),
  FOREIGN_SECTION("the half states another leaf or packaging than the community section"),
  TEST_MODULE("a test-only module in a jar"),
  NO_DESCRIPTOR_ENTRY("no neutral descriptor entry"),
  PRODUCT_PACKAGE("a product reads another descriptor leaf or packs the plugin differently"),
  MAIN_JAR_NAME("a main jar name other than the convention"),
  JAR_IN_SUBDIRECTORY("a jar outside lib/ or in a subdirectory of lib/"),
  MODULE_IN_OTHER_JAR("a module in a jar other than the main jar or its content module jar"),
  LIBRARY_IN_MAIN_JAR("a library merged into the main jar"),
  LIBRARIES_IN_ONE_JAR("several libraries merged into one jar"),
  LIBRARY_OF_SEVERAL_JARS("a library of several jars merged into one jar"),
  UNKNOWN_LIBRARY("a library that the targets JSON does not record"),
  LIBRARY_JAR_NAME("a library jar name other than the convention"),
  CONTENT_MODULE_PLACEMENT("a content module placement other than the one its descriptors give"),
  CONTENT_MODULE_FACTS("a content module whose descriptor or build section the generator cannot read"),
  RELOCATED_CONTENT_MODULE_JAR("a relocated content_module_jar"),
  CLASSPATH_ORDER("a classpath order other than the default order"),
  FILES_WITHOUT_NON_CLASSPATH_DATA("copied files, and the ij_plugin_module of the main module states no non_classpath_data"),
  DIRECTORY_NAME("a plugin directory other than the one of the ij_plugin target"),
  VARIANTS("layout variants"),
  MARKERS("descriptor markers"),
  VERSION_SUFFIX("a version suffix"),
  REFUSED_CONTENT_MODULES("refused content modules"),
  RETAIN_PRODUCT_DESCRIPTOR("retain_product_descriptor"),
  EXACT_VERSION("exact_version"),
  COMPATIBLE_BUILD_RANGE("a compatible build range other than the default"),
  SCRAMBLE("embed_content_modules = False"),
  EMBEDDED_PRODUCT_DESCRIPTOR("an embedded product descriptor"),
  LIBRARY_DESCRIPTORS("descriptors in a library jar"),
  FOREIGN_XI_INCLUDE("an xi:include of a file outside the packages of the plugin modules"),
}

/** One [deviation] of one plugin. [detail] names the jar, the module or the fact of the plugin. */
internal class IjPluginDeviationRow(@JvmField val deviation: IjPluginDeviation, @JvmField val detail: String) {
  override fun toString(): String = if (detail.isEmpty()) deviation.text else "${deviation.text}: $detail"
}

/** The result of [checkIjPluginConformance] for one plugin. The plugin conforms when it has no deviation. */
internal class IjPluginConformance(
  @JvmField val mainModule: String,
  /** The `ij_plugin` target in the recorded form, or `null` when the plugin has none. */
  @JvmField val ijPluginLabel: String?,
  @JvmField val deviations: List<IjPluginDeviationRow>,
) {
  val conforming: Boolean
    get() = deviations.isEmpty()
}

/**
 * Whether the layout that the generator computes for [mainModule] is the layout of the `ij_plugin` convention.
 *
 * [declaration] is the `ij_plugin` target of the plugin, or `null` when it has none. [packaging] is the simple packaging
 * of the plugin, or `null` for a complex chain. [section] is the draft of its `dev` section, or `null` when it states
 * nothing. [baseline] is the descriptor entry of the baseline products, or `null` when the plugin has no neutral one.
 * [foreign] says that the half states another section than the community half, see [foreignCommunitySections].
 * [productPackages] are the products that read the `dev_plugin` of the plugin from a product package. [libraryJars]
 * gives the jar file names of a library container label, or `null` for an unknown label. [moduleFacts] gives the
 * `package` attribute and the module declaration of a content module.
 *
 * The check cannot see `packed_deps`. The library jars that the packaging states are only compared with the jar names of
 * the convention. `IjPluginDistributionEquivalenceTest` compares the content of an enrolled plugin.
 */
internal fun checkIjPluginConformance(
  mainModule: String,
  declaration: IjPluginDeclaration?,
  packaging: DistSimplePackaging?,
  section: PendingDevSection?,
  baseline: PluginDescriptorEntry?,
  foreign: Boolean,
  productPackages: Collection<String>,
  index: DistBazelIndex,
  libraryJars: (String) -> List<String>?,
  moduleFacts: IjPluginModuleFacts,
): IjPluginConformance {
  val deviations = ArrayList<IjPluginDeviationRow>()
  fun add(deviation: IjPluginDeviation, detail: String = "") {
    deviations.add(IjPluginDeviationRow(deviation, detail))
  }
  if (declaration == null) {
    add(IjPluginDeviation.NO_IJ_PLUGIN_TARGET)
  }
  if (packaging == null) {
    add(IjPluginDeviation.COMPLEX_CHAIN)
    return IjPluginConformance(mainModule = mainModule, ijPluginLabel = declaration?.label, deviations = deviations)
  }
  if (section == null) {
    add(IjPluginDeviation.NO_SECTION)
  }
  if (packaging.crossHalf) {
    checkCrossHalf(packaging = packaging, section = section, foreign = foreign, add = ::add)
  }
  if (productPackages.isNotEmpty()) {
    add(IjPluginDeviation.PRODUCT_PACKAGE, productPackages.sorted().joinToString())
  }
  val contentModules = section?.contentModuleNames.orEmpty().toSet() + baseline?.contentModules.orEmpty().map { it.name }
  checkJars(mainModule = mainModule, packaging = packaging, contentModules = contentModules, libraryJars = libraryJars, add = ::add)
  if (baseline != null) {
    checkPlacement(mainModule = mainModule, packaging = packaging, entry = baseline, moduleFacts = moduleFacts, add = ::add)
  }
  if (packaging.contentModuleJarLabels.isNotEmpty()) {
    add(IjPluginDeviation.RELOCATED_CONTENT_MODULE_JAR, packaging.contentModuleJarLabels.keys.joinToString())
  }
  if (packaging.classpathJars.isNotEmpty()) {
    add(IjPluginDeviation.CLASSPATH_ORDER, packaging.classpathJars.joinToString())
  }
  val copies = packaging.files.keys + packaging.executables
  if (copies.isNotEmpty() && declaration?.statesNonClasspathData != true) {
    add(IjPluginDeviation.FILES_WITHOUT_NON_CLASSPATH_DATA, copies.sorted().joinToString())
  }
  val directoryName = declaration?.directoryName ?: derivedPluginDirectoryName(mainModule)
  if (packaging.pluginDirectory != directoryName) {
    add(IjPluginDeviation.DIRECTORY_NAME, "${packaging.pluginDirectory}, and the ij_plugin target states $directoryName")
  }
  if (baseline == null) {
    add(IjPluginDeviation.NO_DESCRIPTOR_ENTRY)
  }
  else {
    val boundModules = linkedSetOf(mainModule) + section?.contentModuleNames.orEmpty() + packaging.moduleTokens +
                       baseline.contentModules.map { it.name }
    val boundPackages = boundModules.mapNotNullTo(HashSet()) { index.packageDir(it) }
    checkEntry(entry = baseline, boundPackages = boundPackages, index = index, add = ::add)
  }
  return IjPluginConformance(mainModule = mainModule, ijPluginLabel = declaration?.label, deviations = deviations.distinctBy { it.toString() })
}

/**
 * Compares the destination of each content module of [entry] that [packaging] packs with the one its descriptors give:
 * `lib/<module>.jar` for `loading="embedded"`, the main jar for the `package` merge, and `lib/modules/<module>.jar`
 * otherwise. A content module that the packaging does not pack is the bridge's business: a refusal or an unbound module.
 */
private fun checkPlacement(
  mainModule: String,
  packaging: DistSimplePackaging,
  entry: PluginDescriptorEntry,
  moduleFacts: IjPluginModuleFacts,
  add: (IjPluginDeviation, String) -> Unit,
) {
  val planned = HashMap<String, String>()
  var mainJar: String? = null
  for ((destination, tokens) in packaging.jars) {
    if (mainModule in tokens) mainJar = destination
    for (token in tokens) {
      if (!isLabelToken(token)) planned.putIfAbsent(token, destination)
    }
  }
  for (module in packaging.reusedModules) {
    planned.putIfAbsent(module, packaging.moduleJarPaths.get(module) ?: "lib/modules/$module.jar")
  }
  for (contentModule in entry.contentModules) {
    val module = contentModule.name
    val destination = planned.get(module) ?: continue
    val expected = if (contentModule.loading == "embedded") {
      "lib/$module.jar"
    }
    else {
      val hasPackage = moduleFacts.hasPackageAttribute(module)
      val declaration = moduleFacts.declaration(module)
      if (hasPackage == null || declaration == null) {
        add(IjPluginDeviation.CONTENT_MODULE_FACTS, module)
        continue
      }
      if (hasPackage && !declaration.packedDeps) mainJar ?: "the main jar" else "lib/modules/$module.jar"
    }
    if (destination != expected) {
      add(IjPluginDeviation.CONTENT_MODULE_PLACEMENT, "$module at $destination, and its descriptors place it at $expected")
    }
  }
}

/**
 * The deviations of a cross-half packaging, see [DistCrossHalfCause]. A content module of the other half, which a
 * community section cannot name, is no deviation: the `ij_plugin` target binds it through a `select`.
 */
private fun checkCrossHalf(packaging: DistSimplePackaging, section: PendingDevSection?, foreign: Boolean, add: (IjPluginDeviation, String) -> Unit) {
  if (packaging.crossHalfCauses.isEmpty()) {
    add(IjPluginDeviation.CROSS_HALF, "")
  }
  for (cause in packaging.crossHalfCauses) {
    when (cause) {
      DistCrossHalfCause.TEST_MODULES -> add(IjPluginDeviation.TEST_MODULE, packaging.testModules.joinToString())
      DistCrossHalfCause.NO_OWN_DESCRIPTOR -> when {
        foreign -> add(IjPluginDeviation.FOREIGN_SECTION, "")
        section?.leafLeftOut == DevSectionLeafLeftOut.OTHER_HALF_CONTENT_MODULE -> {}
        else -> add(IjPluginDeviation.CROSS_HALF, "no own descriptor leaf" + (section?.leafLeftOut?.let { ", $it" } ?: ""))
      }
      DistCrossHalfCause.OTHER_HALF_REUSE -> {}
      DistCrossHalfCause.RELOCATED_REUSE -> add(IjPluginDeviation.RELOCATED_CONTENT_MODULE_JAR, "reused by a community plugin")
      DistCrossHalfCause.REUSE_DIFFERS,
      DistCrossHalfCause.OTHER_HALF_MODULE,
      DistCrossHalfCause.OTHER_HALF_LIBRARY,
      DistCrossHalfCause.OTHER_HALF_FILE -> add(IjPluginDeviation.CROSS_HALF, cause.name)
    }
  }
}

private fun checkJars(
  mainModule: String,
  packaging: DistSimplePackaging,
  contentModules: Set<String>,
  libraryJars: (String) -> List<String>?,
  add: (IjPluginDeviation, String) -> Unit,
) {
  val mainJar = "lib/" + mainModule.removePrefix("intellij.").replace('.', '-') + ".jar"
  for ((destination, tokens) in packaging.jars) {
    val modules = tokens.filterNot(::isLabelToken)
    val libraries = tokens.filter(::isLabelToken)
    if (mainModule in modules) {
      if (destination != mainJar) {
        add(IjPluginDeviation.MAIN_JAR_NAME, "$destination, and the convention is $mainJar")
      }
      // A content module in the main jar is the `package` merge, which `checkPlacement` checks.
      val others = modules.filter { it != mainModule && it !in contentModules }
      if (others.isNotEmpty()) {
        add(IjPluginDeviation.MODULE_IN_OTHER_JAR, "$destination holds ${others.joinToString()}")
      }
      if (libraries.isNotEmpty()) {
        add(IjPluginDeviation.LIBRARY_IN_MAIN_JAR, "$destination holds ${libraries.joinToString()}")
      }
      continue
    }
    if (modules.isNotEmpty()) {
      // A content module jar that the plugin packs itself holds the module and its libraries, as `IjPluginPackager` packs
      // it. `checkPlacement` checks its destination.
      val module = modules.singleOrNull()
      if (module == null || module !in contentModules) {
        add(IjPluginDeviation.MODULE_IN_OTHER_JAR, "$destination holds ${modules.joinToString()}")
      }
      continue
    }
    if (!destination.startsWith("lib/") || destination.count { it == '/' } != 1) {
      add(IjPluginDeviation.JAR_IN_SUBDIRECTORY, destination)
      continue
    }
    val library = libraries.singleOrNull()
    if (library == null) {
      add(IjPluginDeviation.LIBRARIES_IN_ONE_JAR, "$destination holds ${libraries.joinToString()}")
      continue
    }
    val jarNames = libraryJars(library)
    if (jarNames == null) {
      add(IjPluginDeviation.UNKNOWN_LIBRARY, library)
      continue
    }
    if (jarNames.size != 1) {
      add(IjPluginDeviation.LIBRARY_OF_SEVERAL_JARS, "$destination holds ${jarNames.size} jars of $library")
      continue
    }
    val expected = "lib/" + removeVersionFromJar(jarNames.single())
    if (destination != expected) {
      add(IjPluginDeviation.LIBRARY_JAR_NAME, "$destination, and the convention is $expected")
    }
  }
}

/**
 * The deviations of the product facts of [entry]. A refused content module that the half does not place is no deviation:
 * the bridge skips an unbound optional module, as `ij_plugin` does outside the monorepo.
 */
private fun checkEntry(entry: PluginDescriptorEntry, boundPackages: Set<Path>, index: DistBazelIndex, add: (IjPluginDeviation, String) -> Unit) {
  if (entry.variant.isNotEmpty()) add(IjPluginDeviation.VARIANTS, entry.variant)
  statedMarkers(entry).takeIf { it.isNotEmpty() }?.let { add(IjPluginDeviation.MARKERS, it.joinToString()) }
  statedVersionSuffix(entry).takeIf { it.isNotEmpty() }?.let { add(IjPluginDeviation.VERSION_SUFFIX, it) }
  val refused = entry.refusedContentModules.filter { index.location(it) != null }
  if (refused.isNotEmpty()) add(IjPluginDeviation.REFUSED_CONTENT_MODULES, refused.joinToString())
  if (entry.retainProductDescriptor) add(IjPluginDeviation.RETAIN_PRODUCT_DESCRIPTOR, "")
  if (entry.exactVersion) add(IjPluginDeviation.EXACT_VERSION, "")
  entry.compatibleBuildRange?.let { add(IjPluginDeviation.COMPATIBLE_BUILD_RANGE, it) }
  if (!entry.embedsContentModules) add(IjPluginDeviation.SCRAMBLE, "")
  if (entry.embeddedProductDescriptor != null) add(IjPluginDeviation.EMBEDDED_PRODUCT_DESCRIPTOR, "")
  if (entry.libraryDescriptors.isNotEmpty()) add(IjPluginDeviation.LIBRARY_DESCRIPTORS, entry.libraryDescriptorRows.joinToString { it.libraryName })
  val foreign = entry.includeDescriptors.map { it.relativePath }.filter { row -> containingPackageDirectory(row, index) !in boundPackages }
  if (foreign.isNotEmpty()) add(IjPluginDeviation.FOREIGN_XI_INCLUDE, foreign.joinToString())
}

/**
 * The directory of the package that holds the descriptor row [relativePath]: the nearest directory above it with a
 * `BUILD.bazel`, or `null` when no directory up to the root of its half has one.
 */
private fun containingPackageDirectory(relativePath: String, index: DistBazelIndex): Path? {
  val communityPath = index.communityRelativePath(relativePath)
  val root = if (communityPath == null) index.projectRoot else index.communityRoot
  var directory: Path? = root.resolve(communityPath ?: relativePath).parent
  while (directory != null && directory.startsWith(root)) {
    if (Files.exists(directory.resolve(BUILD_FILE_NAME))) {
      return directory
    }
    directory = directory.parent
  }
  return null
}

/**
 * The jar file names of every library container label of [targets], keyed by the label in both spellings of a community
 * label, `@community//pkg` and `//pkg`. The first record of a label wins.
 */
internal fun libraryJarFileNames(targets: BazelTargetsInfo.TargetsFile): Map<String, List<String>> {
  val exact = HashMap<String, List<String>>()
  val libraries = targets.projectLibraries.values.asSequence() + targets.modules.values.asSequence().flatMap { it.moduleLibraries.values }
  for (library in libraries) {
    exact.putIfAbsent(library.target, library.jars.map { it.substringAfterLast('/') })
  }
  val result = HashMap(exact)
  for ((label, jars) in exact) {
    val other = when {
      label.startsWith(COMMUNITY_REPOSITORY_PREFIX) -> "//" + label.removePrefix(COMMUNITY_REPOSITORY_PREFIX)
      label.startsWith("//") -> COMMUNITY_REPOSITORY_PREFIX + label.removePrefix("//")
      else -> continue
    }
    result.putIfAbsent(other, jars)
  }
  return result
}

/**
 * The jar file names of the library token [token] of a packaging: the names of its container in [libraryJars], or the
 * file name of a jar file label.
 */
internal fun libraryTokenJarNames(token: String, libraryJars: Map<String, List<String>>): List<String>? {
  libraryJars.get(token)?.let { return it }
  return if (token.endsWith(".jar")) listOf(token.substringAfterLast(':').substringAfterLast('/')) else null
}

/**
 * The `ij_plugin` label of each plugin of [allowlist] that [conformances] holds, keyed by main module and sorted.
 *
 * A plugin of [allowlist] outside [conformances] is not planned by this half, so it gets no entry. A plugin of
 * [allowlist] that does not conform stops the run, and the message names its deviations. [halfName] names the half in
 * that message.
 */
internal fun selectIjPluginComponents(
  conformances: Collection<IjPluginConformance>,
  allowlist: Set<String>,
  halfName: String,
): Map<String, String> {
  val result = TreeMap<String, String>()
  val failures = ArrayList<String>()
  for (conformance in conformances) {
    if (conformance.mainModule !in allowlist) {
      continue
    }
    val label = conformance.ijPluginLabel
    if (!conformance.conforming || label == null) {
      failures.add("${conformance.mainModule}: ${conformance.deviations.joinToString(separator = "; ")}")
      continue
    }
    result.put(conformance.mainModule, label)
  }
  check(failures.isEmpty()) {
    "The ${halfName} half cannot take the ij_plugin target as the component of these plugins of IJ_PLUGIN_COMPONENT_PLUGINS, " +
    "because their layout does not conform to the ij_plugin convention:\n" + failures.sorted().joinToString(separator = "\n") { "  $it" }
  }
  return result
}

/**
 * The `ij_plugin` conformance report of one half, as tab-separated lines.
 *
 * Each line of a plugin is `ij-plugin`, the half, the main module, `yes` or `no`, `component` for a plugin of [allowlist]
 * or `section` for another one, the `ij_plugin` label or `-`, and the deviations separated by `; `. The plugins are
 * sorted by main module. Each summary line is `ij-plugin-summary`, the half, a count and a text: first the conforming plugins, then each deviation by the number of plugins it stops, most
 * common first. A plugin with several deviations counts under each of them. The `alone` count is the number of plugins
 * with no other deviation. [allowlist] names the plugins whose component is their `ij_plugin` target.
 *
 * Each line of a candidate is `ij-plugin-candidate`, the half, the main module and the `ij_plugin` label: a conforming
 * plugin outside [allowlist]. A community plugin is a candidate only when it is one in both halves.
 */
internal fun renderIjPluginConformanceReport(halfName: String, conformances: Collection<IjPluginConformance>, allowlist: Set<String>): String {
  val sorted = conformances.sortedBy { it.mainModule }
  return buildString {
    for (conformance in sorted) {
      append("ij-plugin\t").append(halfName).append('\t').append(conformance.mainModule).append('\t')
      append(if (conformance.conforming) "yes" else "no").append('\t')
      append(if (conformance.mainModule in allowlist) "component" else "section").append('\t')
      append(conformance.ijPluginLabel ?: "-").append('\t')
      append(conformance.deviations.joinToString(separator = "; ")).append('\n')
    }
    for (conformance in sorted) {
      val label = conformance.ijPluginLabel
      if (conformance.conforming && label != null && conformance.mainModule !in allowlist) {
        append("ij-plugin-candidate\t").append(halfName).append('\t').append(conformance.mainModule).append('\t').append(label).append('\n')
      }
    }
    val conforming = sorted.count { it.conforming }
    append("ij-plugin-summary\t").append(halfName).append('\t').append(conforming).append("\tconforming plugins of ").append(sorted.size).append('\n')
    val byDeviation = TreeMap<IjPluginDeviation, MutableList<IjPluginConformance>>()
    for (conformance in sorted) {
      for (deviation in conformance.deviations.mapTo(LinkedHashSet()) { it.deviation }) {
        byDeviation.computeIfAbsent(deviation) { ArrayList() }.add(conformance)
      }
    }
    for ((deviation, plugins) in byDeviation.entries.sortedWith(compareByDescending<Map.Entry<IjPluginDeviation, List<IjPluginConformance>>> { it.value.size }.thenBy { it.key })) {
      val alone = plugins.count { plugin -> plugin.deviations.all { it.deviation == deviation } }
      append("ij-plugin-summary\t").append(halfName).append('\t').append(plugins.size).append('\t')
      append(deviation.text).append(" (").append(alone).append(" alone)\n")
    }
  }
}
