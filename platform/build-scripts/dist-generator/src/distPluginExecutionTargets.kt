@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.dev.LayoutAssetMapping
import org.jetbrains.intellij.build.dev.devBuildPathIdentity
import org.jetbrains.intellij.build.dist.isNativeTreeAsset
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS
import java.util.TreeMap
import java.util.TreeSet

/**
 * Label configuration for one plugin component variant.
 * A null [targetPlatform] is a neutral component that serves every platform.
 * [packageLabel] is the package of the call. [chainClass] names a call that differs from the baseline call of the
 * plugin, or is empty for the baseline call. [name] is the target stem `<main module>[.<chain class>][_<platform>]`.
 */
internal class DistPluginExecutionConfiguration(
  @JvmField val key: DistPluginPlanKey,
  @JvmField val packageLabel: String,
  @JvmField val chainClass: String,
  @JvmField val name: String,
  @JvmField val componentName: String,
  @JvmField val targetPlatform: String?,
  @JvmField val descriptorLabel: String,
  @JvmField val descriptorVariant: String,
  @JvmField val stampClassModes: List<String> = emptyList(),
  @JvmField val embedContentModules: Boolean = true,
)

private data class DevPluginFileCopy(
  val destination: String,
  val target: String,
  val tree: Boolean,
  val mode: String?,
  val condition: String?,
)

private data class DevPluginSourceTree(
  val destination: String,
  val target: String,
  val prefix: String,
  val optional: Boolean,
  val mode: String?,
  val condition: String?,
)

private data class DevPluginArchiveTree(
  val destination: String,
  val json: String,
  val targets: List<String>,
  val condition: String?,
)

private class ArchiveTreeGroup(
  val items: ArrayList<JsonObject> = ArrayList(),
  val targets: ArrayList<String> = ArrayList(),
  var condition: String? = null,
)

/**
 * The rendered `dev_plugin` / `dev_plugin_platforms` specification of one variant (neutral or one platform).
 */
internal class DistPluginExecutionVariant(
  @JvmField val platform: String?,
  @JvmField val stem: String,
  @JvmField val componentLabel: String,
  @JvmField val neutralArgs: List<Pair<String, String>>,
  @JvmField val descriptor: String,
  @JvmField val filesExpr: String,
  @JvmField val fileModesExpr: String,
  @JvmField val treeFilesExpr: String,
  @JvmField val sourceTreesExpr: String,
  @JvmField val archiveTreesExpr: String,
  @JvmField val extraFileTargetsExpr: String,
  @JvmField val executablesExpr: String,
  @JvmField val nativeTreePathsExpr: String,
)

private const val PLATFORM_TOKEN = "{platform}"

internal fun renderDistPluginExecutionTargets(
  owner: DistBuildSections,
  entry: DistPluginPlanEntry,
  record: DistPluginPlanRecord,
  configuration: DistPluginExecutionConfiguration,
  callRepositories: Set<String> = emptySet(),
): DistPluginExecutionVariant {
  val key = configuration.key
  require(key.product == entry.product && key.plugin == entry.mainModule && entry.records.get(key.variant) === record) {
    "The execution configuration has a stale entry or record"
  }
  require(owner.pluginPlanRecord(key) === record) { "The execution record does not belong to this owner and entry" }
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

  val plan = record.plan
  val selected = plan.selectedPlan()
  val raw = plan.requiredRawInputs.associateBy { it.id }
  val requiredLibraries = plan.requiredLibraries.toHashSet()
  val operationsByOutput = plan.projection.operations.associateBy { it.output }
  val testModules = plan.catalogue.testModules

  val communityPass = owner.index.planPackageIsCommunity
  val resolvedCallRepos = callRepositories.mapTo(HashSet()) { if (platform == null) it else it.replace(PLATFORM_TOKEN, platform) }
  val label: (String) -> String = { if (inCommunity) communityCallLabel(it, communityPass, resolvedCallRepos) else it }

  val descriptorLabel = configuration.descriptorLabel
  checkExecutionLabel(descriptorLabel)
  val descriptorInput = requireNotNull(raw.values.singleOrNull { it.label == descriptorLabel }) {
    "The descriptor target must be one owned generated file: $descriptorLabel"
  }

  val canonical = owner.verdicts.contentModuleJarLabels
  val reusedModules = ArrayList<String>()
  val contentModuleJarLabels = ArrayList<String>()
  val moduleJarPaths = LinkedHashMap<String, String>()
  val nativeTreePaths = LinkedHashMap<String, String>()

  val jars = LinkedHashMap<String, List<String>>()
  val moduleTokens = LinkedHashSet<String>()
  val libraryTokens = LinkedHashSet<String>()
  val jarPatches = LinkedHashMap<String, String>()
  val jarFiles = LinkedHashMap<String, String>()
  val jarKeepManifest = ArrayList<String>()
  val jarResourceTargets = LinkedHashSet<String>()

  val fileCopies = ArrayList<DevPluginFileCopy>()
  val sourceTrees = ArrayList<DevPluginSourceTree>()
  val archiveTrees = ArrayList<DevPluginArchiveTree>()

  for (planned in selected.assets) {
    val asset = planned.asset
    val artifact = planned.artifact
    if (artifact != null) {
      val binding = requireNotNull(canonical.get(artifact.module)) { "The reused module has no content_module_jar target: ${artifact.module}" }
      if (isNativeTreeAsset(asset)) {
        nativeTreePaths.put(artifact.module, asset.destination)
      }
      else {
        reusedModules.add(artifact.module)
        contentModuleJarLabels.add(binding.label)
        if (asset.destination != "lib/modules/${artifact.module}.jar") {
          moduleJarPaths.put(artifact.module, asset.destination)
        }
      }
      continue
    }

    val recipe = asset.recipe
    if (recipe != null) {
      val tokens = ArrayList<String>()
      val patchesForJar = ArrayList<Pair<String, String>>()
      var patchedModule: String? = null
      val filesForJar = ArrayList<JsonObject>()
      for ((position, source) in recipe.sources.withIndex()) {
        when (source.kind) {
          "module" -> {
            tokens.add(source.input)
            moduleTokens.add(source.input)
          }
          "library", "archive" -> {
            val tok = label(source.input)
            tokens.add(tok)
            libraryTokens.add(tok)
          }
          "file" -> {
            require(source.options == listOf("patch")) { "Unsupported jar file source options: ${source.options}" }
            if (source.input == descriptorInput.id && source.entry == PLUGIN_XML_RELATIVE_PATH) {
              // Handled by dev_plugin's descriptor attribute.
            }
            else {
              val rawIn = requireNotNull(raw.get(source.input)) { "Missing jar patch input: ${source.input}" }
              val targetLbl = label(rawIn.label)
              patchesForJar.add(source.entry to targetLbl)
              jarResourceTargets.add(targetLbl)
              if (patchedModule == null) {
                patchedModule = recipe.sources.drop(position + 1).firstOrNull { it.kind == "module" }?.input
                  ?: error("Jar patch '${source.entry}' in '${asset.destination}' has no following module source")
              }
            }
          }
          "prepared" -> {
            val op = requireNotNull(operationsByOutput.get(source.input)) { "Missing prepared operation '${source.input}' for '${asset.destination}'" }
            val la = requireNotNull(op.layoutAssets) { "Unsupported prepared operation kind '${op.kind}'" }
            require(la.format == "entries") { "Expected entries layout-assets for jar '${asset.destination}', got '${la.format}'" }
            for (laAsset in la.assets) {
              require(laAsset.transform == null && laAsset.sources.size == 1) { "Unsupported jar entries layout asset in '${asset.destination}'" }
              val ref = op.inputs.get(laAsset.sources.single())
              val rawIn = requireNotNull(raw.get(ref.artifact)) { "Missing jar entry input '${ref.artifact}'" }
              val targetLbl = label(rawIn.label)
              jarResourceTargets.add(targetLbl)
              filesForJar.add(JsonObject(buildMap {
                put("entry", JsonPrimitive(laAsset.destination))
                put("target", JsonPrimitive(targetLbl))
                if (ref.path.isNotEmpty()) put("path", JsonPrimitive(ref.path))
                if (!rawIn.sourceTreePrefix.isNullOrEmpty()) put("prefix", JsonPrimitive(rawIn.sourceTreePrefix))
              }))
            }
          }
          else -> error("Unsupported jar source kind '${source.kind}' in '${asset.destination}'")
        }
      }
      if (patchesForJar.isNotEmpty()) {
        jarPatches.put(
          asset.destination,
          JsonObject(mapOf(
            "module" to JsonPrimitive(requireNotNull(patchedModule)),
            "patches" to JsonArray(patchesForJar.map { (entryPath, targetLbl) ->
              JsonObject(mapOf("entry" to JsonPrimitive(entryPath), "target" to JsonPrimitive(targetLbl)))
            }),
          )).toString(),
        )
      }
      if (filesForJar.isNotEmpty()) {
        jarFiles.put(asset.destination, JsonArray(filesForJar).toString())
      }
      if (recipe.writer.manifest == "keep") {
        jarKeepManifest.add(asset.destination)
      }
      jars.put(asset.destination, tokens)
      continue
    }

    // Non-jar asset: file or tree.
    require(asset.symlinkTarget == null && asset.kind in setOf("file", "tree")) {
      "Unsupported asset kind '${asset.kind}' at '${asset.destination}' in '${entry.mainModule}'"
    }
    val inputId = asset.inputs.single()
    val op = operationsByOutput.get(inputId)
    if (op != null) {
      val la = requireNotNull(op.layoutAssets) { "Unsupported operation kind '${op.kind}' in '${entry.mainModule}'" }
      require(la.format == "tree") { "Expected tree layout-assets for '${asset.destination}', got '${la.format}'" }
      // No file can lie below a tree artifact, so a directory that also holds other files gets one tree per child path.
      val treePrefix = if (asset.destination.isEmpty()) "" else "${asset.destination}/"
      val splitArchiveByChild = la.assets.any { it.transform == null } ||
                                selected.assets.any { it.asset !== asset && it.asset.destination.startsWith(treePrefix) }
      val archiveGroups = LinkedHashMap<String, ArchiveTreeGroup>()
      for (laAsset in la.assets) {
        val ref = op.inputs.get(laAsset.sources.single())
        val tr = laAsset.transform
        val fullDest = when {
          asset.destination.isEmpty() -> laAsset.destination
          laAsset.destination.isEmpty() -> asset.destination
          else -> "${asset.destination}/${laAsset.destination}"
        }
        if (tr == null) {
          val rawIn = requireNotNull(raw.get(ref.artifact)) { "Missing layout-assets input '${ref.artifact}'" }
          val mode = if ((laAsset.mode and 0b001_001_001) != 0) "0755" else null
          val cond = rawIn.condition?.let(label)
          val targetLbl = label(rawIn.label)
          if (rawIn.sourceTreePrefix != null) {
            sourceTrees.add(DevPluginSourceTree(
              destination = fullDest,
              target = targetLbl,
              prefix = rawIn.sourceTreePrefix,
              optional = rawIn.optionalSourceTree,
              mode = mode,
              condition = cond,
            ))
          }
          else {
            fileCopies.add(DevPluginFileCopy(
              destination = fullDest,
              target = targetLbl,
              tree = rawIn.kind == "directory",
              mode = mode,
              condition = cond,
            ))
          }
        }
        else {
          require(tr.kind == "archive-tree") { "Unsupported transform kind '${tr.kind}'" }
          val groupDest = if (splitArchiveByChild) fullDest else asset.destination
          val group = archiveGroups.computeIfAbsent(groupDest) { ArchiveTreeGroup() }
          val targetLbl: String
          val cond: String?
          if (ref.artifact in requiredLibraries) {
            targetLbl = label(ref.artifact)
            libraryTokens.add(targetLbl)
            cond = null
          }
          else {
            val rawIn = requireNotNull(raw.get(ref.artifact)) { "Missing archive-tree input '${ref.artifact}'" }
            targetLbl = label(rawIn.label)
            group.targets.add(targetLbl)
            cond = rawIn.condition?.let(label)
          }
          if (cond != null) {
            require(group.condition == null || group.condition == cond) { "Mixed conditions in archive-tree '$groupDest'" }
            group.condition = cond
          }
          val itemDest = if (splitArchiveByChild) "" else laAsset.destination
          group.items.add(JsonObject(buildMap {
            put("target", JsonPrimitive(targetLbl))
            if (itemDest.isNotEmpty()) put("destination", JsonPrimitive(itemDest))
            if (laAsset.mode != 0) put("mode", JsonPrimitive(laAsset.mode))
            if (tr.stripComponents != 0) put("stripComponents", JsonPrimitive(tr.stripComponents))
            if (tr.includes.isNotEmpty()) put("includes", JsonArray(tr.includes.map(::JsonPrimitive)))
            if (tr.executables.isNotEmpty()) put("executables", JsonArray(tr.executables.map(::JsonPrimitive)))
            if (tr.mappings.isNotEmpty()) {
              put("mappings", JsonArray(tr.mappings.map { m: LayoutAssetMapping ->
                JsonObject(buildMap {
                  if (m.pattern != "**" && m.pattern.isNotEmpty()) put("pattern", JsonPrimitive(m.pattern))
                  if (m.stripComponents != 0) put("stripComponents", JsonPrimitive(m.stripComponents))
                  if (m.destination.isNotEmpty()) put("destination", JsonPrimitive(m.destination))
                })
              }))
            }
          }))
        }
      }
      for ((groupDest, group) in archiveGroups) {
        val json = JsonObject(buildMap {
          if (groupDest.isNotEmpty()) put("destination", JsonPrimitive(groupDest))
          put("items", JsonArray(group.items))
        }).toString()
        archiveTrees.add(DevPluginArchiveTree(
          destination = groupDest,
          json = json,
          targets = group.targets,
          condition = group.condition,
        ))
      }
      continue
    }

    // Direct raw file or directory/source-tree copy.
    val rawIn = requireNotNull(raw.get(inputId)) { "Missing raw input '$inputId' for '${asset.destination}'" }
    val targetLbl = label(rawIn.label)
    val cond = rawIn.condition?.let(label)
    if (asset.kind == "file") {
      val mode = if ((asset.mode and 0b001_001_001) != 0) "0755" else null
      fileCopies.add(DevPluginFileCopy(destination = asset.destination, target = targetLbl, tree = false, mode = mode, condition = cond))
    }
    else if (rawIn.sourceTreePrefix != null) {
      sourceTrees.add(DevPluginSourceTree(
        destination = asset.destination,
        target = targetLbl,
        prefix = rawIn.sourceTreePrefix,
        optional = rawIn.optionalSourceTree,
        mode = null,
        condition = cond,
      ))
    }
    else {
      fileCopies.add(DevPluginFileCopy(destination = asset.destination, target = targetLbl, tree = true, mode = null, condition = cond))
    }
  }

  // If a reused content module is also merged into another jar (e.g. gateway-standalone/gateway.core.jar), state its
  // destination explicitly in module_jar_paths so dev_plugin places both jars.
  for (module in reusedModules) {
    if (module in moduleTokens && module !in moduleJarPaths) {
      moduleJarPaths.put(module, "lib/modules/$module.jar")
    }
  }

  // Sort reused content_module_jars by recorded label for deterministic cross-half ordering.
  val sortedReusedPairs = reusedModules.zip(contentModuleJarLabels).sortedBy { (_, lbl) -> owner.index.recordedLabel(lbl) }
  val sortedReusedModules = sortedReusedPairs.map { it.first }
  val sortedContentModuleJarLabels = sortedReusedPairs.map { label(it.second) }

  fun reusedDest(module: String): String = moduleJarPaths.get(module) ?: "lib/modules/$module.jar"
  val planDestinations = plan.projection.assets.filter { it.classPath }.map { it.destination }
  val planOrder = orderedClasspath(originalDirectoryName, planDestinations)
  val defaultOrder = orderedClasspath(originalDirectoryName, jars.keys.toList() + sortedReusedModules.map(::reusedDest))
  val classpathJars = if (planOrder == defaultOrder) emptyList() else planDestinations

  val modulesMap = LinkedHashMap<String, String>()
  val testModuleJarsMap = LinkedHashMap<String, String>()
  for (module in moduleTokens) {
    if (module in testModules) {
      val testJar = requireNotNull(testModuleJarTarget(module = module, targets = owner.index.targets)) {
        "Test-only module '$module' of '${entry.mainModule}' has no test jar"
      }
      testModuleJarsMap.put(label(testJar), module)
    }
    else {
      val modLabel = requireNotNull(owner.index.dependencyLabel(module = module, dependentIsCommunity = inCommunity)) {
        "Module '$module' of '${entry.mainModule}' has no Bazel target"
      }
      modulesMap.put(modLabel, module)
    }
  }

  val executables = TreeSet<String>(pluginExecutables(entry.layout(key.variant), distribution, selected.assets.map { it.asset })).toList()

  // Build expressions for files, file_modes, tree_files, source_trees, archive_trees, extra_file_targets.
  val allConditions = buildSet {
    fileCopies.mapNotNullTo(this) { it.condition }
    sourceTrees.mapNotNullTo(this) { it.condition }
    archiveTrees.mapNotNullTo(this) { it.condition }
  }
  require(allConditions.size <= 1) { "Multiple distinct conditions in '${entry.mainModule}' are not supported: $allConditions" }
  val singleCondition = allConditions.singleOrNull()

  fun renderCondDict(entries: List<Pair<String, Pair<String, String?>>>): String {
    val uncond = entries.filter { it.second.second == null }.map { it.first to it.second.first }
    val cond = entries.filter { it.second.second != null }.map { it.first to it.second.first }
    if (cond.isEmpty()) {
      return executionDictionary(uncond)
    }
    val condLbl = requireNotNull(singleCondition)
    val allRows = (uncond + cond).sortedBy { it.first }
    return buildString {
      append("select({\n")
      append("        ").append(executionQuote(condLbl)).append(": ").append(executionDictionary(allRows, indent = 8)).append(",\n")
      append("        \"//conditions:default\": ").append(executionDictionary(uncond, indent = 8)).append(",\n")
      append("    })")
    }
  }

  fun renderCondList(entries: List<Pair<String, String?>>): String {
    val uncond = entries.filter { it.second == null }.map { it.first }
    val cond = entries.filter { it.second != null }.map { it.first }
    if (cond.isEmpty()) {
      return executionStrings(uncond)
    }
    val condLbl = requireNotNull(singleCondition)
    val selectPart = buildString {
      append("select({\n")
      append("        ").append(executionQuote(condLbl)).append(": ").append(executionStrings(cond, indent = 8)).append(",\n")
      append("        \"//conditions:default\": [],\n")
      append("    })")
    }
    return if (uncond.isEmpty()) selectPart else "${executionStrings(uncond)} + $selectPart"
  }

  val filesExpr = renderCondDict(
    fileCopies.sortedBy { it.destination }.map { it.destination to (executionQuote(it.target) to it.condition) },
  )
  val fileModesExpr = renderCondDict(
    fileCopies.filter { it.mode != null }.sortedBy { it.destination }.map { it.destination to (executionQuote(it.mode!!) to it.condition) },
  )
  val treeFilesExpr = renderCondList(
    fileCopies.filter { it.tree }.sortedBy { it.destination }.map { it.destination to it.condition },
  )
  val sourceTreesExpr = renderCondList(
    sourceTrees.map { st ->
      val json = JsonObject(buildMap {
        if (st.destination.isNotEmpty()) put("destination", JsonPrimitive(st.destination))
        put("target", JsonPrimitive(st.target))
        if (st.prefix.isNotEmpty()) put("prefix", JsonPrimitive(st.prefix))
        if (st.optional) put("optional", JsonPrimitive(true))
        if (st.mode != null) put("mode", JsonPrimitive(st.mode))
      }).toString()
      json to st.condition
    },
  )
  val archiveTreesExpr = renderCondList(
    archiveTrees.map { it.json to it.condition },
  )

  val uncondTargets = TreeSet<String>()
  val condTargets = TreeSet<String>()
  for (fc in fileCopies) {
    (if (fc.condition == null) uncondTargets else condTargets).add(fc.target)
  }
  for (st in sourceTrees) {
    (if (st.condition == null) uncondTargets else condTargets).add(st.target)
  }
  for (at in archiveTrees) {
    for (t in at.targets) {
      (if (at.condition == null) uncondTargets else condTargets).add(t)
    }
  }
  condTargets.removeAll(uncondTargets)
  val extraFileTargetsExpr = renderCondDict(
    uncondTargets.map { it to (executionQuote(it) to null) } + condTargets.map { it to (executionQuote(it) to singleCondition) },
  )

  val jarsExpr = executionDictionary(jars.map { (dest, toks) -> dest to executionStrings(toks, indent = 8) })

  val neutralArgs = buildList {
    add("classpath_jars" to executionStrings(classpathJars))
    add("content_module_jars" to executionStrings(sortedContentModuleJarLabels))
    if (!configuration.embedContentModules) {
      add("embed_content_modules" to "False")
    }
    add("jar_files" to executionDictionary(jarFiles.toSortedMap().map { (k, v) -> k to executionQuote(v) }))
    add("jar_keep_manifest" to executionStrings(jarKeepManifest.sorted()))
    add("jar_patches" to executionDictionary(jarPatches.toSortedMap().map { (k, v) -> k to executionQuote(v) }))
    add("jar_resource_targets" to executionStrings(jarResourceTargets.sorted()))
    add("jars" to jarsExpr)
    add("libraries" to executionStrings(libraryTokens.sorted()))
    add("main_module" to executionQuote(entry.mainModule))
    add("module_jar_paths" to executionDictionary(moduleJarPaths.toSortedMap().map { (k, v) -> k to executionQuote(v) }))
    add("modules" to executionDictionary(modulesMap.toSortedMap().map { (k, v) -> k to executionQuote(v) }))
    add("plugin_directory" to executionQuote("plugins/$originalDirectoryName"))
    add("stamp_class_modes" to executionStrings(configuration.stampClassModes))
    add("test_module_jars" to executionDictionary(testModuleJarsMap.toSortedMap().map { (k, v) -> k to executionQuote(v) }))
  }

  val stem = distChainStem(entry.mainModule, configuration.chainClass, platform = null)
  val componentTargetName = "${configuration.name}_component"
  return DistPluginExecutionVariant(
    platform = platform,
    stem = stem,
    componentLabel = "${configuration.packageLabel}:$componentTargetName",
    neutralArgs = neutralArgs,
    descriptor = label(descriptorLabel),
    filesExpr = filesExpr,
    fileModesExpr = fileModesExpr,
    treeFilesExpr = treeFilesExpr,
    sourceTreesExpr = sourceTreesExpr,
    archiveTreesExpr = archiveTreesExpr,
    extraFileTargetsExpr = extraFileTargetsExpr,
    executablesExpr = executionStrings(executables),
    nativeTreePathsExpr = executionDictionary(nativeTreePaths.toSortedMap().map { (k, v) -> k to executionQuote(v) }),
  )
}

/**
 * Renders `dev_plugin` (for neutral or single-platform variants) or `dev_plugin_platforms` (for multi-platform
 * variants that share neutral jar/module/library inputs).
 */
internal fun renderDistPluginExecutionCalls(mainModule: String, variants: List<DistPluginExecutionVariant>): String {
  require(variants.isNotEmpty()) { "Plugin '$mainModule' has no execution variant" }
  if (variants.size == 1 && variants.single().platform == null) {
    val v = variants.single()
    val args = v.neutralArgs + listOf(
      "name" to executionQuote("${v.stem}_component"),
      "descriptor" to executionQuote(v.descriptor),
      "archive_trees" to v.archiveTreesExpr,
      "executables" to v.executablesExpr,
      "extra_file_targets" to v.extraFileTargetsExpr,
      "file_modes" to v.fileModesExpr,
      "files" to v.filesExpr,
      "native_tree_paths" to v.nativeTreePathsExpr,
      "source_trees" to v.sourceTreesExpr,
      "tree_files" to v.treeFilesExpr,
    )
    return buildString { executionCall("dev_plugin", args) }.removePrefix("\n")
  }

  for (v in variants) {
    requireNotNull(v.platform) { "Plugin '$mainModule' mixes neutral and platform variants" }
  }

  // Check if all platform variants share neutralArgs and descriptor (modulo {platform}).
  val maskedDescriptors = variants.map { v -> v.descriptor.replace(requireNotNull(v.platform), PLATFORM_TOKEN) }
  val canShare = variants.size > 1 &&
                 variants.map { it.neutralArgs }.distinct().size == 1 &&
                 maskedDescriptors.distinct().size == 1

  if (canShare) {
    val first = variants.first()
    val platforms = variants.map { requireNotNull(it.platform) }
    val sharedDescriptor = maskedDescriptors.first()

    fun addSharedOrPlatform(
      args: MutableList<Pair<String, String>>,
      sharedName: String,
      platformName: String,
      emptyValue: String,
      getter: (DistPluginExecutionVariant) -> String,
    ) {
      val byPlatform = variants.associate { requireNotNull(it.platform) to getter(it) }
      val distinct = byPlatform.values.distinct()
      if (distinct.size == 1) {
        args.add(sharedName to distinct.single())
      }
      else {
        val nonEmpty = platforms.sorted().mapNotNull { p ->
          byPlatform.getValue(p).takeIf { it != emptyValue }?.let { p to indentBlock(it, 4) }
        }
        args.add(platformName to executionDictionary(nonEmpty))
      }
    }

    val args = ArrayList<Pair<String, String>>()
    args.add("name" to executionQuote(first.stem))
    args.add("platforms" to executionStrings(platforms))
    args.add("descriptor" to executionQuote(sharedDescriptor))
    args.addAll(first.neutralArgs)
    addSharedOrPlatform(args, "archive_trees", "platform_archive_trees", "[]") { it.archiveTreesExpr }
    addSharedOrPlatform(args, "executables", "platform_executables", "[]") { it.executablesExpr }
    addSharedOrPlatform(args, "extra_file_targets", "platform_extra_file_targets", "{}") { it.extraFileTargetsExpr }
    addSharedOrPlatform(args, "file_modes", "platform_file_modes", "{}") { it.fileModesExpr }
    addSharedOrPlatform(args, "files", "platform_files", "{}") { it.filesExpr }
    addSharedOrPlatform(args, "native_tree_paths", "platform_native_tree_paths", "{}") { it.nativeTreePathsExpr }
    addSharedOrPlatform(args, "source_trees", "platform_source_trees", "[]") { it.sourceTreesExpr }
    addSharedOrPlatform(args, "tree_files", "platform_tree_files", "[]") { it.treeFilesExpr }
    return buildString { executionCall("dev_plugin_platforms", args) }.removePrefix("\n")
  }

  // Variants differ in neutral jars/modules/libraries: emit one `dev_plugin` per platform.
  return buildString {
    for (v in variants) {
      val platform = requireNotNull(v.platform)
      val args = v.neutralArgs + listOf(
        "name" to executionQuote("${v.stem}_${platform}_component"),
        "descriptor" to executionQuote(v.descriptor),
        "target_platform" to executionQuote(platform),
        "archive_trees" to v.archiveTreesExpr,
        "executables" to v.executablesExpr,
        "extra_file_targets" to v.extraFileTargetsExpr,
        "file_modes" to v.fileModesExpr,
        "files" to v.filesExpr,
        "native_tree_paths" to v.nativeTreePathsExpr,
        "source_trees" to v.sourceTreesExpr,
        "tree_files" to v.treeFilesExpr,
      )
      executionCall("dev_plugin", args)
    }
  }.removePrefix("\n")
}

private fun indentBlock(text: String, spaces: Int): String {
  if ('\n' !in text) return text
  val pad = " ".repeat(spaces)
  val lines = text.split('\n')
  return buildString {
    append(lines.first())
    for (line in lines.drop(1)) {
      append('\n').append(pad).append(line)
    }
  }
}

internal fun isCommunityCallLabel(label: String, communityPass: Boolean = false, callRepositories: Set<String> = emptySet()): Boolean {
  return label.startsWith(COMMUNITY_REPOSITORY_PREFIX) || label.startsWith("@lib//") || communityPass && label.startsWith("//") ||
         labelRepository(label)?.let { it in callRepositories } == true
}

internal fun labelRepository(label: String): String? {
  if (!label.startsWith("@")) return null
  return label.substring(1).substringBefore("//", missingDelimiterValue = "").ifEmpty { null }
}

private fun communityCallLabel(label: String, communityPass: Boolean, callRepositories: Set<String>): String {
  require(communityPass || isCommunityCallLabel(label, callRepositories = callRepositories)) { "A community call cannot name '$label'" }
  return if (label.startsWith(COMMUNITY_REPOSITORY_PREFIX)) "//" + label.removePrefix(COMMUNITY_REPOSITORY_PREFIX) else label
}

internal fun distChainStem(mainModule: String, chainClass: String, platform: String?): String {
  val classSuffix = if (chainClass.isEmpty()) "" else ".$chainClass"
  return "$mainModule$classSuffix${if (platform == null) "" else "_$platform"}"
}

/**
 * Extracts multi-line argument values shared by two or more `dev_plugin` / `dev_plugin_platforms` calls into private
 * constants before the first call.
 */
internal fun shareComplexPluginArguments(calls: String): String {
  val lines = calls.split('\n')
  class Argument(val name: String, val value: String, val first: Int, val last: Int)

  val parsedCalls = ArrayList<List<Argument>>()
  var index = 0
  while (index < lines.size) {
    if (lines.get(index) !in setOf("dev_plugin(", "dev_plugin_platforms(")) {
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
      val first = index
      index++
      while (index < lines.size && lines.get(index) != ")" && !Regex("^ {4}[a-z_]+ = ").containsMatchIn(lines.get(index))) {
        index++
      }
      val last = index - 1
      val value = (listOf(head) + lines.subList(first + 1, last + 1).map { it.removePrefix("    ") }).joinToString("\n").removeSuffix(",")
      arguments.add(Argument(name, value, first, last))
    }
    parsedCalls.add(arguments)
    index++
  }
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

private fun checkExecutionName(value: String) {
  require(
    value.isNotBlank() && value !in setOf(".", "..") && !value.endsWith('.') &&
          value.all { it.isLetterOrDigit() || it in "._-" } &&
          !Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?").matches(value)) { "Unsafe execution name: '$value'" }
}

private fun checkExecutionPathComponent(value: String) {
  require(value.isNotEmpty() && value !in setOf(".", "..") && value.none { it in "/\\:\u0000\r\n" }) {
    "Unsafe execution path component: '$value'"
  }
}

private fun checkExecutionLabel(value: String) {
  require(
    value.isNotBlank() && value.trim() == value && value.none { it in "\u0000\r\n" } &&
          (value.startsWith("//") || value.startsWith("@")) && ":" in value) { "Invalid execution label: '$value'" }
}

private fun StringBuilder.executionCall(rule: String, arguments: List<Pair<String, String>>) {
  append("\n").append(rule).append("(\n")
  val sorted = arguments.filter { (_, value) -> value != "\"\"" && value != "[]" && value != "{}" }
    .sortedWith(compareBy({ it.first != "name" }, { it.first }))
  for ((name, value) in sorted) {
    append("    ").append(name).append(" = ").append(value).append(",\n")
  }
  append(")\n")
}

private fun executionQuote(value: String): String = quoteStarlarkString(value)

private fun executionStrings(values: List<String>, indent: Int = 4): String {
  if (values.isEmpty()) return "[]"
  if (values.size == 1) return "[${executionQuote(values.single())}]"
  val pad = " ".repeat(indent)
  return buildString {
    append("[\n")
    for (value in values) {
      append(pad).append("    ").append(executionQuote(value)).append(",\n")
    }
    append(pad).append("]")
  }
}

private fun executionDictionary(entries: List<Pair<String, String>>, indent: Int = 4): String {
  if (entries.isEmpty()) return "{}"
  if (entries.size == 1 && '\n' !in entries.single().second) {
    return "{${executionQuote(entries.single().first)}: ${entries.single().second}}"
  }
  val pad = " ".repeat(indent)
  return buildString {
    append("{\n")
    for ((key, value) in entries) {
      append(pad).append("    ").append(executionQuote(key)).append(": ").append(value).append(",\n")
    }
    append(pad).append("}")
  }
}
