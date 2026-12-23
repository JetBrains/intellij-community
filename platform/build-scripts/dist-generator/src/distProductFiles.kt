// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.jetbrains.intellij.build.impl.productInfo.encodeProductLaunchModel
import org.jetbrains.intellij.build.impl.qodana.QODANA_COMMON_VM_OPTIONS
import org.jetbrains.intellij.build.productLayout.discovery.DiscoveredProduct
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap

/** The index of the product files. Its tables have one entry per product. */
internal const val DIST_PLAN_RELATIVE_PATH: String = "build/dist_plan.bzl"

/** The values that the products of one family share. */
internal const val DIST_PRODUCT_VALUES_RELATIVE_PATH: String = "build/dist_product_values.bzl"

/** The third-party libraries of the installer products, one row per library. */
internal const val DIST_LIBRARIES_RELATIVE_PATH: String = "build/dist_third_party_libraries.bzl"

/** The functions of a product file, in the ultimate spelling. */
private const val DIST_PRODUCT_RULE = "@community//build:dist_product.bzl"

private val DIST_PRODUCT_FUNCTIONS = listOf(
  "archive", "file", "library", "merged", "payload", "platform_archives", "platform_files", "product_libraries", "product_variant", "with_fields",
)

/**
 * The facts of one product as a tree, [facts], and the place of its file.
 *
 * [facts] is the value of `PRODUCT` in the file `<fileName>.bzl` of [packagePath]. [base] is the key of the product whose
 * file states the common facts, or `null`. See [renderProductFiles].
 */
internal class ProductFile(
  @JvmField val product: String,
  @JvmField val packagePath: String,
  @JvmField val fileName: String,
  @JvmField val family: String,
  @JvmField val base: String?,
  @JvmField val facts: StarlarkCall,
)

/** The third-party libraries of one installer product: the labels of the declarations and the keys of the catalog. */
internal data class ProductLibraries(@JvmField val declarations: List<String>, @JvmField val keys: List<String>)

/**
 * The base of each product of [planned] that differs from another one only in its `rootModule`: the product with the same
 * properties class and without a `rootModule`.
 */
internal fun distProductBases(products: List<DiscoveredProduct>, planned: Set<String>): Map<String, String> {
  val byClass = products.filter { it.name in planned }.groupBy { it.config.className }
  val result = TreeMap<String, String>()
  for (group in byClass.values) {
    val base = group.singleOrNull { it.config.rootModule == null } ?: continue
    group.filter { it.config.rootModule != null }.forEach { result.put(it.name, base.name) }
  }
  return result
}

/** The `distPackage` of `build/dev-build.json` of each product of [planned]. The run fails for a product without one. */
internal fun distProductPackages(products: List<DiscoveredProduct>, planned: Collection<String>): Map<String, String> {
  val packages = products.associate { it.name to it.config.distPackage }
  return planned.associateWith { product ->
    checkNotNull(packages.get(product)) { "The product '$product' has a distribution plan, so build/dev-build.json must state its distPackage" }
  }
}

/** The case-safe name of the product. It names the product file and the targets of the product. */
internal val ProductComponentPlan.caseSafeName: String
  get() = launchModelRelativePath.substringAfterLast('/').removeSuffix(LAUNCH_MODEL_SUFFIX)

internal const val FRONTEND_FAMILY: String = "FRONTEND"
private const val LANGUAGE_SERVER_FAMILY = "LANGUAGE_SERVER"
private const val IDE_FAMILY = "IDE"

/** [descriptors] are the descriptor facts of the half, and [base] is the key of the base product, see [ProductFile.base]. */
internal fun productFile(product: ProductComponentPlan, packagePath: String, base: String?, descriptors: ProductDescriptorFacts): ProductFile {
  val model = Json.parseToJsonElement(encodeProductLaunchModel(product.launchModel)).jsonObject
  val fileName = product.caseSafeName
  val payloads = product.payloads.map { payload ->
    if (payload.name == PLATFORM_LIB_COMPONENT) descriptors.payloads.get(product.platformPrefix) ?: payload else payload
  }
  return ProductFile(
    product = product.platformPrefix,
    packagePath = packagePath,
    fileName = fileName,
    family = when {
      product.platformPrefix.endsWith("JetBrainsClient") -> FRONTEND_FAMILY
      "languageServer" in model -> LANGUAGE_SERVER_FAMILY
      else -> IDE_FAMILY
    },
    base = base,
    facts = starlarkStruct(
      "case_safe_name" to fileName.takeIf { it != product.platformPrefix }?.let(::starlarkText),
      "application_info" to applicationInfoFacts(product.applicationInfoSources, productCode = descriptors.productCodes.get(product.platformPrefix)),
      "content" to descriptors.contents.get(product.platformPrefix),
      "content_of" to descriptors.contentOf.get(product.platformPrefix)?.let(::starlarkText),
      "component_inputs" to StarlarkDict(payloads.sortedBy(ComponentPayload::name).associate { it.name to payloadFacts(it) }),
      "plan" to planFacts(product, model),
      "platform_jar_order" to product.platformJarOrder?.let { order ->
        starlarkStruct("first" to starlarkStrings(order.first), "last" to starlarkStrings(order.last))
      },
    ),
  )
}

private fun applicationInfoFacts(sources: ApplicationInfoSources, productCode: String?): StarlarkValue = starlarkStruct(
  "source" to starlarkText(sources.source),
  "host" to sources.host?.let(::starlarkText),
  "product_code" to productCode?.let(::starlarkText),
  "replacements" to namesOrNull(sources.replacements),
)

private fun namesOrNull(names: Collection<String>): StarlarkValue? = if (names.isEmpty()) null else starlarkStrings(names)

private fun payloadFacts(payload: ComponentPayload): StarlarkValue = starlarkStruct(
  "module_sets" to namesOrNull(payload.moduleSets),
  "packed_content_module_jars" to namesOrNull(payload.packedContentModuleJars),
  "module_system_loaded" to
    if (payload.packedContentModuleJars.isEmpty()) namesOrNull(payload.moduleSystemLoaded) else starlarkStrings(payload.moduleSystemLoaded),
  "residual_jars" to if (payload.residualJars.isEmpty()) null else StarlarkDict(payload.residualJars.toSortedMap().mapValues { residualJarFacts(it.value) }),
  "plugin_classpath_prefix" to payload.pluginClasspathPrefix?.let(::starlarkText),
)

/** One residual jar as a `struct(...)`. An empty list is left out, because the reader supplies that default. */
internal fun residualJarFacts(jar: ResidualPlatformJar): StarlarkValue = starlarkStruct(
  "modules" to namesOrNull(jar.modules),
  "libraries" to namesOrNull(jar.libraries),
  "patches" to if (jar.patches.isEmpty()) null else StarlarkDict(jar.patches.mapValues { starlarkText(it.value) }),
  "patched_module" to if (jar.patches.isEmpty()) null else starlarkText(requireNotNull(jar.patchedModule)),
)

private fun planFacts(product: ProductComponentPlan, model: JsonObject): StarlarkValue {
  val fields = ArrayList<Pair<String, StarlarkValue?>>()
  if (product.runtimeModuleRepository) {
    fields.add("runtime_module_repository" to starlarkBoolean(true))
    fields.add("embedded_frontend" to product.embeddedFrontend?.let(::starlarkText))
    fields.add("modular_loader" to if (product.modularLoader) starlarkBoolean(true) else null)
    fields.add("application_info_module" to starlarkText(product.applicationInfoModule))
  }
  fields.add("third_party_license_entries" to namesOrNull(product.thirdPartyLibraries?.licenseEntries.orEmpty()))
  fields.add("installer_artifacts" to product.installerArtifactNames?.let { names ->
    starlarkStruct(
      "base_name" to starlarkText(names.baseName),
      "doc_authoring_assets" to if (names.docAuthoringAssets) starlarkBoolean(true) else null,
      "linux_root_directory" to names.linuxRootDirectory?.let(::starlarkText),
      "target_prefix" to starlarkText(names.targetPrefix),
    )
  })
  fields.addAll(installerPlanFields(zkm = product.installerZkm, zips = product.installerPluginZips))
  fields.add("platform_assets" to StarlarkDict(product.platformAssets.files.filterValues { it.isNotEmpty() }.mapValues { (_, files) ->
    StarlarkList(files.map(::assetFacts))
  }))
  fields.add("platform_archives" to product.platformAssets.archiveTrees.filterValues { it.isNotEmpty() }.takeIf { it.isNotEmpty() }?.let { trees ->
    StarlarkDict(trees.mapValues { (_, items) -> StarlarkList(items.map(::archiveFacts)) })
  })
  fields.add("launch" to launchFacts(product, model))
  return starlarkStruct(fields)
}

/** The `file` call of the product files, see `dist_product.bzl`. */
private fun assetFacts(file: PlatformAssetFile): StarlarkValue = StarlarkCall(
  function = "file",
  arguments = listOf(starlarkText(file.source), starlarkText(file.path)),
  fields = if (file.executable) mapOf("executable" to starlarkBoolean(true)) else emptyMap(),
)

private fun archiveFacts(tree: PlatformArchiveTree): StarlarkValue = StarlarkCall(
  function = "archive",
  arguments = listOf(starlarkText(tree.repository), starlarkText(tree.directory)),
  fields = buildMap {
    put("includes", starlarkStrings(tree.includes))
    if (tree.executables.isNotEmpty()) {
      put("executables", starlarkStrings(tree.executables))
    }
    if (tree.allowEmpty) {
      put("allow_empty", starlarkBoolean(true))
    }
  },
)

/**
 * The facts of the launch model that Bazel reads at analysis time: the labels and the launcher overrides. Each scalar fact
 * lives once, in `model`.
 */
private fun launchFacts(product: ProductComponentPlan, model: JsonObject): StarlarkValue {
  fun icon(labels: MacAppIconLabels): StarlarkValue {
    return starlarkStruct("release" to starlarkText(labels.release), "eap" to starlarkText(labels.eap))
  }

  val launcher = starlarkStruct(
    "windows_gui" to if (product.windowsGuiLauncher) null else starlarkBoolean(false),
    "windows_console" to if (product.windowsConsoleLauncher) null else starlarkBoolean(false),
    "copies" to if (product.launcherCopies.isEmpty()) null else StarlarkDict(product.launcherCopies.mapValues { (_, copies) ->
      StarlarkDict(copies.mapValues { starlarkText(it.value) })
    }),
  )
  return starlarkStruct(
    "idea_properties" to starlarkText(product.ideaProperties),
    "mac_bundle" to product.macAppIcons?.let { icons -> starlarkStruct("icons" to StarlarkDict(icons.mapValues { icon(it.value) })) },
    "home_files" to if (product.homeFiles.isEmpty()) null else StarlarkDict(product.homeFiles.mapValues { (_, files) ->
      StarlarkDict(files.mapValues { starlarkBoolean(it.value) })
    }),
    "templates" to if (product.templateLabels.isEmpty()) null else StarlarkDict(product.templateLabels.mapValues { starlarkText(it.value) }),
    "icons" to if (product.homeIcons.isEmpty()) null else StarlarkDict(product.homeIcons.mapValues { (_, icons) ->
      StarlarkDict(icons.mapValues { icon(it.value) })
    }),
    "launcher" to launcher.takeIf { it.fields.isNotEmpty() },
    "model" to starlarkValue(compactLaunchModel(model)),
  )
}

/** [model] with a file association that states only an extension as this extension. `expand_launch_model` restores the form. */
private fun compactLaunchModel(model: JsonObject): JsonObject {
  val macBundle = model.get("macBundle") as? JsonObject ?: return model
  val associations = macBundle.get("fileAssociations") as? JsonArray ?: return model
  val compacted = JsonArray(associations.map { entry ->
    (entry as? JsonObject)?.takeIf { it.size == 1 }?.get("extension")?.takeIf { it is JsonPrimitive && it.isString } ?: entry
  })
  return JsonObject(model + ("macBundle" to JsonObject(macBundle + ("fileAssociations" to compacted))))
}

/**
 * The product files of a half and the values that they share, by path relative to the root of the half.
 *
 * A product file changes only with its product. So the products never name a value after another product. A shared value has
 * one of these names:
 *
 * - The meaning and the family of the products: `VM_OPTIONS_FRONTEND`. A product outside the majority of the family
 *   states its value itself, see [sharedValuesByName].
 * - The command that it describes: `LAUNCH_COMMAND_THINCLIENT`.
 * - The main module of the plugin that it describes: `ZKM_PLUGIN_INTELLIJ_ML_LLM_CORE`.
 *
 * A platform file, an archive or a residual jar that most products have is in a common table. A family table adds the entries
 * that most products of the family have. A product file states only the difference from the table of its family.
 *
 * A product with a [ProductFile.base] states only the values that differ from the base.
 */
internal fun renderProductFiles(files: List<ProductFile>, half: DistHalf): Map<String, String> {
  val byProduct = files.associateBy { it.product }
  val owners = files.filter { it.base == null }
  val shared = SharedProductValues()
  val factsByProduct = shared.extract(owners)

  val result = TreeMap<String, String>()
  result.put(DIST_PRODUCT_VALUES_RELATIVE_PATH, renderSharedValues(shared.definitions, half))
  for (file in files) {
    result.put(
      "${file.packagePath}/${file.fileName}.bzl",
      if (file.base == null) {
        renderProductFile(factsByProduct.getValue(file.product), shared.definitions.keys, half)
      }
      else {
        renderProductVariant(file = file, base = byProduct.getValue(file.base), half = half)
      },
    )
  }
  return result
}

private fun StringBuilder.appendLoads(text: String, sharedNames: Set<String>, half: DistHalf) {
  val identifiers = STARLARK_IDENTIFIER.findAll(text.replace(STARLARK_STRING_LITERAL, "\"\"")).mapTo(HashSet()) { it.value }
  val functions = DIST_PRODUCT_FUNCTIONS.filter(identifiers::contains)
  if (functions.isNotEmpty()) {
    append(LoadStatement(half.spellRule(DIST_PRODUCT_RULE), functions).render()).append('\n')
  }
  val values = sharedNames.filter(identifiers::contains)
  if (values.isNotEmpty()) {
    append(LoadStatement("//${DIST_PRODUCT_VALUES_RELATIVE_PATH.replace("/", ":")}", values).render()).append('\n')
  }
}

private val STARLARK_IDENTIFIER = Regex("[A-Za-z_][A-Za-z0-9_]*")
private val STARLARK_STRING_LITERAL = Regex(""""(?:[^"\\]|\\.)*"""")

/** A rule label in the spelling of the half: a community file names a community rule without the repository. */
internal fun DistHalf.spellRule(label: String): String = if (writesCommunityPackages) label.removePrefix("@community") else label

private fun renderProductFile(facts: StarlarkValue, sharedNames: Set<String>, half: DistHalf): String = buildString {
  val text = "PRODUCT = " + renderStarlark(facts, column = "PRODUCT = ".length) + "\n"
  append(half.generatedByHeader)
  append("\n")
  appendLoads(text, sharedNames, half)
  append("\n")
  append(text)
}

private fun renderProductVariant(file: ProductFile, base: ProductFile, half: DistHalf): String = buildString {
  val difference = starlarkDifference(base.facts, file.facts)
  fun pathList(path: List<String>): StarlarkValue = starlarkStrings(path)
  val values = StringBuilder()
  val removed = ArrayList<StarlarkValue>()
  for ((path, value) in difference) {
    if (value == null) {
      removed.add(pathList(path))
      continue
    }
    val prefix = "        (" + path.joinToString(", ", "[", "]", transform = ::quoteStarlarkString) + ", "
    values.append(prefix).append(renderStarlark(value, indent = INDENT + INDENT, column = prefix.length)).append("),\n")
  }
  val text = buildString {
    append("PRODUCT = product_variant(\n    BASE,\n")
    if (values.isNotEmpty()) {
      append("    values = [\n").append(values).append("    ],\n")
    }
    if (removed.isNotEmpty()) {
      append("    removed = ").append(renderStarlark(StarlarkList(removed), indent = INDENT)).append(",\n")
    }
    append(")\n")
  }
  append(half.generatedByHeader)
  append("\n")
  appendLoads(text, emptySet(), half)
  append("load(\"//").append(base.packagePath).append(':').append(base.fileName).append(".bzl\", BASE = \"PRODUCT\")\n\n")
  append(text)
}

private fun renderSharedValues(definitions: Map<String, StarlarkValue>, half: DistHalf): String = buildString {
  val text = definitions.entries.joinToString("\n") { (name, value) -> "$name = " + renderStarlark(value, column = name.length + 3) + "\n" }
  append(half.generatedByHeader)
  append("#\n")
  append("# The values that several products state alike. A name ends with the family of these products: `FRONTEND`, `IDE` or\n")
  append("# `LANGUAGE_SERVER`. A value of one product is in the file of that product, see `dist_plan.bzl`.\n")
  append("\n")
  appendLoads(text, emptySet(), half)
  append("\n")
  append(text)
}

/** Finds the shared values of the product files, see [renderProductFiles]. */
private class SharedProductValues {
  @JvmField val definitions: MutableMap<String, StarlarkValue> = LinkedHashMap()

  /** The facts of each product with the name of each shared value in its place. */
  fun extract(files: List<ProductFile>): Map<String, StarlarkValue> {
    val tables = listOf(
      LayeredTable("PLATFORM_FILES", "platform_files", listOf("plan", "platform_assets")),
      LayeredTable("PLATFORM_ARCHIVES", "platform_archives", listOf("plan", "platform_archives")),
      LayeredTable("RESIDUAL_JARS", "merged", listOf("component_inputs", "platform_lib", "residual_jars")),
    )
    val references = tables.associate { it.path to it.extract(files, definitions) }
    var facts: Map<String, StarlarkValue> = files.associateTo(LinkedHashMap()) { file ->
      file.product to transformStarlark(file.facts) { path, value ->
        when {
          references.containsKey(path) -> references.getValue(path).getValue(file.product)
          path.size == 2 && path.first() == "component_inputs" -> payloadCall(value as StarlarkCall)
          path.lastOrNull() == "extraJvmArguments" -> qodanaArguments(value)
          else -> value
        }
      }
    }
    if (files.any { file -> QODANA_VM_OPTIONS in renderStarlark(facts.getValue(file.product)) }) {
      definitions.put(QODANA_VM_OPTIONS, starlarkStrings(QODANA_COMMON_VM_OPTIONS))
    }
    // An inner value gets its name first, so an outer value holds the name.
    for (rule in SHARED_VALUE_RULES) {
      val uses = ArrayList<Pair<String, StarlarkValue>>()
      for (file in files) {
        transformStarlark(facts.getValue(file.product)) { path, value ->
          rule(path, value, file.family)?.let { uses.add(it to value) }
          value
        }
      }
      val shared = sharedValuesByName(uses, ::renderStarlark).filter { (name, value) -> rule !in FAMILY_RULES || isMajority(name, value, uses, files) }
      definitions.putAll(shared)
      facts = files.associateTo(LinkedHashMap()) { file ->
        file.product to transformStarlark(facts.getValue(file.product)) { path, value ->
          val name = rule(path, value, file.family)
          if (name != null && shared.get(name) == value) StarlarkExpression(name) else value
        }
      }
    }
    return facts
  }
}

/** Whether more than half of the products of the family of the constant [name] have [value]. */
private fun isMajority(name: String, value: StarlarkValue, uses: List<Pair<String, StarlarkValue>>, files: List<ProductFile>): Boolean {
  return uses.count { it.first == name && it.second == value } * 2 > files.count { name.endsWith("_" + it.family) }
}

private const val QODANA_VM_OPTIONS = "QODANA_VM_OPTIONS"

/** The `payload` call of [facts]: it states the jars on the core classpath in place of the jars that the module system loads. */
private fun payloadCall(facts: StarlarkCall): StarlarkValue {
  val packed = (facts.fields.get("packed_content_module_jars") as StarlarkList?)?.items.orEmpty()
  val loaded = (facts.fields.get("module_system_loaded") as StarlarkList?)?.items
  val fields = LinkedHashMap(facts.fields)
  if (packed.isNotEmpty() && loaded == packed.filter(loaded.orEmpty().toHashSet()::contains)) {
    fields.remove("module_system_loaded")
    val coreClassPath = packed - loaded.toHashSet()
    if (coreClassPath.isNotEmpty()) {
      fields.put("core_classpath", StarlarkList(coreClassPath))
    }
  }
  return StarlarkCall("payload", fields)
}

private fun qodanaArguments(value: StarlarkValue): StarlarkValue {
  val common = (starlarkStrings(QODANA_COMMON_VM_OPTIONS) as StarlarkList).items
  val items = (value as? StarlarkList)?.items ?: return value
  if (items.size < common.size || items.subList(0, common.size) != common) {
    return value
  }
  val own = items.subList(common.size, items.size)
  val reference = StarlarkExpression(QODANA_VM_OPTIONS)
  return if (own.isEmpty()) reference else StarlarkSum(reference, StarlarkList(own))
}

/** Gives the name of a value that products can share, or `null`. */
private typealias SharedValueRule = (path: List<String>, value: StarlarkValue, family: String) -> String?

private val MODEL_PATH = listOf("plan", "launch", "model")

private fun fieldRule(path: List<String>, name: String): SharedValueRule = { actual, _, family -> if (actual == path) "${name}_$family" else null }

/** A value that most products of a family have. The name ends with the family. */
private val FAMILY_RULES: List<SharedValueRule> = listOf(
  fieldRule(MODEL_PATH + "vmOptions", "VM_OPTIONS"),
  fieldRule(MODEL_PATH + "ideaProperties", "IDEA_PROPERTIES"),
  fieldRule(MODEL_PATH + "macBundle", "MAC_BUNDLE"),
  fieldRule(MODEL_PATH + "windowsInstaller", "WINDOWS_INSTALLER"),
  fieldRule(MODEL_PATH + "templateFiles", "TEMPLATE_FILES"),
  fieldRule(listOf("plan", "launch", "home_files"), "HOME_FILES"),
  fieldRule(listOf("platform_jar_order"), "PLATFORM_JAR_ORDER"),
  fieldRule(listOf("content", "aliases"), "ALIASES"),
  fieldRule(listOf("content", "module_sets"), "MODULE_SETS"),
  fieldRule(listOf("content", "content_modules"), "CONTENT_MODULES"),
  fieldRule(listOf("content", "content_module_jars"), "CONTENT_MODULE_JARS"),
  fieldRule(listOf("content", "content_module_loading"), "CONTENT_MODULE_LOADING"),
  fieldRule(listOf("content", "refused_content_modules"), "REFUSED_CONTENT_MODULES"),
  fieldRule(listOf("content", "scrambled_content_modules"), "SCRAMBLED_CONTENT_MODULES"),
  fieldRule(listOf("content", "descriptors"), "DESCRIPTORS"),
  fieldRule(listOf("content", "module_descriptors"), "MODULE_DESCRIPTORS"),
)

private val SHARED_VALUE_RULES: List<SharedValueRule> = listOf<SharedValueRule>(
  { path, _, _ -> if (path.size == 5 && path.subList(0, 3) == MODEL_PATH && path.last() == "os") "VM_OPTIONS_BY_OS" else null },
  { path, value, _ ->
    if (path.size == 5 && path.subList(0, 4) == MODEL_PATH + "customCommands") {
      val commands = (value as StarlarkDict).entries.getValue("commands") as StarlarkList
      "LAUNCH_COMMAND_" + constantName((commands.items.first() as StarlarkExpression).text.trim('"'))
    }
    else {
      null
    }
  },
  { path, _, _ -> if (path.size == 4 && path.subList(0, 3) == listOf("plan", "installer_zkm", "plugins")) "ZKM_PLUGIN_" + constantName(path.last()) else null },
  { path, _, _ -> if (path == MODEL_PATH + "frontendVmOptions") "EMBEDDED_FRONTEND_VM_OPTIONS" else null },
) + FAMILY_RULES

private fun constantName(name: String): String = name.replace(Regex("[^A-Za-z0-9]"), "_").uppercase()

private const val ALL_PLATFORMS = "all"

/**
 * One table that most products have in common, at [path] of the facts. [function] merges a table with a difference.
 *
 * An entry is in the common table when more than half of the products have it, and in the table of a family when more than half
 * of the family has it. So an edit of one product seldom moves an entry between the tables.
 */
private class LayeredTable(@JvmField val name: String, @JvmField val function: String, @JvmField val path: List<String>) {
  /** Adds the tables to [definitions] and returns the expression of each product. */
  fun extract(files: List<ProductFile>, definitions: MutableMap<String, StarlarkValue>): Map<String, StarlarkValue> {
    val entries = LinkedHashMap<String, Map<TableKey, StarlarkValue>>()
    for (file in files) {
      transformStarlark(file.facts) { actual, value ->
        if (actual == path) {
          entries.put(file.product, tableEntries(value))
        }
        value
      }
    }
    val common = majority(entries.values)
    if (common.isNotEmpty()) {
      definitions.put(name, table(base = null, emptyMap(), common))
    }
    val baseName = name.takeIf { common.isNotEmpty() }
    val families = TreeMap<String, Pair<String?, Map<TableKey, StarlarkValue>>>()
    for ((family, members) in files.groupBy { it.family }) {
      val own = majority(members.mapNotNull { entries.get(it.product) })
      if (own == common || own.isEmpty()) {
        families.put(family, baseName to common)
      }
      else {
        val familyName = "${name}_$family"
        definitions.put(familyName, table(baseName, common, own))
        families.put(family, familyName to own)
      }
    }
    return files.filter { it.product in entries }.associate { file ->
      val (familyName, familyEntries) = families.getValue(file.family)
      file.product to table(familyName, familyEntries, entries.getValue(file.product))
    }
  }

  private fun majority(tables: Collection<Map<TableKey, StarlarkValue>>): Map<TableKey, StarlarkValue> {
    if (tables.size < 2) {
      return emptyMap()
    }
    val counts = LinkedHashMap<Pair<TableKey, StarlarkValue>, Int>()
    for (table in tables) {
      for ((key, value) in table) {
        counts.merge(key to value, 1, Int::plus)
      }
    }
    return counts.filterValues { it * 2 > tables.size }.keys.associate { it }
  }

  /** The expression of [entries] over the table [base] with [baseEntries]. */
  private fun table(base: String?, baseEntries: Map<TableKey, StarlarkValue>, entries: Map<TableKey, StarlarkValue>): StarlarkValue {
    val added = entries.filter { baseEntries.get(it.key) != it.value }
    val removed = baseEntries.filter { it.key !in entries || entries.get(it.key) != it.value && !replacesOldValue }.keys
    if (added.isEmpty() && removed.isEmpty() && base != null) {
      return StarlarkExpression(base)
    }
    val add = if (hasPlatforms) {
      StarlarkDict(byPlatform(added.keys).mapValues { (_, keys) -> StarlarkList(keys.map(added::getValue)) })
    }
    else {
      StarlarkDict(added.entries.sortedBy { it.key.name }.associate { it.key.name to it.value })
    }
    if (base == null && !hasPlatforms) {
      return add
    }
    val remove = if (hasPlatforms) {
      StarlarkDict(byPlatform(removed).mapValues { (_, keys) -> starlarkStrings(keys.map { it.name }.distinct()) })
    }
    else {
      starlarkStrings(removed.map { it.name }.sorted())
    }
    return StarlarkCall(
      function = function,
      arguments = listOfNotNull(base?.let(::StarlarkExpression)),
      fields = buildMap {
        if (added.isNotEmpty()) put("add", add)
        if (removed.isNotEmpty()) put("remove", remove)
      },
    )
  }

  private val hasPlatforms: Boolean get() = function != "merged"

  /** `merged` puts the new value in place of the old one. The platform functions append it, so they need the removal. */
  private val replacesOldValue: Boolean get() = !hasPlatforms

  private fun byPlatform(keys: Collection<TableKey>): Map<String, List<TableKey>> {
    val groups = keys.groupBy { it.platform }
    return (listOf(ALL_PLATFORMS) + HOST_PLATFORMS).filter(groups::containsKey).associateWith(groups::getValue)
  }

  /** The entries of a table value. An item that each host platform has gets one entry with [ALL_PLATFORMS]. */
  private fun tableEntries(value: StarlarkValue): Map<TableKey, StarlarkValue> {
    val dict = (value as StarlarkDict).entries
    if (!hasPlatforms) {
      return dict.entries.associate { TableKey(ALL_PLATFORMS, it.key) to it.value }
    }
    val everywhere = HOST_PLATFORMS
      .map { platform -> (dict.get(platform) as StarlarkList?)?.items.orEmpty().toSet() }
      .reduce { left, right -> left intersect right }
    val result = LinkedHashMap<TableKey, StarlarkValue>()
    for ((platform, list) in dict) {
      for (item in (list as StarlarkList).items) {
        val key = TableKey(if (item in everywhere) ALL_PLATFORMS else platform, itemName(item as StarlarkCall))
        val old = result.put(key, item)
        check(old == null || old == item) { "Two entries of $name have the key $key: $old and $item" }
      }
    }
    return result
  }

  /** What the removal of an item names: the path of a file, and the repository of an archive. */
  private fun itemName(item: StarlarkCall): String {
    val argument = item.arguments.get(if (function == "platform_files") 1 else 0)
    return (argument as StarlarkExpression).text.removeSurrounding("\"")
  }
}

private data class TableKey(@JvmField val platform: String, @JvmField val name: String)

/**
 * The index of [files]: it loads `PRODUCT` of each product file, and gives the tables that the readers take by product key.
 * [communityProducts] are the community products of the ultimate half. [libraryProducts] are the products of the
 * file of the third-party libraries, see [renderLibraries].
 */
internal fun renderProductIndex(files: List<ProductFile>, communityProducts: Set<String>, libraryProducts: Set<String>, half: DistHalf): String = buildString {
  append(half.generatedByHeader)
  append("#\n")
  append("# The index of the product files. The file of a product is `<product>.bzl` in the `distPackage` that\n")
  append("# `build/dev-build.json` states. It holds every fact of the product, and this index has one line for it. Bazel fails\n")
  append("# when a requested product is absent.\n")
  append("\n")
  append("load(\"").append(half.spellRule(DIST_PRODUCT_RULE)).append("\", \"component_inputs\", \"product_libraries\", \"with_fields\")\n")
  if (libraryProducts.isNotEmpty()) {
    append("load(\"//${DIST_LIBRARIES_RELATIVE_PATH.replace("/", ":")}\", \"THIRD_PARTY_LIBRARIES\", \"THIRD_PARTY_LIBRARY_KEYS\")\n")
  }
  // buildifier orders the loads by the package and then by the file, and ignores the case.
  for (file in files.sortedWith(compareBy({ it.packagePath.lowercase() }, { it.fileName.lowercase() }))) {
    append("load(\"//").append(file.packagePath).append(':').append(file.fileName).append(".bzl\", ").append(file.product).append(" = \"PRODUCT\")\n")
  }
  append("\n")
  append("_PRODUCTS = {\n")
  for (file in files) {
    append("    \"").append(file.product).append("\": ").append(file.product).append(",\n")
  }
  append("}\n\n")
  if (!half.writesCommunityPackages) {
    append("# The community products: the keys that both registries state with one product class. The community half plans them, so\n")
    append("# the tables of this half have no row of them. A distribution of such a product composes the community platform set and\n")
    append("# the community bundled plugins, see `intellij_dist_declarations`.\n")
    append("DIST_COMMUNITY_PRODUCTS = ").append(renderStarlark(starlarkStrings(communityProducts))).append("\n\n")
  }
  if (libraryProducts.isNotEmpty()) {
    append("# The products with the third-party library table in the installer.\n")
    append("_LIBRARY_PRODUCTS = ").append(renderStarlark(starlarkStrings(libraryProducts.sorted()), column = "_LIBRARY_PRODUCTS = ".length)).append("\n\n")
  }
  append("# The package of each product: the package of its product file and of its Bazel targets.\n")
  append("DIST_PRODUCT_PACKAGES = {\n")
  for (file in files) {
    append("    \"").append(file.product).append("\": \"//").append(file.packagePath).append("\",\n")
  }
  append("}\n\n")
  append("# The facts that the distribution of each product reads.\n")
  append("DIST_PLANS = {\n")
  if (libraryProducts.isEmpty()) {
    append("    product: facts.plan\n")
  }
  else {
    append("    product: with_fields(\n")
    append("        facts.plan,\n")
    append("        third_party_libraries = product_libraries(THIRD_PARTY_LIBRARIES, product),\n")
    append("        third_party_library_keys = product_libraries(THIRD_PARTY_LIBRARY_KEYS, product),\n")
    append("    ) if product in _LIBRARY_PRODUCTS else facts.plan\n")
  }
  append("    for product, facts in _PRODUCTS.items()\n")
  append("}\n\n")
  append("# The platform `lib/` payload of each product: the packing targets, the module sets and the residual jars.\n")
  append("DIST_COMPONENT_INPUTS = {product: component_inputs(facts, _PRODUCTS) for product, facts in _PRODUCTS.items()}\n\n")
  append("# The content of each product with a descriptor of its own, see `dist_product_descriptors.bzl`.\n")
  append("DIST_PRODUCT_CONTENTS = {product: facts.content for product, facts in _PRODUCTS.items() if hasattr(facts, \"content\")}\n\n")
  append("# The case-safe name of each product whose name differs from its key. A generated file of a product uses this name, so two\n")
  append("# products never share one file on a case-insensitive disk.\n")
  append("DIST_CASE_SAFE_NAMES = {\n")
  append("    product: facts.case_safe_name\n")
  append("    for product, facts in _PRODUCTS.items()\n")
  append("    if hasattr(facts, \"case_safe_name\")\n")
  append("}\n\n")
  append("# The application info sources of each product. The product files action and the plugin descriptor actions read these\n")
  append("# files. So an edit of a version, a suffix, a release date or the EAP flag changes no generated file.\n")
  append("DIST_APPLICATION_INFOS = {product: facts.application_info for product, facts in _PRODUCTS.items()}\n\n")
  append("# The `lib/` jar order of the platform of each product with the runtime module repository component. The core plugin lists\n")
  append("# the jars of `first` in that order. Then it lists every other jar with a module, sorted by its smallest member module\n")
  append("# name. Then it lists the jars of `last` in that order.\n")
  append("DIST_PLATFORM_JAR_ORDERS = {\n")
  append("    product: facts.platform_jar_order\n")
  append("    for product, facts in _PRODUCTS.items()\n")
  append("    if hasattr(facts, \"platform_jar_order\")\n")
  append("}\n")
}

/** The file of the third-party libraries of [libraries], by product. A library of one more product changes one row. */
internal fun renderLibraries(libraries: Map<String, ProductLibraries>, half: DistHalf): String = buildString {
  append(half.generatedByHeader)
  append("#\n")
  append("# The third-party libraries of the installer products. A row without `only` and `without` is a library of every installer\n")
  append("# product. A row can occur twice, because the table of a product lists some libraries twice or in another order.\n")
  append("\n")
  append("load(\"").append(half.spellRule(DIST_PRODUCT_RULE)).append("\", \"library\")\n\n")
  append("# The files that declare the libraries. The product files action reads the versions from them.\n")
  appendLibraryRows("THIRD_PARTY_LIBRARIES", libraries.mapValues { it.value.declarations })
  append("\n")
  append("# The keys of `third-party-libraries.catalog.json`.\n")
  appendLibraryRows("THIRD_PARTY_LIBRARY_KEYS", libraries.mapValues { it.value.keys })
}

private fun StringBuilder.appendLibraryRows(name: String, keysByProduct: Map<String, List<String>>) {
  append(name).append(" = [\n")
  for ((key, products) in libraryRows(keysByProduct)) {
    append("    library(").append(quoteStarlarkString(key))
    val missing = keysByProduct.keys - products
    if (missing.isNotEmpty()) {
      val (field, names) = if (missing.size < products.size) "without" to missing else "only" to products
      append(", ").append(field).append(" = ").append(names.sorted().joinToString(", ", "[", "]", transform = ::quoteStarlarkString))
    }
    append("),\n")
  }
  append("]\n")
}

/**
 * One row per library with the products that have it. The keys of each product are exactly its rows in the order of the rows.
 *
 * The keys of a product are sorted by the part before ` | `. Two products can list the keys of one such name in another order,
 * and one product can list a key twice. The rows of this name then hold a key more than once.
 */
internal fun libraryRows(keysByProduct: Map<String, List<String>>): List<Pair<String, Set<String>>> {
  val listsByName = TreeMap<String, MutableMap<List<String>, MutableSet<String>>>()
  for ((product, keys) in keysByProduct) {
    for ((name, group) in keys.groupBy { it.substringBefore(" | ") }) {
      listsByName.computeIfAbsent(name) { TreeMap(compareBy { it.joinToString("\n") }) }.computeIfAbsent(group) { HashSet() }.add(product)
    }
  }
  val result = ArrayList<Pair<String, Set<String>>>()
  for (lists in listsByName.values) {
    val merged = lists.keys.reduce(::commonSupersequence)
    val owners = merged.map { HashSet<String>() }
    for ((list, products) in lists) {
      var next = 0
      for ((index, key) in merged.withIndex()) {
        if (next < list.size && list[next] == key) {
          owners[index].addAll(products)
          next++
        }
      }
    }
    merged.mapIndexedNotNullTo(result) { index, key -> if (owners[index].isEmpty()) null else key to owners[index] }
  }
  for ((product, keys) in keysByProduct) {
    check(result.filter { product in it.second }.map { it.first } == keys) { "The library rows do not give the libraries of '$product' in their order" }
  }
  return result
}

/** The shortest list that has [first] and [second] as subsequences. */
private fun commonSupersequence(first: List<String>, second: List<String>): List<String> {
  // `common[i][j]` is the length of the longest common subsequence of the tails from `i` and `j`.
  val common = Array(first.size + 1) { IntArray(second.size + 1) }
  for (i in first.indices.reversed()) {
    for (j in second.indices.reversed()) {
      common[i][j] = if (first[i] == second[j]) common[i + 1][j + 1] + 1 else maxOf(common[i + 1][j], common[i][j + 1])
    }
  }
  val result = ArrayList<String>()
  var i = 0
  var j = 0
  while (i < first.size && j < second.size) {
    when {
      first[i] == second[j] -> {
        result.add(first[i++])
        j++
      }
      common[i + 1][j] >= common[i][j + 1] -> result.add(first[i++])
      else -> result.add(second[j++])
    }
  }
  return result + first.drop(i) + second.drop(j)
}

/** The product files on disk that the run does not write: the `.bzl` files with a `PRODUCT` in the packages of the products. */
internal fun staleProductFiles(projectRoot: Path, packages: Collection<String>, written: Set<String>): List<String> {
  return packages.toSortedSet().filter { Files.isDirectory(projectRoot.resolve(it)) }.flatMap { packagePath ->
    Files.newDirectoryStream(projectRoot.resolve(packagePath), "*.bzl").use { stream -> stream.toList() }
      .filter { "$packagePath/${it.fileName}" !in written && Files.readString(it).contains("\nPRODUCT = ") }
      .map { "$packagePath/${it.fileName}" }
      .sorted()
  }
}
