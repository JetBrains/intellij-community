// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifact
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicArtifactCatalogue
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicLibrary
import com.intellij.platform.buildScripts.pluginModelTool.PluginSymbolicVariant
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.dev.DevPluginPreparationRecipe
import org.jetbrains.intellij.build.dist.CanonicalJarRecipe
import org.jetbrains.intellij.build.dist.JarSourceRecipe
import org.jetbrains.intellij.build.dist.PluginPackingAsset
import org.jetbrains.intellij.build.dist.PluginPackingProjection
import org.jetbrains.intellij.build.dist.ReusableJarArtifact
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.intellij.build.productLayout.model.error.FileChangeType
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The plan files of a plugin two products plan, over synthetic neutral and platform records, and the plan home of an
 * ultimate plugin, of a community plugin, and of a community plugin whose plan names another repository.
 */
class DistPluginPlanFilesTest {
  @TempDir
  lateinit var dir: Path

  /** The ultimate plugin of the synthetic index, in `//plugins/x`. */
  private val plugin = "intellij.x"

  /** The community plugin of the synthetic index, in `@community//plugins/c`. */
  private val communityPlugin = "intellij.c"

  private val planDirectory = "plugins/x"
  private val planPackage = "//plugins/x"

  /** The two platforms of a platform record pair, in `HOST_PLATFORMS` order. */
  private val platforms = listOf("darwin_aarch64", "linux_x64")

  private lateinit var index: DistBazelIndex

  @BeforeEach
  fun createIndex() {
    index = syntheticIndex(
      dir,
      plugin to "//plugins/x:x.jar",
      communityPlugin to "@community//plugins/c:c.jar",
      "intellij.noBuildFile" to "//plugins/no-build-file:no-build-file.jar",
    )
    for (packagePath in listOf("plugins/x", "community/plugins/c")) {
      Files.writeString(Files.createDirectories(dir.resolve(packagePath)).resolve("BUILD.bazel"), "")
    }
  }

  /** A complete neutral record of one jar over the main module. Two records with one [destination] have one text. */
  private fun record(destination: String, plugin: String = this.plugin, library: String? = null): DistPluginPlanRecord {
    return record(listOf(destination), variant = "", plugin = plugin, library = library)
  }

  /**
   * A complete record of [variant] with one jar per destination over the main module. Two records of one variant with
   * one destination list have one text. Two variants with one destination list fold, and two with a different number
   * of destinations differ in shape. A non-null [library] is a library source of every jar, so the plan text names it.
   */
  private fun record(destinations: List<String>, variant: String, plugin: String = this.plugin, library: String? = null): DistPluginPlanRecord {
    val sources = listOfNotNull(
      JarSourceRecipe(input = plugin, kind = "module", filter = "module-v1"),
      library?.let { JarSourceRecipe(input = it, kind = "library", filter = "library-v1") },
    )
    val recipe = CanonicalJarRecipe(sources = sources)
    val inputs = listOfNotNull(plugin, library)
    val assets = destinations.map { PluginPackingAsset(destination = it, inputs = inputs, recipe = recipe) }
    val plan = object : DistPluginBuildPlan {
      override val projection = PluginPackingProjection(plugin = plugin, variant = variant, assets = assets)
      override val catalogue = PluginSymbolicArtifactCatalogue(
        artifacts = listOf(PluginSymbolicArtifact(id = plugin, kind = "directory", fileName = plugin)),
        moduleRoots = mapOf(plugin to listOf(plugin)),
        libraries = listOfNotNull(library?.let { PluginSymbolicLibrary(libraryName = "lib", files = listOf("lib.jar"), id = it) }),
      )
      override val requiredRawInputs = listOf(DistPluginRawInput(id = plugin, label = "//plugins/x:x", kind = "directory", fileName = plugin))
      override val requiredLibraries = listOfNotNull(library)
      override val reusableArtifacts = emptyList<ReusableJarArtifact>()
    }
    return DistPluginPlanRecord(variant = PluginSymbolicVariant(id = variant), plan = plan, preparationRecipe = DevPluginPreparationRecipe(operations = emptyList()))
  }

  private fun key(product: String, variant: String = "", plugin: String = this.plugin): DistPluginPlanKey {
    return DistPluginPlanKey(product = product, plugin = plugin, variant = variant)
  }

  /** Adds one platform record per platform for [product] to [result]. [destinations] gives the jars of a platform. */
  private fun addPlatformRecords(
    result: MutableMap<DistPluginPlanKey, DistPluginPlanRecord>,
    product: String,
    destinations: (String) -> List<String>,
  ) {
    for (platform in platforms) {
      result.put(key(product, platform), record(destinations(platform), variant = platform))
    }
  }

  /** The labels of every platform key of [product], checked against the emitted files. */
  private fun platformLabels(
    files: DistPluginPlanFiles,
    records: Map<DistPluginPlanKey, DistPluginPlanRecord>,
    product: String,
  ): Map<String, DistPluginExecutionGraphLabels> {
    val result = LinkedHashMap<String, DistPluginExecutionGraphLabels>()
    for (platform in platforms) {
      val record: DistPluginPlanRecord = records.getValue(key(product, platform))
      val labels: DistPluginExecutionGraphLabels = files.executionGraphLabels(key(product, platform), record)
      files.checkExecutionGraph(key(product, platform), record, labels)
      result.put(platform, labels)
    }
    return result
  }

  /** The records of `idea` and `server`. The `idea` record packs `lib/x.jar`, and the `server` record packs [serverDestination]. */
  private fun records(serverDestination: String): Map<DistPluginPlanKey, DistPluginPlanRecord> {
    val result = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    result.put(key("idea"), record("lib/x.jar"))
    result.put(key("server"), record(serverDestination))
    return result
  }

  /** One neutral `idea` record of [plugin], with a library source when [library] is not null. */
  private fun neutralRecords(plugin: String, library: String? = null): Map<DistPluginPlanKey, DistPluginPlanRecord> {
    return mapOf(key("idea", plugin = plugin) to record("lib/c.jar", plugin = plugin, library = library))
  }

  @Test
  fun `two products with one plan text share one plan file`() {
    val records: Map<DistPluginPlanKey, DistPluginPlanRecord> = records(serverDestination = "lib/x.jar")

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json")
    for (product in listOf("idea", "server")) {
      val record: DistPluginPlanRecord = records.getValue(key(product))
      val labels: DistPluginExecutionGraphLabels = files.executionGraphLabels(key(product), record)
      assertThat(labels.projection).isEqualTo("$planPackage:$plugin.dev-plan.json")
      assertThat(labels.planClass).isEmpty()
      files.checkExecutionGraph(key(product), record, labels)
    }
  }

  @Test
  fun `a product whose plan text differs writes a plan file of its own and the baseline keeps the plain name`() {
    val records: Map<DistPluginPlanKey, DistPluginPlanRecord> = records(serverDestination = "lib/x-server.jar")
    val ideaRecord: DistPluginPlanRecord = records.getValue(key("idea"))
    val serverRecord: DistPluginPlanRecord = records.getValue(key("server"))

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json", "$planDirectory/$plugin.server.dev-plan.json")
    assertThat(files.files.getValue("$planDirectory/$plugin.dev-plan.json")).contains("lib/x.jar")
    assertThat(files.files.getValue("$planDirectory/$plugin.server.dev-plan.json")).contains("lib/x-server.jar")
    val idea: DistPluginExecutionGraphLabels = files.executionGraphLabels(key("idea"), ideaRecord)
    assertThat(idea.projection).isEqualTo("$planPackage:$plugin.dev-plan.json")
    assertThat(idea.planClass).isEmpty()
    val server: DistPluginExecutionGraphLabels = files.executionGraphLabels(key("server"), serverRecord)
    assertThat(server.projection).isEqualTo("$planPackage:$plugin.server.dev-plan.json")
    assertThat(server.planClass).isEqualTo("server")
    files.checkExecutionGraph(key("idea"), ideaRecord, idea)
    files.checkExecutionGraph(key("server"), serverRecord, server)

    // The product order decides the baseline, and the sorted product names do not.
    val reversed = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("server", "idea"))
    assertThat(reversed.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json", "$planDirectory/$plugin.idea.dev-plan.json")
    assertThat(reversed.executionGraphLabels(key("idea"), ideaRecord).planClass).isEqualTo("idea")
  }

  @Test
  fun `two products whose plan text differs from the baseline alike share one plan file named after the first of them`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    records.put(key("idea"), record("lib/x.jar"))
    records.put(key("server"), record("lib/x-client.jar"))
    records.put(key("client"), record("lib/x-client.jar"))

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server", "client"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json", "$planDirectory/$plugin.server.dev-plan.json")
    for (product in listOf("server", "client")) {
      val record: DistPluginPlanRecord = records.getValue(key(product))
      val labels: DistPluginExecutionGraphLabels = files.executionGraphLabels(key(product), record)
      assertThat(labels.projection).isEqualTo("$planPackage:$plugin.server.dev-plan.json")
      assertThat(labels.planClass).isEqualTo("server")
      files.checkExecutionGraph(key(product), record, labels)
    }
  }

  @Test
  fun `the ultimate half writes every plan file of a community plugin into its cross-half package`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    records.put(key("idea", plugin = communityPlugin), record("lib/c.jar", plugin = communityPlugin))
    records.put(key("server", plugin = communityPlugin), record("lib/c-server.jar", plugin = communityPlugin))

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    val crossHalf = "build/dist-descriptors/$communityPlugin"
    assertThat(files.files.keys).containsExactlyInAnyOrder("$crossHalf/$communityPlugin.dev-plan.json", "$crossHalf/$communityPlugin.server.dev-plan.json")
    assertThat(files.exportedFiles).isEmpty()
    val serverRecord: DistPluginPlanRecord = records.getValue(key("server", plugin = communityPlugin))
    val server: DistPluginExecutionGraphLabels = files.executionGraphLabels(key("server", plugin = communityPlugin), serverRecord)
    assertThat(server.projection).isEqualTo("//$crossHalf:$communityPlugin.server.dev-plan.json")
    assertThat(files.planHome(key("server", plugin = communityPlugin)).packageLabel).isEqualTo("//$crossHalf")
    files.checkExecutionGraph(key("server", plugin = communityPlugin), serverRecord, server)
  }

  @Test
  fun `a second product whose platform records fold to the baseline's body binds to the baseline's folded file`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    addPlatformRecords(records, "idea") { listOf("lib/x.jar") }
    addPlatformRecords(records, "server") { listOf("lib/x.jar") }

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json")
    assertThat(files.files.getValue("$planDirectory/$plugin.dev-plan.json")).contains("\"{platform}\"").doesNotContain("{platform:")
    for (product in listOf("idea", "server")) {
      for ((_, labels) in platformLabels(files, records, product)) {
        assertThat(labels.projection).isEqualTo("$planPackage:$plugin.dev-plan.json")
        assertThat(labels.planClass).isEmpty()
        assertThat(labels.folded).isTrue()
        assertThat(labels.platformValues).isEmpty()
      }
    }
  }

  @Test
  fun `a second product whose platform records fold to another body writes a folded file of its own`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    addPlatformRecords(records, "idea") { listOf("lib/x.jar") }
    addPlatformRecords(records, "server") { listOf("lib/x-server.jar") }

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json", "$planDirectory/$plugin.server.dev-plan.json")
    assertThat(files.files.getValue("$planDirectory/$plugin.dev-plan.json")).contains("lib/x.jar")
    assertThat(files.files.getValue("$planDirectory/$plugin.server.dev-plan.json")).contains("lib/x-server.jar")
    for ((_, labels) in platformLabels(files, records, "idea")) {
      assertThat(labels.projection).isEqualTo("$planPackage:$plugin.dev-plan.json")
      assertThat(labels.planClass).isEmpty()
      assertThat(labels.folded).isTrue()
      assertThat(labels.platformValues).isEmpty()
    }
    for ((_, labels) in platformLabels(files, records, "server")) {
      assertThat(labels.projection).isEqualTo("$planPackage:$plugin.server.dev-plan.json")
      assertThat(labels.planClass).isEqualTo("server")
      assertThat(labels.folded).isTrue()
      assertThat(labels.platformValues).isEmpty()
    }
  }

  @Test
  fun `a refused fold keeps a file per platform, under the product name for a differing product and shared for an equal one`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    // The linux record packs one jar more, so the two shapes differ and the fold is refused.
    val ideaJars = { platform: String -> if (platform == "linux_x64") listOf("lib/x.jar", "lib/x-linux.jar") else listOf("lib/x.jar") }
    addPlatformRecords(records, "idea", ideaJars)
    addPlatformRecords(records, "server") { platform -> ideaJars(platform).map { it.replace("x.jar", "x-server.jar") } }
    addPlatformRecords(records, "other", ideaJars)

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server", "other"))

    assertThat(files.files.keys).containsExactly(
      "$planDirectory/$plugin.darwin_aarch64.dev-plan.json",
      "$planDirectory/$plugin.linux_x64.dev-plan.json",
      "$planDirectory/$plugin.server.darwin_aarch64.dev-plan.json",
      "$planDirectory/$plugin.server.linux_x64.dev-plan.json",
    )
    for (product in listOf("idea", "other")) {
      for ((platform, labels) in platformLabels(files, records, product)) {
        assertThat(labels.projection).isEqualTo("$planPackage:$plugin.$platform.dev-plan.json")
        assertThat(labels.planClass).isEmpty()
        assertThat(labels.folded).isFalse()
        assertThat(labels.platformValues).isEmpty()
      }
    }
    for ((platform, labels) in platformLabels(files, records, "server")) {
      assertThat(labels.projection).isEqualTo("$planPackage:$plugin.server.$platform.dev-plan.json")
      assertThat(labels.planClass).isEqualTo("server")
      assertThat(labels.platformValues).isEmpty()
    }
  }

  @Test
  fun `the platforms that share a shape fold, and a platform with another shape keeps its own file`() {
    val records = LinkedHashMap<DistPluginPlanKey, DistPluginPlanRecord>()
    // The windows record packs one jar more, so its shape differs, and the other two records still fold.
    val shapes = listOf("darwin_aarch64", "linux_x64", "windows_x64")
    for (platform in shapes) {
      val jars = if (platform == "windows_x64") listOf("lib/x.jar", "lib/x-windows.jar") else listOf("lib/x-$platform.jar")
      records.put(key("idea", platform), record(jars, variant = platform))
    }

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea"))

    assertThat(files.files.keys).containsExactly("$planDirectory/$plugin.dev-plan.json", "$planDirectory/$plugin.windows_x64.dev-plan.json")
    assertThat(files.files.getValue("$planDirectory/$plugin.dev-plan.json")).contains("{platform:").doesNotContain("windows")
    for (platform in shapes) {
      val record = records.getValue(key("idea", platform))
      val labels = files.executionGraphLabels(key("idea", platform), record)
      files.checkExecutionGraph(key("idea", platform), record, labels)
      if (platform == "windows_x64") {
        assertThat(labels.projection).isEqualTo("$planPackage:$plugin.windows_x64.dev-plan.json")
        assertThat(labels.folded).isFalse()
        assertThat(labels.platformValues).isEmpty()
      }
      else {
        assertThat(labels.projection).isEqualTo("$planPackage:$plugin.dev-plan.json")
        assertThat(labels.folded).isTrue()
        assertThat(labels.platformValues).hasSize(1)
      }
    }
  }

  @Test
  fun `an ultimate plugin keeps its plan file in its own package and exports nothing`() {
    val files = collectDistPluginPlanFiles(dir, records(serverDestination = "lib/x.jar"), index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    val home = files.home(plugin)
    assertThat(home.directory).isEqualTo(planDirectory)
    assertThat(home.packageLabel).isEqualTo(planPackage)
    assertThat(home.callIsCrossHalf).isFalse()
    assertThat(home.exportsPlanFiles).isFalse()
    assertThat(home.isModulePackage).isTrue()
    assertThat(files.homes.keys).containsExactly(plugin)
    assertThat(files.exportedFiles).isEmpty()
  }

  @Test
  fun `the ultimate half homes a community plugin in the cross-half package and exports nothing`() {
    val records = neutralRecords(communityPlugin, library = "@ultimate_lib//:profiler")

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea"))

    val home = files.home(communityPlugin)
    assertThat(home.directory).isEqualTo("build/dist-descriptors/$communityPlugin")
    assertThat(home.packageLabel).isEqualTo("//build/dist-descriptors/$communityPlugin")
    assertThat(home.callIsCrossHalf).isTrue()
    assertThat(home.exportsPlanFiles).isFalse()
    assertThat(home.isModulePackage).isFalse()
    assertThat(files.files.keys).containsExactly("build/dist-descriptors/$communityPlugin/$communityPlugin.dev-plan.json")
    assertThat(files.files.values.single()).contains("@ultimate_lib//:profiler")
    assertThat(files.exportedFiles).isEmpty()
    val record = records.getValue(key("idea", plugin = communityPlugin))
    val labels = files.executionGraphLabels(key("idea", plugin = communityPlugin), record)
    assertThat(labels.projection).isEqualTo("//build/dist-descriptors/$communityPlugin:$communityPlugin.dev-plan.json")
    files.checkExecutionGraph(key("idea", plugin = communityPlugin), record, labels)
  }

  /** The community half: an index of the community packages, written relative to `community/`. */
  private fun communityIndex(): DistBazelIndex = DistBazelIndex(targets = index.targets, projectRoot = dir, planPackageIsCommunity = true)

  /** The calls of a community complex plugin whose `dev` section states [sectionText]. */
  private fun sectionCalls(sectionText: String?, crossHalfText: String? = null) = DistPluginCallRendering(
    sectionText = sectionText,
    crossHalfPath = crossHalfPackagePath(communityPlugin, product = null),
    crossHalfText = crossHalfText,
    exportsPlanFiles = false,
  )

  /** The plans that the community half writes into the own package of [communityPlugin] for [records], with [sectionCall]. */
  private fun communityHalfPlans(records: Map<DistPluginPlanKey, DistPluginPlanRecord>, sectionCall: String): Pair<DistPluginPlanFiles, DistOwnPackagePlans> {
    val files = collectDistPluginPlanFiles(
      projectRoot = CommunityDistHalf.root(dir),
      records = records,
      index = communityIndex(),
      half = CommunityDistHalf,
      productOrder = listOf("idea"),
    )
    val rendering = DistPluginExecutionRendering(calls = mapOf(communityPlugin to sectionCalls(sectionCall)), components = "", bundledModules = emptyMap(), testPlugins = emptyMap())
    return files to DistOwnPackagePlans.of(files, rendering, CommunityDistHalf)
  }

  /** The plan files of the ultimate half over [records]. It reads the own package of a plugin in [reused] as the upstream home. */
  private fun ultimateHalfPlans(
    records: Map<DistPluginPlanKey, DistPluginPlanRecord>,
    upstream: DistOwnPackagePlans,
    reused: Set<String> = emptySet(),
  ): DistPluginPlanFiles {
    return collectDistPluginPlanFiles(
      projectRoot = dir,
      records = records,
      index = index,
      half = CommunityDistHalf,
      productOrder = listOf("idea"),
      ownHome = { plugin, _ -> if (plugin in reused) upstream.upstreamHome(plugin) else null },
    )
  }

  private fun createdPaths(files: DistPluginPlanFiles): List<String> {
    return files.updates.getDiffs().filter { it.changeType == FileChangeType.CREATE }.map { dir.relativize(it.path).toString().replace('\\', '/') }
  }

  @Test
  fun `the community half keeps the plan file of a community plugin in its own package with the call in its section`() {
    // The community half renders its records through its index, so a record spells a community label as `//`.
    val records = neutralRecords(communityPlugin, library = "//libraries/c:c")

    val (files, plans) = communityHalfPlans(records, sectionCall = "dist_complex_plugin(descriptor = \"//plugins/c:d\")\n")

    val home = files.home(communityPlugin)
    assertThat(home.directory).isEqualTo("plugins/c")
    assertThat(home.packageLabel).isEqualTo("@community//plugins/c")
    assertThat(home.callIsCrossHalf).isFalse()
    assertThat(home.exportsPlanFiles).isFalse()
    // The community half writes the file relative to `community/`, and the text names no `@community` label.
    assertThat(createdPaths(files)).containsExactly("community/plugins/c/$communityPlugin.dev-plan.json")
    assertThat(files.updates.results.single().relativePath).isEqualTo("plugins/c/$communityPlugin.dev-plan.json")
    assertThat(plans.hasHome(communityPlugin)).isTrue()
    assertThat(plans.upstreamHome(communityPlugin).directory).isEqualTo("community/plugins/c")
  }

  @Test
  fun `the ultimate half reuses an equal plan file and call of the community half and writes nothing under community`() {
    val call = "dist_complex_plugin(descriptor = \"//plugins/c:d\")\n"
    // The plan text names the input labels, so only a text whose labels both halves spell alike is equal.
    val (_, plans) = communityHalfPlans(neutralRecords(communityPlugin, library = "@lib//:c"), sectionCall = call)
    val records = neutralRecords(communityPlugin, library = "@lib//:c")

    val first = ultimateHalfPlans(records, plans)
    val planTexts = first.files.mapKeys { it.key.substringAfterLast('/') }
    val crossHalfCall = call.replace("\"//", "\"@community//")
    assertThat(first.home(communityPlugin).directory).isEqualTo("build/dist-descriptors/$communityPlugin")
    assertThat(plans.acceptsUpstreamPlans(communityPlugin, planTexts, crossHalfCall)).isTrue()
    assertThat(plans.acceptsUpstreamPlans(communityPlugin, planTexts, crossHalfCall.replace(":d", ":e"))).isFalse()

    val reused = ultimateHalfPlans(records, plans, reused = setOf(communityPlugin))

    assertThat(reused.updates.results).isEmpty()
    val key = key("idea", plugin = communityPlugin)
    val labels = reused.executionGraphLabels(key, records.getValue(key))
    assertThat(labels.projection).isEqualTo("@community//plugins/c:$communityPlugin.dev-plan.json")
    reused.checkExecutionGraph(key, records.getValue(key), labels)
    assertThat(plans.acceptsCalls(communityPlugin, sectionCalls(call))).isTrue()
    assertThat(plans.acceptsCalls(communityPlugin, sectionCalls("dist_complex_plugin()\n"))).isFalse()
  }

  @Test
  fun `the ultimate half reuses an equal plan file and call that name a download repository of the community calls`() {
    val call = "dist_complex_plugin(libraries = {\"@dev_launch_z//:z\": \"@dev_launch_z//:z\"}, " +
               "resource_inputs = {\"@jcef_{platform}//:files\": \"r\"})\n"
    val records = neutralRecords(communityPlugin, library = "@dev_launch_z//:z")
    val (_, plans) = communityHalfPlans(records, sectionCall = call)

    val planTexts = ultimateHalfPlans(records, plans).files.mapKeys { it.key.substringAfterLast('/') }

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, planTexts, call)).isTrue()
    // The reused call is rendered per platform, so the home keeps the token and a chain resolves it for its platform.
    assertThat(plans.upstreamHome(communityPlugin).callRepositories).containsExactly("dev_launch_z", "jcef_{platform}")
    assertThat(isCommunityCallLabel("@jcef_linux_x64//:files", callRepositories = setOf("jcef_linux_x64"))).isTrue()
    assertThat(isCommunityCallLabel("@jcef_linux_x64//:files")).isFalse()
    assertThat(isCommunityCallLabel("//plugins/c:d", callRepositories = setOf("dev_launch_z"))).isFalse()
  }

  @Test
  fun `the ultimate half keeps an equal plan file that names a repository the community calls do not name`() {
    // The plan text names the download repository, but the calls do not. So the community module may not see it.
    val call = "dist_complex_plugin(descriptor = \"//plugins/c:d\")\n"
    val records = neutralRecords(communityPlugin, library = "@dev_launch_z//:z")
    val (_, plans) = communityHalfPlans(records, sectionCall = call)
    val planTexts = ultimateHalfPlans(records, plans).files.mapKeys { it.key.substringAfterLast('/') }
    val crossHalfCall = call.replace("\"//", "\"@community//")

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, planTexts, crossHalfCall)).isFalse()
    assertThat(plans.upstreamHome(communityPlugin).callRepositories).isEmpty()
    // A call that names another download repository does not make this repository a repository of the community calls.
    val otherCall = "dist_complex_plugin(descriptor = \"//plugins/c:d\", resource_inputs = {\"@dev_launch_y//:files\": \"r\"})\n"
    val (_, otherPlans) = communityHalfPlans(records, sectionCall = otherCall)
    assertThat(otherPlans.acceptsUpstreamPlans(communityPlugin, planTexts, otherCall.replace("\"//", "\"@community//"))).isFalse()
  }

  @Test
  fun `the ultimate half keeps a differing plan file in the product package of the plugin`() {
    val (_, plans) = communityHalfPlans(neutralRecords(communityPlugin, library = "//libraries/c:c"), sectionCall = "dist_complex_plugin()\n")
    val records = neutralRecords(communityPlugin, library = "@ultimate_lib//:profiler")

    val files = ultimateHalfPlans(records, plans)

    assertThat(plans.acceptsUpstreamPlans(communityPlugin, files.files.mapKeys { it.key.substringAfterLast('/') }, "dist_complex_plugin()\n")).isFalse()
    assertThat(createdPaths(files))
      .containsExactly("build/dist-descriptors/$communityPlugin/$communityPlugin.dev-plan.json")
  }

  @Test
  fun `a plugin the index does not place has no plan home`() {
    val records = neutralRecords("intellij.unplaced")

    assertThatThrownBy { collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea")) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessage("Plugin 'intellij.unplaced' has no Bazel package, so its plan files have no home")
  }

  @Test
  fun `a plugin whose package has no BUILD file fails the run`() {
    val records = neutralRecords("intellij.noBuildFile")

    assertThatThrownBy { collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea")) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessage("Plugin 'intellij.noBuildFile' has no plugins/no-build-file/BUILD.bazel, so its plan files have no package")
  }

  @Test
  fun `the sweep deletes every plan file the run did not emit, in every package of its half`() {
    val stale = listOf(
      "plugins/x/intellij.x.linux_x64.dev-plan.json",
      "build/dist-descriptors/intellij.gone/intellij.gone.dev-plan.json",
    )
    // The ultimate half writes no community package, so it sweeps none there.
    val kept = listOf("plugins/x/notes.json", "build/dist-descriptors/intellij.gone/BUILD.bazel", "community/plugins/c/intellij.c.dev-plan.json")
    for (path in stale + kept) {
      val file = dir.resolve(path)
      Files.createDirectories(file.parent)
      Files.writeString(file, "{}\n")
    }
    val records = records(serverDestination = "lib/x.jar") + neutralRecords(communityPlugin, library = "@ultimate_lib//:profiler")

    val files = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))

    val diffs = files.updates.getDiffs()
    val deleted = diffs.filter { it.changeType == FileChangeType.DELETE }.map { dir.relativize(it.path).toString().replace('\\', '/') }
    assertThat(deleted).containsExactlyInAnyOrderElementsOf(stale)
    val created = diffs.filter { it.changeType == FileChangeType.CREATE }.map { dir.relativize(it.path).toString().replace('\\', '/') }
    assertThat(created).containsExactly("build/dist-descriptors/intellij.c/intellij.c.dev-plan.json", "plugins/x/intellij.x.dev-plan.json")
    files.updates.commit()
    for (path in stale) {
      assertThat(dir.resolve(path)).doesNotExist()
    }
    for (path in kept) {
      assertThat(dir.resolve(path)).exists()
    }
    for (path in created) {
      assertThat(dir.resolve(path)).isRegularFile()
    }
    // A second run over the same records changes nothing.
    val again = collectDistPluginPlanFiles(dir, records, index, CommunityDistHalf, productOrder = listOf("idea", "server"))
    assertThat(again.updates.getDiffs()).isEmpty()
  }
}

/**
 * An index that places each module of [modules] at its production jar label, over [checkout]. The label tells the half
 * and the package, as `build/bazel-targets.json` does. [testTargets] gives the test jar label of a module, keyed by module.
 */
internal fun syntheticIndex(
  checkout: Path,
  vararg modules: Pair<String, String>,
  testTargets: Map<String, String> = emptyMap(),
): DistBazelIndex {
  return DistBazelIndex(
    targets = BazelTargetsInfo.TargetsFile(
      modules = modules.associate { (module, label) ->
        module to BazelTargetsInfo.TargetsFileModuleDescription(
          productionTargets = listOf(label),
          productionJars = emptyList(),
          testTargets = listOfNotNull(testTargets.get(module)),
          testJars = emptyList(),
          moduleLibraries = emptyMap(),
        )
      },
      projectLibraries = emptyMap(),
      pluginDistributionTargets = emptyMap(),
    ),
    projectRoot = checkout,
  )
}
