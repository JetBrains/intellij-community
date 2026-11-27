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
 * attribute of the target, or `null` for `$auto`.
 */
internal class IjPluginDeclaration(
  @JvmField val label: String,
  @JvmField val directoryName: String?,
)

/**
 * The declaration of the `ij_plugin` target [label] of [mainModule] in the text [buildFile] of its `BUILD.bazel`.
 *
 * The converter writes `directory_name` into the `plugin <main module>` section, as a person states it.
 */
internal fun readIjPluginDeclaration(label: String, mainModule: String, buildFile: String): IjPluginDeclaration {
  val pluginSection = generatedSection(buildFile, "plugin $mainModule").orEmpty()
  return IjPluginDeclaration(
    label = label,
    directoryName = DIRECTORY_NAME_ATTRIBUTE.find(pluginSection)?.groupValues?.get(1)?.takeIf { it != "\$auto" },
  )
}

private val DIRECTORY_NAME_ATTRIBUTE = Regex("""\bdirectory_name\s*=\s*"([^"]*)"""")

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
 *
 * [copies] are the files that the `non_classpath_data` of the module copies into the plugin directory. [unreadCopies]
 * names each entry or expression of `non_classpath_data` that the generator cannot read, so the copies of the module
 * are unknown.
 */
internal class IjPluginModuleDeclaration(
  @JvmField val packedDeps: Boolean,
  @JvmField val copies: List<IjPluginCopy> = emptyList(),
  @JvmField val unreadCopies: List<String> = emptyList(),
)

/**
 * One copy into the plugin directory: a file or a directory tree at [destination], from [source], with [mode].
 * [mode] is `420` for `0644` and `493` for `0755`.
 */
internal data class IjPluginCopy(
  @JvmField val destination: String,
  @JvmField val source: Path,
  @JvmField val directory: Boolean,
  @JvmField val mode: Int,
) {
  override fun toString(): String = (if (directory) "tree " else "file ") + destination + " from " + source + (if (directory) "" else " mode " + Integer.toOctalString(mode))
}

/**
 * The module declaration of [module] in the text [buildFile] of the package at [packageDir], or `null` when the file
 * has no `build <module>` section.
 *
 * The converter copies `non_classpath_data` into the build section as a person states it. The generator reads an entry
 * that names a `pkg_files` target in one of two forms. A tree copy is `srcs` as a `glob` of one pattern that takes every
 * file below a directory, with `strip_prefix = strip_prefix.from_pkg` of that directory or of a directory above it. A
 * file copy is `srcs` as a list of files. Each may state `prefix` and `attributes = pkg_attributes(mode = "...")`. Any
 * other entry or attribute is an unread copy. [otherPackage] gives the text and the directory of the `BUILD.bazel` of
 * an absolute package label such as `//pkg`, or `null` when the run cannot read it.
 */
internal fun readIjPluginModuleDeclaration(
  module: String,
  buildFile: String,
  packageDir: Path,
  otherPackage: (String) -> Pair<String, Path>? = { null },
): IjPluginModuleDeclaration? {
  val section = generatedSection(buildFile, "build $module") ?: return null
  val callStart = section.indexOf("ij_plugin_module(")
  val isPluginModule = callStart != -1
  val copies = ArrayList<IjPluginCopy>()
  val unread = ArrayList<String>()
  val call = if (isPluginModule) {
    val text = stripComments(section)
    val open = text.indexOf("ij_plugin_module(") + "ij_plugin_module".length
    matchingParenthesis(text, open)?.let { close -> topLevelArguments(text.substring(open + 1, close)) }
  }
  else {
    null
  }
  if (isPluginModule && call == null) {
    unread.add("the ij_plugin_module call")
  }
  val data = call?.get("non_classpath_data")
  // Only one list of string literals is read. A concatenation, a `select` or a variable is an unread copy.
  if (data != null && !STRING_LIST.matches(data)) {
    unread.add("the expression ${data.replace(WHITESPACE, " ")}")
  }
  else if (data != null) {
    val list = STRING_LITERAL.findAll(data).map { it.groupValues[1] }.toList()
    for (entry in list) {
      val (text, directory) = when {
        entry.startsWith(":") -> buildFile to packageDir
        entry.startsWith("//") || entry.startsWith(COMMUNITY_REPOSITORY_PREFIX) -> otherPackage(entry.substringBefore(':'))
        else -> null
      } ?: (null to null)
      val name = if (':' in entry) entry.substringAfter(':') else entry.substringAfterLast('/')
      val call = if (text == null) null else findPkgFilesCall(text, name)
      val parsed = if (call == null || directory == null) null else readPkgFiles(call, directory)
      if (parsed == null) unread.add("the entry $entry") else copies.addAll(parsed)
    }
  }
  return IjPluginModuleDeclaration(
    packedDeps = call?.containsKey("packed_deps") ?: (isPluginModule && PACKED_DEPS_ATTRIBUTE.containsMatchIn(section)),
    copies = copies,
    unreadCopies = unread,
  )
}

private val STRING_LIST = Regex("""^\[\s*(?:"[^"]*"\s*,\s*)*(?:"[^"]*"\s*)?]$""")

private val WHITESPACE = Regex("""\s+""")

/** [text] without its `#` comments. A `#` inside a string literal stays. */
private fun stripComments(text: String): String {
  val result = StringBuilder(text.length)
  var inString = false
  var inComment = false
  for ((i, c) in text.withIndex()) {
    when {
      inComment -> if (c == '\n') {
        inComment = false
        result.append(c)
      }
      inString -> {
        result.append(c)
        if (c == '"' && text[i - 1] != '\\') inString = false
      }
      c == '#' -> inComment = true
      else -> {
        if (c == '"') inString = true
        result.append(c)
      }
    }
  }
  return result.toString()
}

private val STRING_LITERAL = Regex(""""([^"]*)"""")

private val PKG_FILES_ATTRIBUTES = setOf("name", "srcs", "prefix", "strip_prefix", "attributes", "visibility")

/** The argument text of the `pkg_files(...)` call named [name] in [buildFile], or `null` when there is none. */
private fun findPkgFilesCall(buildFile: String, name: String): String? {
  var from = 0
  while (true) {
    val start = buildFile.indexOf("pkg_files(", from)
    if (start == -1) return null
    val open = start + "pkg_files".length
    val close = matchingParenthesis(buildFile, open) ?: return null
    val arguments = buildFile.substring(open + 1, close)
    if (topLevelArguments(arguments).get("name") == "\"$name\"") return arguments
    from = close
  }
}

/** The index of the parenthesis that closes the one at [open], or `null` when the text does not close it. */
private fun matchingParenthesis(text: String, open: Int): Int? {
  var depth = 0
  var inString = false
  for (i in open until text.length) {
    val c = text[i]
    if (inString) {
      if (c == '"' && text[i - 1] != '\\') inString = false
      continue
    }
    when (c) {
      '"' -> inString = true
      '(', '[', '{' -> depth++
      ')', ']', '}' -> {
        depth--
        if (depth == 0) return i
      }
    }
  }
  return null
}

/** The keyword arguments of a call text, keyed by name, each value trimmed. A positional argument gets the key `""`. */
private fun topLevelArguments(arguments: String): Map<String, String> {
  val result = LinkedHashMap<String, String>()
  var depth = 0
  var inString = false
  var start = 0
  fun flush(end: Int) {
    val part = arguments.substring(start, end).trim()
    if (part.isEmpty() || part.startsWith("#")) return
    val equals = part.indexOf('=')
    if (equals == -1 || part.substring(0, equals).trim().any { !it.isLetterOrDigit() && it != '_' }) result.put("", part)
    else result.put(part.substring(0, equals).trim(), part.substring(equals + 1).trim())
  }
  for ((i, c) in arguments.withIndex()) {
    if (inString) {
      if (c == '"' && arguments[i - 1] != '\\') inString = false
      continue
    }
    when (c) {
      '"' -> inString = true
      '(', '[', '{' -> depth++
      ')', ']', '}' -> depth--
      ',' -> if (depth == 0) {
        flush(i)
        start = i + 1
      }
    }
  }
  flush(arguments.length)
  return result
}

private val GLOB_ONE_TREE = Regex("""^glob\(\s*\[\s*"([^"*]+)/\*\*"\s*,?\s*]\s*,?\s*\)$""")

private val FILE_LIST = Regex("""^\[\s*("[^"*]+"\s*,?\s*)+]$""")

private val STRIP_FROM_PACKAGE = Regex("""^strip_prefix\.from_pkg\(\s*(?:"([^"]*)")?\s*\)$""")

private val PKG_MODE = Regex("""^pkg_attributes\(\s*mode\s*=\s*"(0?[0-7]{3})"\s*,?\s*\)$""")

/** The copies of one `pkg_files` call, or `null` when it has a form that [readIjPluginModuleDeclaration] does not read. */
private fun readPkgFiles(arguments: String, packageDir: Path): List<IjPluginCopy>? {
  val values = topLevelArguments(arguments)
  if (values.keys.any { it !in PKG_FILES_ATTRIBUTES }) return null
  val prefix = values.get("prefix")?.let { STRING_LITERAL.matchEntire(it)?.groupValues?.get(1) ?: return null }.orEmpty().trim('/')
  val mode = values.get("attributes")?.let { attributes -> PKG_MODE.matchEntire(attributes)?.groupValues?.get(1)?.toInt(8) ?: return null } ?: 420
  val strip = values.get("strip_prefix")?.let { STRIP_FROM_PACKAGE.matchEntire(it) ?: return null }
  val stripDirectory = strip?.groupValues?.get(1)?.trim('/')
  val srcs = values.get("srcs") ?: return null
  fun destination(relative: String) = if (prefix.isEmpty()) relative else "$prefix/$relative"
  GLOB_ONE_TREE.matchEntire(srcs)?.let { tree ->
    val directory = tree.groupValues[1].trim('/')
    if (strip == null) return null
    val below = when {
      stripDirectory.isNullOrEmpty() -> directory
      directory == stripDirectory -> ""
      directory.startsWith("$stripDirectory/") -> directory.removePrefix("$stripDirectory/")
      else -> return null
    }
    val treeDestination = listOf(prefix, below).filter { it.isNotEmpty() }.joinToString("/")
    return listOf(IjPluginCopy(destination = treeDestination, source = packageDir.resolve(directory).normalize(), directory = true, mode = mode))
  }
  if (!FILE_LIST.matches(srcs)) return null
  val result = ArrayList<IjPluginCopy>()
  for (file in STRING_LITERAL.findAll(srcs).map { it.groupValues[1] }) {
    val relative = when {
      strip == null -> file.substringAfterLast('/')
      stripDirectory.isNullOrEmpty() -> file
      file.startsWith("$stripDirectory/") -> file.removePrefix("$stripDirectory/")
      else -> return null
    }
    result.add(IjPluginCopy(destination = destination(relative), source = packageDir.resolve(file).normalize(), directory = false, mode = mode))
  }
  return result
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
  COPIES_DIFFER("copied files that the non_classpath_data of the plugin modules states differently"),
  UNREAD_COPIES("a copy or a non_classpath_data entry that the generator cannot compare"),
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
  checkCopies(mainModule = mainModule, packaging = packaging, entry = baseline, index = index, moduleFacts = moduleFacts, add = ::add)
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
 * Compares the copies of [packaging] with the copies that the `non_classpath_data` of the main module and of each
 * content module of [entry] states, because the bridge copies exactly those. The copies of a content module go below
 * `modules/<module>/`, as `ij_plugin` places them. The comparison is file by file: a tree
 * copy stands for each file below its directory, and a directory with a `BUILD.bazel` of its own is another package.
 * A file of a tree copy of the plan keeps its source mode. A directory artifact, an executable pattern, a copy of a
 * target and an unread `non_classpath_data` entry are deviations, because the generator cannot compare them.
 */
private fun checkCopies(
  mainModule: String,
  packaging: DistSimplePackaging,
  entry: PluginDescriptorEntry?,
  index: DistBazelIndex,
  moduleFacts: IjPluginModuleFacts,
  add: (IjPluginDeviation, String) -> Unit,
) {
  val planned = HashSet<IjPluginCopy>()
  val unread = ArrayList<String>()
  for ((destination, label) in packaging.files) {
    val prefix = packaging.filePrefixes.get(destination)
    when {
      destination in packaging.treeFiles -> unread.add("the directory artifact $label at $destination")
      prefix != null -> planned.add(IjPluginCopy(destination = destination, source = repositoryPath(prefix, index), directory = true, mode = 420))
      else -> {
        val source = labelPath(label, index)
        if (source == null || !Files.isRegularFile(source)) {
          unread.add("the target $label at $destination")
          continue
        }
        val mode = if (destination in packaging.executables) 493 else 420
        planned.add(IjPluginCopy(destination = destination, source = source, directory = false, mode = mode))
      }
    }
  }
  packaging.executables.filter { it !in packaging.files }.mapTo(unread) { "the executable pattern $it" }
  val declared = HashSet<IjPluginCopy>()
  val modules = linkedSetOf(mainModule) + entry?.contentModules.orEmpty().map { it.name }.filter { index.location(it) != null }
  for (module in modules) {
    val declaration = moduleFacts.declaration(module)
    if (declaration == null) {
      if (module == mainModule) unread.add("the build section of $module")
      continue
    }
    declaration.unreadCopies.mapTo(unread) { "$it of the non_classpath_data of $module" }
    // `ij_plugin` copies the data of a content module below `modules/<module>/`.
    val prefix = if (module == mainModule) "" else "modules/$module"
    declaration.copies.mapTo(declared) { copy ->
      if (prefix.isEmpty()) copy else copy.copy(destination = if (copy.destination.isEmpty()) prefix else "$prefix/${copy.destination}")
    }
  }
  if (unread.isNotEmpty()) {
    add(IjPluginDeviation.UNREAD_COPIES, unread.joinToString())
  }
  val plannedFiles = expandCopies(planned, keepSourceModes = true)
  val declaredFiles = expandCopies(declared, keepSourceModes = false)
  if (plannedFiles != declaredFiles) {
    val plannedOnly = (plannedFiles - declaredFiles).map { it.toString() }.sorted()
    val declaredOnly = (declaredFiles - plannedFiles).map { it.toString() }.sorted()
    fun shown(files: List<String>) = files.take(SHOWN_COPIES).joinToString() + if (files.size > SHOWN_COPIES) " and ${files.size - SHOWN_COPIES} more" else ""
    add(IjPluginDeviation.COPIES_DIFFER, "only the plan copies [${shown(plannedOnly)}], only the non_classpath_data copies [${shown(declaredOnly)}]")
  }
}

private const val SHOWN_COPIES = 3

/**
 * Each file that [copies] place, as a file copy. A tree copy takes each regular file below its directory and stops at a
 * directory with a `BUILD.bazel` or a `BUILD` of its own. With [keepSourceModes], a file of a tree takes `0755` when its
 * source is executable, else the mode of the copy.
 */
private fun expandCopies(copies: Collection<IjPluginCopy>, keepSourceModes: Boolean): Set<IjPluginCopy> {
  val result = HashSet<IjPluginCopy>()
  for (copy in copies) {
    if (!copy.directory) {
      result.add(copy)
      continue
    }
    if (!Files.isDirectory(copy.source)) continue
    Files.walkFileTree(copy.source, object : java.nio.file.SimpleFileVisitor<Path>() {
      override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
        if (dir != copy.source && (Files.exists(dir.resolve("BUILD.bazel")) || Files.exists(dir.resolve("BUILD")))) {
          return java.nio.file.FileVisitResult.SKIP_SUBTREE
        }
        return java.nio.file.FileVisitResult.CONTINUE
      }

      override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
        if (attrs.isRegularFile) {
          val relative = copy.source.relativize(file).toString().replace('\\', '/')
          val destination = if (copy.destination.isEmpty()) relative else "${copy.destination}/$relative"
          val mode = if (keepSourceModes && Files.isExecutable(file)) 493 else copy.mode
          result.add(IjPluginCopy(destination = destination, source = file.normalize(), directory = false, mode = mode))
        }
        return java.nio.file.FileVisitResult.CONTINUE
      }
    })
  }
  return result
}

/** The file of a repository-relative path of the run: a path below `community/` against the community root. */
private fun repositoryPath(relativePath: String, index: DistBazelIndex): Path {
  val communityPath = index.communityRelativePath(relativePath)
  return (if (communityPath == null) index.projectRoot.resolve(relativePath) else index.communityRoot.resolve(communityPath)).normalize()
}

/** The file of a source label in the recorded form, or `null` for a label of another repository. */
private fun labelPath(label: String, index: DistBazelIndex): Path? {
  val root = when {
    label.startsWith(COMMUNITY_REPOSITORY_PREFIX) -> index.communityRoot
    label.startsWith("//") -> index.projectRoot
    else -> return null
  }
  val packagePath = label.substringAfter("//").substringBefore(':')
  val name = if (':' in label) label.substringAfter(':') else packagePath.substringAfterLast('/')
  return root.resolve(packagePath).resolve(name).normalize()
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
