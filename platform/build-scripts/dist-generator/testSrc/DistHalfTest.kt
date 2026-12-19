// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.distGenerator

import com.intellij.platform.buildScripts.pluginModelTool.isCommunityModule
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.entry
import org.jetbrains.intellij.build.dev.LayoutAssetSource
import org.jetbrains.intellij.build.impl.BazelTargetsInfo
import org.jetbrains.jps.model.JpsElementFactory
import org.jetbrains.jps.model.java.JpsJavaLibraryType
import org.jetbrains.jps.model.java.JpsJavaModuleType
import org.jetbrains.jps.util.JpsPathUtil
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * The facts of a repository half that are paths or spellings: the root of each half, how an index of the half spells a
 * label and resolves a path, and which output the community half refuses.
 */
class DistHalfTest {
  @TempDir
  lateinit var dir: Path

  @Test
  fun `the context plugins of a split product join its extra plugin modules, and the community half has none`() {
    val half = CommunityDistHalf
    val contextPlugins = mapOf("Idea" to listOf("intellij.devkit", "intellij.devkit"), "Other" to listOf("intellij.x"))

    assertThat(half.contextPluginModules(half.root(dir))).isEmpty()
    assertThat(half.extraPluginModules("Idea", contextPlugins)).containsExactly("intellij.devkit")
    assertThat(half.extraPluginModules("Idea")).isEmpty()
    assertThat(half.extraPluginModules("Other", contextPlugins)).isNull()
    assertThat(half.handExtraPopulation(contextPlugins = contextPlugins)).containsExactly("intellij.devkit")
  }

  @Test
  fun `the update plugins of each mode come from the published rows without the bundled plugins`() {
    val half = object : DistHalf by CommunityDistHalf {
      override val splitDistributions: Map<String, SplitDistribution> = linkedMapOf(
        "all" to SplitDistribution(updatePlugins = DistUpdatePlugins.ALL, updatePluginHoldOuts = mapOf("intellij.held" to "a reason")),
        "community" to SplitDistribution(updatePlugins = DistUpdatePlugins.COMMUNITY_ALL),
        "published" to SplitDistribution(updatePlugins = DistUpdatePlugins.PUBLISHED),
        "none" to SplitDistribution(),
      )
    }
    val properties = SyntheticProductProperties().apply {
      productLayout.bundledPluginModules = persistentListOf("intellij.bundled")
      productLayout.pluginModulesToPublish = persistentSetOf("intellij.published", "intellij.bundled")
    }
    val rows = listOf("intellij.published", "intellij.compatible", "intellij.bundled", "intellij.held", "intellij.compatible")

    val modules = half.updatePluginModules(
      properties = mapOf("all" to properties, "community" to properties, "published" to properties, "none" to properties),
      publishedRows = mapOf("all" to rows, "community" to rows, "published" to rows, "none" to rows),
      isCommunityModule = { it != "intellij.held" },
      bundledPluginModules = { it.productLayout.bundledPluginModules },
    )

    assertThat(modules).containsExactly(
      entry("all", listOf("intellij.compatible", "intellij.held", "intellij.published")),
      entry("community", listOf("intellij.compatible", "intellij.published")),
      entry("published", listOf("intellij.published")),
    )
    assertThat(CommunityDistHalf.splitDistributions.getValue("Idea").updatePlugins).isEqualTo(DistUpdatePlugins.COMMUNITY_ALL)
    assertThat(CommunityDistHalf.splitDistributions.getValue("PyCharmCore").updatePlugins).isEqualTo(DistUpdatePlugins.COMMUNITY_ALL)
    assertThat(CommunityDistHalf.splitDistributions.getValue("AndroidStudio").updatePlugins).isEqualTo(DistUpdatePlugins.NONE)
  }

  @Test
  fun `isCommunityModule rejects modules without content roots and checks every content root`() {
    val communityRoot = dir.resolve("community")
    val project = JpsElementFactory.getInstance().createModel().project

    val noRoots = project.addModule("intellij.ultimate.empty", JpsJavaModuleType.INSTANCE)
    assertThat(isCommunityModule(noRoots, communityRoot)).isFalse()

    val communityOnly = project.addModule("intellij.community.one", JpsJavaModuleType.INSTANCE)
    communityOnly.contentRootsList.addUrl(JpsPathUtil.pathToUrl(communityRoot.resolve("platform/core").toString()))
    assertThat(isCommunityModule(communityOnly, communityRoot)).isTrue()

    val ultimateOnly = project.addModule("intellij.ultimate.one", JpsJavaModuleType.INSTANCE)
    ultimateOnly.contentRootsList.addUrl(JpsPathUtil.pathToUrl(dir.resolve("plugins/ultimate").toString()))
    assertThat(isCommunityModule(ultimateOnly, communityRoot)).isFalse()

    val mixedRoots = project.addModule("intellij.mixed", JpsJavaModuleType.INSTANCE)
    mixedRoots.contentRootsList.addUrl(JpsPathUtil.pathToUrl(communityRoot.resolve("platform/core").toString()))
    mixedRoots.contentRootsList.addUrl(JpsPathUtil.pathToUrl(dir.resolve("plugins/ultimate").toString()))
    assertThat(isCommunityModule(mixedRoots, communityRoot)).isFalse()
  }

  @Test
  fun `the update plugins render as the plugins of the additional tier that are not update plugins`() {
    val rendered = renderUpdatePlugins(
      updatePlugins = linkedMapOf("z" to listOf("intellij.a", "intellij.b"), "y" to emptyList()),
      additionalModules = mapOf("z" to sortedSetOf("intellij.a", "intellij.b", "intellij.c", "intellij.0"), "y" to sortedSetOf<String>()),
    )

    assertThat(rendered).isEqualTo(
      """
      |_NOT_UPDATED_PLUGINS = {
      |    "z": [
      |        "intellij.0",
      |        "intellij.c",
      |    ],
      |    "y": [],
      |}
      |
      |DIST_UPDATE_PLUGINS = update_plugins(DIST_PLUGIN_COMPONENTS, _NOT_UPDATED_PLUGINS)
      |""".trimMargin()
    )
    assertThatThrownBy { renderUpdatePlugins(mapOf("z" to listOf("intellij.a")), mapOf("z" to sortedSetOf("intellij.b"))) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("The update plugins [intellij.a] of 'z' are not in its additional tier")
  }

  @Test
  fun `an updater product without a published row fails and names the product`() {
    val half = object : DistHalf by CommunityDistHalf {
      override val splitDistributions: Map<String, SplitDistribution> = linkedMapOf(
        "published" to SplitDistribution(updatePlugins = DistUpdatePlugins.PUBLISHED),
      )
    }
    val properties = SyntheticProductProperties().apply { productLayout.pluginModulesToPublish = persistentSetOf("intellij.published") }

    assertThatThrownBy { half.updatePluginModules(mapOf("published" to properties), mapOf("published" to listOf("intellij.compatible"))) { emptyList() } }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessage("The updater product 'published' of the community half has no published row of the mode PUBLISHED")
  }

  @Test
  fun `SplitDistribution derives installer from installerTargetPrefix and rejects inconsistent updater fields`() {
    assertThat(SplitDistribution().installer).isFalse()
    assertThat(SplitDistribution(updatePlugins = DistUpdatePlugins.ALL, installerTargetPrefix = "light").installer).isTrue()
    assertThat(SplitDistribution(installerTargetPrefix = "gateway").installer).isTrue()

    assertThatThrownBy { SplitDistribution(updatePluginsRow = "all") }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("updatePlugins")
    assertThatThrownBy { SplitDistribution(updatePluginHoldOuts = mapOf("intellij.x" to "reason")) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("updatePlugins")
  }

  @Test
  fun `the community half has the community checkout as its root and owns every package below it`() {
    val half = CommunityDistHalf
    val root = half.root(dir)

    assertThat(root).isEqualTo(dir.resolve("community"))
    assertThat(half.communityRoot(root)).isEqualTo(root)
    assertThat(root.resolve(RUN_CONFIGURATIONS_DIRECTORY)).isEqualTo(dir.resolve("community/.idea/runConfigurations"))
    assertThat(half.macrosBzl).isEqualTo("//build:intellij_dev_community.bzl")
    assertThat(half.writesCommunityPackages).isTrue()
    assertThat(half.ownsPackage("plugins/c")).isTrue()
    assertThat(half.ownsPackage("build/dist-descriptors/intellij.c")).isTrue()
    half.requireWritable("plugins/c/BUILD.bazel")
  }

  @Test
  fun `a directory below the community checkout of the monorepo is a community directory`() {
    assertThat(isCommunityDirectory("community")).isTrue()
    assertThat(isCommunityDirectory("community/plugins/c")).isTrue()
    assertThat(isCommunityDirectory("communityx/plugins/c")).isFalse()
    assertThat(isCommunityDirectory("build/dist-descriptors/intellij.c")).isFalse()
    assertThat(isCommunityDirectory("")).isFalse()
  }

  @Test
  fun `the community half plans only the split products of the community registry`() {
    assertThat(CommunityDistHalf.registrySplitProducts(listOf("community", "Idea", "AndroidStudio", "MPS"))).containsExactly("AndroidStudio", "Idea")
  }

  @Test
  fun `an index of the community half spells a plan label for a community package`() {
    val monorepoIndex = syntheticIndex(dir, "intellij.community" to "@community//plugins/community:community.jar")
    val communityRoot = CommunityDistHalf.root(dir)
    val communityIndex = DistBazelIndex(
      targets = monorepoIndex.targets,
      projectRoot = communityRoot,
      communityRoot = communityRoot,
      planPackageIsCommunity = true,
    )

    assertThat(monorepoIndex.contentModuleJarLabel("intellij.community", dependentIsCommunity = monorepoIndex.planPackageIsCommunity))
      .isEqualTo("@community//plugins/community:community_content_module_jar")
    assertThat(communityIndex.contentModuleJarLabel("intellij.community", dependentIsCommunity = communityIndex.planPackageIsCommunity))
      .isEqualTo("//plugins/community:community_content_module_jar")
    assertThat(communityIndex.packageDir("intellij.community")).isEqualTo(dir.resolve("community/plugins/community"))
    assertThat(snapshotDistBazelIndex(communityIndex).planPackageIsCommunity).isTrue()

    assertThat(communityIndex.planLabel("@community//platform/core:core")).isEqualTo("//platform/core:core")
    assertThat(communityIndex.planLabel("@lib//:kotlin-stdlib")).isEqualTo("@lib//:kotlin-stdlib")
    assertThat(communityIndex.planLabel("@restarter_extracted//:x")).isEqualTo("@restarter_extracted//:x")
    assertThat(communityIndex.planLabel("//build/dist-descriptors/intellij.java.plugin:x"))
      .isEqualTo("//build/dist-descriptors/intellij.java.plugin:x")
    assertThat(monorepoIndex.planLabel("@community//platform/core:core")).isEqualTo("@community//platform/core:core")
  }

  @Test
  fun `an index resolves a path of its half against the community checkout`() {
    val monorepoIndex = syntheticIndex(dir)
    val communityRoot = CommunityDistHalf.root(dir)
    val communityIndex = DistBazelIndex(targets = monorepoIndex.targets, projectRoot = communityRoot, communityRoot = communityRoot)

    assertThat(monorepoIndex.communityRelativePath("community/plugins/c/x.xml")).isEqualTo("plugins/c/x.xml")
    assertThat(monorepoIndex.communityRelativePath("community")).isEqualTo("")
    assertThat(monorepoIndex.communityRelativePath("plugins/c/x.xml")).isNull()
    assertThat(communityIndex.communityRelativePath("plugins/c/x.xml")).isEqualTo("plugins/c/x.xml")

    assertThat(monorepoIndex.packageDirectory("@community//plugins/xpath:xpath")).isEqualTo("community/plugins/xpath")
    assertThat(monorepoIndex.packageDirectory("@community//:root")).isEqualTo("community")
    assertThat(monorepoIndex.packageDirectory("//plugins/tailwindcss:tailwindcss")).isEqualTo("plugins/tailwindcss")
    assertThat(communityIndex.packageDirectory("@community//plugins/xpath:xpath")).isEqualTo("plugins/xpath")
    assertThat(communityIndex.packageDirectory("@community//:root")).isEqualTo("")
  }

  @Test
  fun `a containing package label keeps the recorded form in both halves`() {
    val communityRoot = CommunityDistHalf.root(dir)
    for (directory in listOf("", "community", "community/plugins/c", "plugins/u")) {
      Files.createDirectories(dir.resolve(directory))
      Files.writeString(dir.resolve(directory).resolve("BUILD.bazel"), "")
    }
    val monorepoIndex = syntheticIndex(dir)
    val communityIndex = DistBazelIndex(targets = monorepoIndex.targets, projectRoot = communityRoot, communityRoot = communityRoot)

    assertThat(monorepoIndex.containingPackageLabel("community/plugins/c/resources/x.xml")).isEqualTo("@community//plugins/c:resources/x.xml")
    assertThat(monorepoIndex.containingPackageLabel("community/other/x.xml")).isEqualTo("@community//:other/x.xml")
    assertThat(monorepoIndex.containingPackageLabel("plugins/u/resources/x.xml")).isEqualTo("//plugins/u:resources/x.xml")
    assertThat(monorepoIndex.containingPackageLabel("licenseCommon/x.xml")).isEqualTo("//:licenseCommon/x.xml")
    assertThat(communityIndex.containingPackageLabel("plugins/c/resources/x.xml")).isEqualTo("@community//plugins/c:resources/x.xml")
    assertThat(communityIndex.containingPackageLabel("other/x.xml")).isEqualTo("@community//:other/x.xml")
  }

  @Test
  fun `a community path that reaches the monorepo root package has no label`() {
    Files.writeString(dir.resolve("BUILD.bazel"), "")
    val monorepoIndex = syntheticIndex(dir)

    assertThat(monorepoIndex.containingPackageLabel("community/plugins/c/x.xml")).isNull()
  }

  @Test
  fun `a section states the refusals of every mode`() {
    val project = JpsElementFactory.getInstance().createModel().project
    val context = DevSectionContext(
      mainModule = "intellij.c",
      isCommunity = true,
      index = syntheticIndex(dir, "intellij.c" to "@community//plugins/c:c.jar", "intellij.c.frontend" to "@community//plugins/c/frontend:frontend.jar"),
      outputProvider = SourceRootModuleOutputProvider(project),
      warn = {},
    )
    val leaf = PluginDescriptorLeaf(
      variant = "",
      descriptor = "resources/META-INF/plugin.xml",
      descriptors = emptyMap(),
      libraryDescriptors = emptyMap(),
      refusedContentModules = emptyList(),
      modeRefusedContentModules = mapOf("frontend" to listOf("intellij.c.frontend")),
      separateJar = emptyList(),
      markers = emptyList(),
      versionSuffix = "",
      compatibleBuildRange = null,
      directoryName = "",
      embedContentModules = true,
      exactVersion = false,
      retainProductDescriptor = false,
      embeddedProductDescriptor = null,
    )
    val draft = PendingDevSection(
      context = context,
      content = PluginContentModules(listOf("intellij.c.frontend")),
      descriptors = listOf(leaf),
      record = DevSectionRecord(descriptorTargets = emptyMap()),
      loadStatements = emptyList(),
    )

    val body = draft.render(packaging = null).body
    assertThat(body).contains("mode_refused_content_modules")
    // The section states the label of each module that it names once, as the converter writes a dependency of the
    // package. No module has a conventional descriptor, so no row.
    assertThat(body).contains("    content_modules = {\"intellij.c.frontend\": \"//plugins/c/frontend\"},\n")
    assertThat(body).contains("    module_labels = {\"intellij.c\": \"//plugins/c\"},\n")
    assertThat(body).doesNotContain("module_descriptors")
    assertThat(body).doesNotContain("descriptors =")
  }

  @Test
  fun `a module without a production jar leaves the section with a warning, and the run goes on`() {
    val index = syntheticIndex(
      dir,
      "intellij.c" to "@community//plugins/c:c.jar",
      "intellij.c.frontend" to "@community//plugins/c/frontend:frontend.jar",
      testTargets = mapOf("intellij.c.tests" to "@community//plugins/c/tests:tests_test_lib.jar"),
    )
    val testOnly = BazelTargetsInfo.TargetsFileModuleDescription(
      productionTargets = emptyList(),
      productionJars = emptyList(),
      testTargets = listOf("@community//plugins/c/tests:tests_test_lib.jar"),
      testJars = emptyList(),
      moduleLibraries = emptyMap(),
    )
    val targets = BazelTargetsInfo.TargetsFile(
      modules = index.targets.modules + ("intellij.c.tests" to testOnly),
      projectLibraries = emptyMap(),
      pluginDistributionTargets = emptyMap(),
    )
    val warnings = ArrayList<String>()
    val context = DevSectionContext(
      mainModule = "intellij.c",
      isCommunity = true,
      index = DistBazelIndex(targets = targets, projectRoot = dir),
      outputProvider = SourceRootModuleOutputProvider(JpsElementFactory.getInstance().createModel().project),
      warn = { warnings.add(it) },
    )

    // A member without a production jar leaves the content modules.
    assertThat(sectionContentModuleNames(context, listOf("intellij.c.frontend", "intellij.c.tests"))).containsExactly("intellij.c.frontend")
    assertThat(warnings).containsExactly("WARN: intellij.c content modules: no production jar target for member module intellij.c.tests")

    // A jar token without a production jar drops the packaging, so the section declares no component.
    warnings.clear()
    val packaging = DistSimplePackaging(
      mainModule = "intellij.c",
      pluginDirectory = "c",
      jars = mapOf("lib/c.jar" to listOf("intellij.c", "intellij.c.tests")),
      moduleJarPaths = emptyMap(),
      reusedModules = emptyList(),
      crossHalf = false,
      contentModuleJarLabels = emptyMap(),
      classpathJars = emptyList(),
      files = emptyMap(),
      filePrefixes = emptyMap(),
      executables = emptyList(),
      treeFiles = emptyList(),
      testModules = emptyList(),
    )
    val draft = PendingDevSection(
      context = context,
      content = PluginContentModules(listOf("intellij.c.frontend")),
      descriptors = listOf(pluginDescriptorLeaf()),
      record = DevSectionRecord(descriptorTargets = emptyMap()),
      loadStatements = emptyList(),
    )
    val body = draft.render(packaging = packaging).body
    assertThat(body).doesNotContain("jars =")
    // The section states a label for each module that it names, and for no other.
    assertThat(body).contains("    content_modules = {\"intellij.c.frontend\": \"//plugins/c/frontend\"},\n")
    assertThat(body).contains("    module_labels = {\"intellij.c\": \"//plugins/c\"},\n")
    assertThat(warnings).containsExactly("WARN: intellij.c packaging: no production jar target for [intellij.c.tests], so the section declares no component")
  }

  @Test
  fun `a section states no conventional row of a module that it names, and keeps every other row`() {
    val frontend = "@community//plugins/c/frontend:resources/intellij.c.frontend.xml"
    val module = BazelTargetsInfo.TargetsFileModuleDescription(
      productionTargets = listOf("@community//plugins/c/frontend:frontend.jar"),
      productionJars = emptyList(),
      testTargets = emptyList(),
      testJars = emptyList(),
      moduleLibraries = emptyMap(),
      moduleDescriptor = frontend,
    )
    val index = syntheticIndex(dir, "intellij.c" to "@community//plugins/c:c.jar")
    val targets = BazelTargetsInfo.TargetsFile(
      modules = index.targets.modules + ("intellij.c.frontend" to module),
      projectLibraries = emptyMap(),
      pluginDistributionTargets = emptyMap(),
    )
    val context = DevSectionContext(
      mainModule = "intellij.c",
      isCommunity = true,
      index = DistBazelIndex(targets = targets, projectRoot = dir),
      outputProvider = SourceRootModuleOutputProvider(JpsElementFactory.getInstance().createModel().project),
      warn = {},
    )
    val other = "@community//plugins/c/frontend:resources/intellij.c.frontend.extra.xml"
    val leaf = pluginDescriptorLeaf().let {
      PluginDescriptorLeaf(
        variant = it.variant,
        descriptor = it.descriptor,
        descriptors = mapOf(other to "intellij.c.frontend.extra.xml", "//plugins/c:resources/META-INF/c-extra.xml" to "META-INF/c-extra.xml"),
        libraryDescriptors = it.libraryDescriptors,
        refusedContentModules = it.refusedContentModules,
        modeRefusedContentModules = it.modeRefusedContentModules,
        separateJar = it.separateJar,
        markers = it.markers,
        versionSuffix = it.versionSuffix,
        compatibleBuildRange = it.compatibleBuildRange,
        directoryName = it.directoryName,
        embedContentModules = it.embedContentModules,
        exactVersion = it.exactVersion,
        retainProductDescriptor = it.retainProductDescriptor,
        embeddedProductDescriptor = it.embeddedProductDescriptor,
      )
    }
    val draft = PendingDevSection(
      context = context,
      content = PluginContentModules(listOf("intellij.c.frontend")),
      descriptors = listOf(leaf),
      record = DevSectionRecord(descriptorTargets = emptyMap()),
      loadStatements = emptyList(),
    )

    // The leaf takes the conventional row of `intellij.c.frontend` from the record of the module.
    val body = draft.render(packaging = null).body
    assertThat(body).doesNotContain(frontend)
    assertThat(body).contains("    descriptors = {\"//plugins/c:resources/META-INF/c-extra.xml\": \"META-INF/c-extra.xml\"},\n")
    assertThat(body).contains("    module_descriptors = [\"$other\"],\n")
  }

  private fun pluginDescriptorLeaf(): PluginDescriptorLeaf = PluginDescriptorLeaf(
    variant = "",
    descriptor = "resources/META-INF/plugin.xml",
    descriptors = emptyMap(),
    libraryDescriptors = emptyMap(),
    refusedContentModules = emptyList(),
    modeRefusedContentModules = emptyMap(),
    separateJar = emptyList(),
    markers = emptyList(),
    versionSuffix = "",
    compatibleBuildRange = null,
    directoryName = "",
    embedContentModules = true,
    exactVersion = false,
    retainProductDescriptor = false,
    embeddedProductDescriptor = null,
  )

  @Test
  fun `the community rows of the monorepo targets JSON drop every row that the community model does not name`() {
    val project = JpsElementFactory.getInstance().createModel().project
    project.addModule("intellij.platform.core", JpsJavaModuleType.INSTANCE)
    project.addModule("intellij.x", JpsJavaModuleType.INSTANCE)
    project.addLibrary("Ant", JpsJavaLibraryType.INSTANCE)
    val core = targetsModule("@community//platform/core-api:core", "out/bazel-out/jvm-fastbuild/bin/external/community+/platform/core-api/core.jar")
    val ant = BazelTargetsInfo.LibraryDescription(
      target = "@lib//ant/lib:ant",
      jars = listOf("external/lib+/ant/lib/ant.jar"),
      jarTargets = listOf("@lib//ant/lib:ant.jar"),
      sourceJars = emptyList(),
    )
    val x = BazelTargetsInfo.PluginDistributionTargetDescription(
      target = "@community//plugins/x:x_plugin",
      distributionDirectory = "out/bazel-out/jvm-fastbuild/bin/external/community+/plugins/x/x_plugin_dist",
    )
    val targets = BazelTargetsInfo.TargetsFile(
      modules = mapOf(
        "intellij.platform.core" to core,
        "intellij.u" to targetsModule("//plugins/u:u", "out/bazel-out/jvm-fastbuild/bin/plugins/u/u.jar"),
      ),
      imlTargets = listOf(
        "@community//platform/core-api:intellij.platform.core.iml",
        "@jps_to_bazel//:intellij.x.iml",
        "//plugins/u:intellij.u.iml",
      ),
      projectLibraries = mapOf("Ant" to ant, "jet-sign" to ant.copy(target = "@ultimate_lib//:jet-sign")),
      pluginDistributionTargets = mapOf(
        "intellij.x" to x,
        "intellij.u" to BazelTargetsInfo.PluginDistributionTargetDescription(target = "//plugins/u:u_plugin", distributionDirectory = "u"),
      ),
    )

    val community = communityTargetsOf(targets = targets, project = project)

    assertThat(community.modules).containsExactly(entry("intellij.platform.core", core))
    assertThat(community.imlTargets).containsExactly("@community//platform/core-api:intellij.platform.core.iml", "@jps_to_bazel//:intellij.x.iml")
    assertThat(community.projectLibraries).containsExactly(entry("Ant", ant))
    assertThat(community.pluginDistributionTargets).containsExactly(entry("intellij.x", x))
  }

  @Test
  fun `a community module library of the monorepo targets JSON gets the label of the community converter`() {
    val project = JpsElementFactory.getInstance().createModel().project
    project.addModule("intellij.webp", JpsJavaModuleType.INSTANCE)
    val library = BazelTargetsInfo.LibraryDescription(
      target = "@community//plugins/webp/lib:webp-libwebp",
      jars = listOf("external/community+/plugins/webp/lib/libwebp.jar"),
      jarTargets = listOf("@community//plugins/webp/lib:libwebp.jar"),
      sourceJars = emptyList(),
    )
    val module = targetsModule("@community//plugins/webp:webp", "out/bazel-out/jvm-fastbuild/bin/external/community+/plugins/webp/webp.jar")
      .copy(moduleLibraries = mapOf("#" to library))
    val targets = BazelTargetsInfo.TargetsFile(modules = mapOf("intellij.webp" to module), projectLibraries = emptyMap(), pluginDistributionTargets = emptyMap())

    val webp = communityTargetsOf(targets = targets, project = project).modules.getValue("intellij.webp")

    assertThat(webp.productionTargets).isEqualTo(module.productionTargets)
    assertThat(webp.productionJars).isEqualTo(module.productionJars)
    assertThat(webp.moduleLibraries.getValue("#")).isEqualTo(
      library.copy(target = "//plugins/webp/lib:webp-libwebp", jarTargets = listOf("//plugins/webp/lib:libwebp.jar")),
    )
  }

  @Test
  fun `the capability check accepts the products of the community registry`() {
    requireHalfCapabilities(
      half = CommunityDistHalf,
      projectRoot = CommunityDistHalf.root(dir),
      registryProducts = listOf("community", "Idea", "AndroidStudio", "MPS"),
      plannedProducts = listOf("AndroidStudio", "Idea", "Idea"),
      embeddingProducts = emptyList(),
      hasPlatformPatches = false,
      runtimeModuleRepositoryProducts = emptyList(),
    )
  }

  @Test
  fun `the capability check fails for a product outside the community registry and names it`() {
    assertThatThrownBy {
      requireHalfCapabilities(
        half = CommunityDistHalf,
      projectRoot = CommunityDistHalf.root(dir),
        registryProducts = listOf("community", "Idea", "AndroidStudio", "MPS"),
        plannedProducts = listOf("Idea", "Other"),
        embeddingProducts = emptyList(),
        hasPlatformPatches = false,
        runtimeModuleRepositoryProducts = emptyList(),
      )
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("[Other]")
      .hasMessageContaining("dev-build.json")
  }

  @Test
  fun `the capability check fails for an output that the half has no capability for`() {
    val emptyHalf = object : DistHalf by CommunityDistHalf {
      override val capabilities: Set<DistCapability>
        get() = emptySet()
    }
    fun check(
      half: DistHalf = CommunityDistHalf,
      embeddingProducts: List<String> = emptyList(),
      hasPlatformPatches: Boolean = false,
      runtimeModuleRepositoryProducts: List<String> = emptyList(),
    ) {
      requireHalfCapabilities(
        half = half,
        projectRoot = half.root(dir),
        registryProducts = listOf("Idea"),
        plannedProducts = listOf("Idea"),
        embeddingProducts = embeddingProducts,
        hasPlatformPatches = hasPlatformPatches,
        runtimeModuleRepositoryProducts = runtimeModuleRepositoryProducts,
      )
    }

    assertThatThrownBy { check(embeddingProducts = listOf("Idea")) }.hasMessageContaining("embedded descriptor")
    assertThatThrownBy { check(hasPlatformPatches = true) }.hasMessageContaining("platform patch")
    assertThatCode { check(runtimeModuleRepositoryProducts = listOf("Idea")) }.doesNotThrowAnyException()
    assertThatThrownBy { check(half = emptyHalf, runtimeModuleRepositoryProducts = listOf("Idea")) }.hasMessageContaining("runtime module repository")
  }

  @Test
  fun `the community half binder refuses a closed source and names it`() {
    val source = LayoutAssetSource.CidrDependency(name = "cmake", platform = "mac", arch = "aarch64")
    val index = DistBazelIndex(
      targets = BazelTargetsInfo.TargetsFile(modules = emptyMap(), projectLibraries = emptyMap(), pluginDistributionTargets = emptyMap()),
      projectRoot = dir,
    )
    assertThatThrownBy { CommunityDistHalf.assetBinder.bind(source, index) }
      .isInstanceOf(DistUnplannableLayoutException::class.java)
      .hasMessageContaining("community half")
      .hasMessageContaining(source.toString())
  }

  @Test
  fun `a run from the community root and a run from the monorepo root find one community root`() {
    val communityRoot = Files.createDirectories(dir.resolve("community"))
    Files.writeString(communityRoot.resolve(".community.root.marker"), "")
    val nested = Files.createDirectories(communityRoot.resolve("platform/build-scripts"))

    assertThat(findCommunityRoot(communityRoot)).isEqualTo(communityRoot)
    assertThat(findCommunityRoot(dir)).isEqualTo(communityRoot)
    assertThat(findCommunityRoot(nested)).isEqualTo(communityRoot)
  }

  @Test
  fun `a directory without a community root above it fails and names the start`() {
    val start = Files.createDirectories(dir.resolve("elsewhere"))

    assertThatThrownBy { findCommunityRoot(start) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining(start.toString())
      .hasMessageContaining(".community.root.marker")
  }

  @Test
  fun `the guard accepts a later product with a case-safe name`() {
    assertThatCode { checkSplitProductNamesAreCaseSafe(linkedMapOf("idea" to "", "Idea" to "idea_community", "Other" to "")) }
      .doesNotThrowAnyException()
  }

  @Test
  fun `the guard names both products that fold to one name`() {
    assertThatThrownBy { checkSplitProductNamesAreCaseSafe(linkedMapOf("idea" to "", "Other" to "", "Idea" to "")) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("'idea'")
      .hasMessageContaining("'Idea'")
      .hasMessageContaining("caseSafeName")
  }

  @Test
  fun `the guard refuses a case-safe name that does not start with the folded key`() {
    assertThatThrownBy { checkSplitProductNamesAreCaseSafe(linkedMapOf("Idea" to "Idea_community")) }
      .isInstanceOf(IllegalArgumentException::class.java)
      .hasMessageContaining("'Idea_community'")
      .hasMessageContaining("'idea_'")
  }

  @Test
  fun `a half extends another half that it holds in the same order with equal values`() {
    val upstream = syntheticHalf(linkedMapOf("A" to SplitDistribution(), "B" to SplitDistribution(caseSafeName = "b_x")))

    val extending = linkedMapOf("A" to SplitDistribution(), "C" to SplitDistribution(), "B" to SplitDistribution(caseSafeName = "b_x"))
    assertThatCode { checkSplitDistributionsExtend(upstream, syntheticHalf(extending)) }.doesNotThrowAnyException()
    assertThatThrownBy { checkSplitDistributionsExtend(upstream, syntheticHalf(linkedMapOf("A" to SplitDistribution()))) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("'B'")
    assertThatThrownBy { checkSplitDistributionsExtend(upstream, syntheticHalf(linkedMapOf("A" to SplitDistribution(), "B" to SplitDistribution()))) }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("'B'")
    assertThatThrownBy {
      checkSplitDistributionsExtend(upstream, syntheticHalf(linkedMapOf("B" to SplitDistribution(caseSafeName = "b_x"), "A" to SplitDistribution())))
    }
      .isInstanceOf(IllegalStateException::class.java)
      .hasMessageContaining("order")
  }
}

/** A half that states only [splitDistributions] and delegates every other fact to the community half. */
private fun syntheticHalf(splitDistributions: Map<String, SplitDistribution>): DistHalf {
  return object : DistHalf by CommunityDistHalf {
    override val name: String
      get() = "synthetic"

    override val splitDistributions: Map<String, SplitDistribution>
      get() = splitDistributions
  }
}

/** A module row of a targets JSON with one production target and its jar. */
private fun targetsModule(target: String, jar: String): BazelTargetsInfo.TargetsFileModuleDescription {
  return BazelTargetsInfo.TargetsFileModuleDescription(
    productionTargets = listOf(target),
    productionJars = listOf(jar),
    testTargets = emptyList(),
    testJars = emptyList(),
    moduleLibraries = emptyMap(),
  )
}
