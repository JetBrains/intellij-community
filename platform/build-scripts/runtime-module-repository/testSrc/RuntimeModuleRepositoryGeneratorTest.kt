// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.runtimeModuleRepository

import com.intellij.platform.runtime.repository.IncludedRuntimeModule
import com.intellij.platform.runtime.repository.RuntimeModuleId
import com.intellij.platform.runtime.repository.RuntimeModuleId.DEFAULT_NAMESPACE
import com.intellij.platform.runtime.repository.RuntimeModuleId.legacyJpsModule
import com.intellij.platform.runtime.repository.RuntimeModuleLoadingRule
import com.intellij.platform.runtime.repository.RuntimeModuleVisibility
import com.intellij.platform.runtime.repository.impl.IncludedRuntimeModuleImpl
import com.intellij.platform.runtime.repository.serialization.RawRuntimeModuleRepositoryData
import org.jetbrains.jps.model.JpsElementFactory
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.jps.model.java.JpsJavaLibraryType
import org.jetbrains.jps.model.java.JpsJavaModuleType
import org.jetbrains.jps.model.library.JpsOrderRootType
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.model.serialization.impl.JpsProjectSerializationDataExtensionImpl
import org.jetbrains.jps.util.JpsPathUtil
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.absolutePathString

class RuntimeModuleRepositoryGeneratorTest {
  @TempDir
  lateinit var tempDirectory: Path

  lateinit var project: JpsProject

  @BeforeEach
  fun setUp() {
    project = JpsElementFactory.getInstance().createModel().project
    project.container.setChild(JpsProjectSerializationDataExtensionImpl.ROLE, JpsProjectSerializationDataExtensionImpl(tempDirectory.resolve("project")))
  }

  @Test
  fun `plugin with multiple modules`() {
    addModule("foo.plugin")
    val fooJps = addModule("foo.jps")
    addModule("foo.core", fooJps)
    addModule("foo.rt")
    val plugin = createHeader("foo.plugin", "foo.core")
    val distributionEntries = listOf(
      moduleOutput("foo.plugin"),
      moduleOutput("foo.core"),
      moduleOutput("foo.jps"),
      moduleOutput("foo.rt", "rt/foo.rt.jar"),
    )
    generateAndCheck(plugin, distributionEntries) {
      descriptor(legacyJpsModule("foo.plugin"), listOf("../lib/foo.plugin.jar"))
      descriptor(contentModule("foo.core"), listOf("../lib/foo.core.jar"), dependencies = listOf(legacyJpsModule("foo.jps")))
      descriptor(legacyJpsModule("foo.jps"), listOf("../lib/foo.jps.jar"))
      descriptor(legacyJpsModule("foo.rt"), listOf("../lib/rt/foo.rt.jar"))
      pluginHeader("com.foo.plugin", legacyJpsModule("foo.plugin"),
                   includedJpsModule("foo.plugin"), includedContentModule("foo.core"), includedJpsModule("foo.jps"),
      )
    }
  }

  @Test
  fun `plugin with module-level library`() {
    val foo = addModule("foo")
    val lib = foo.libraryCollection.addLibrary("lib", JpsJavaLibraryType.INSTANCE)
    foo.dependenciesList.addLibraryDependency(lib)
    lib.addRoot(getUrl("project/lib"), JpsOrderRootType.COMPILED)
    val plugin = createHeader("foo")
    val distributionEntries = listOf(
      moduleOutput("foo"),
      PluginDistributionEntry(PluginDistributionEntry.Kind.MODULE_LIBRARY, "foo", "lib/lib.jar", "lib.jar"),
    )
    generateAndCheck(plugin, distributionEntries) {
      descriptor(legacyJpsModule("foo"),listOf("../lib/foo.jar", "../lib/lib.jar"), emptyList())
      pluginHeader("com.foo", legacyJpsModule("foo"), includedJpsModule("foo"))
    }
  }

  @Test
  fun `plugin with project-level library`() {
    val foo = addModule("foo")
    val lib = project.libraryCollection.addLibrary("lib", JpsJavaLibraryType.INSTANCE)
    foo.dependenciesList.addLibraryDependency(lib)
    lib.addRoot(getUrl("project/lib"), JpsOrderRootType.COMPILED)
    val libId = RuntimeModuleId.projectLibrary("lib")
    val plugin = createHeader("foo")
    val distributionEntries = listOf(
      moduleOutput("foo"),
      libraryEntry("lib/lib.jar", "lib.jar"),
    )
    generateAndCheck(plugin, distributionEntries) {
      descriptor(legacyJpsModule("foo"),listOf("../lib/foo.jar"), listOf(libId))
      descriptor(libId,listOf("../lib/lib.jar"), emptyList())
      pluginHeader("com.foo", legacyJpsModule("foo"),
                   includedJpsModule("foo"), includedEmbeddedModule(libId))
    }
  }

  @Test
  fun `plugin with project-level library in a content module`() {
    addModule("foo.plugin")
    val fooCore = addModule("foo.core")
    val lib = project.libraryCollection.addLibrary("lib", JpsJavaLibraryType.INSTANCE)
    fooCore.dependenciesList.addLibraryDependency(lib)
    lib.addRoot(getUrl("project/lib"), JpsOrderRootType.COMPILED)
    val plugin = createHeader("foo.plugin", "foo.core")
    val distributionEntries = listOf(
      moduleOutput("foo.plugin"),
      moduleOutput("foo.core", relativeOutput = "modules/foo.core.jar"),
      libraryEntry("lib/modules/foo.core.jar", "modules/foo.core.jar"),
    )
    generateAndCheck(plugin, distributionEntries) {
      descriptor(legacyJpsModule("foo.plugin"),listOf("../lib/foo.plugin.jar"), emptyList())
      descriptor(contentModule("foo.core"),listOf("../lib/modules/foo.core.jar"), emptyList())
      pluginHeader("com.foo.plugin", legacyJpsModule("foo.plugin"),
                   includedJpsModule("foo.plugin"),
                   includedContentModule("foo.core"),
      )
    }
  }

  @Test
  fun `two plugins include same project-level library`() {
    val foo = addModule("foo")
    val bar = addModule("bar")
    val lib = project.libraryCollection.addLibrary("lib", JpsJavaLibraryType.INSTANCE)
    foo.dependenciesList.addLibraryDependency(lib)
    bar.dependenciesList.addLibraryDependency(lib)
    lib.addRoot(getUrl("project/lib"), JpsOrderRootType.COMPILED)
    val fooPlugin = createHeader("foo")
    val barPlugin = createHeader("bar")
    val pluginConfigurationModuleToDistributionEntries = mapOf(
      fooPlugin.pluginDescriptorJpsModuleName to listOf(
        moduleOutput("foo", pathPrefix = "plugins/foo/lib/"),
        libraryEntry("plugins/foo/lib/lib.jar", "lib.jar"),
      ),
      barPlugin.pluginDescriptorJpsModuleName to listOf(
        moduleOutput("bar", pathPrefix = "plugins/bar/lib/"),
        libraryEntry("plugins/bar/lib/lib.jar", "lib.jar"),
      ),
    )
    val libIdInFoo = RuntimeModuleId.raw("lib", "com.foo_${RuntimeModuleId.LEGACY_JPS_LIBRARY_NAMESPACE_SUFFIX}")
    val libIdInBar = RuntimeModuleId.raw("lib", "com.bar_${RuntimeModuleId.LEGACY_JPS_LIBRARY_NAMESPACE_SUFFIX}")
    generateAndCheck(listOf(fooPlugin, barPlugin), pluginConfigurationModuleToDistributionEntries) {
      descriptor(legacyJpsModule("foo"),listOf("../plugins/foo/lib/foo.jar"), listOf(libIdInFoo))
      descriptor(libIdInFoo,listOf("../plugins/foo/lib/lib.jar"), emptyList())
      pluginHeader("com.foo", legacyJpsModule("foo"), includedJpsModule("foo"), includedEmbeddedModule(libIdInFoo))

      descriptor(legacyJpsModule("bar"),listOf("../plugins/bar/lib/bar.jar"), listOf(libIdInBar))
      descriptor(libIdInBar,listOf("../plugins/bar/lib/lib.jar"), emptyList())
      pluginHeader("com.bar", legacyJpsModule("bar"), includedJpsModule("bar"), includedEmbeddedModule(libIdInBar))
    }
  }

  @Test
  fun `dependencies on plugin aliases`() {
    addModule("foo.plugin")
    addModule("foo.core")
    val barAlias = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.bar")
    val bazAlias = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.baz")
    val plugin = PluginDescriptorDataForHeader(
      pluginId = "com.foo.plugin",
      pluginDescriptorJpsModuleName = "foo.plugin",
      additionalFrontendOnlyPlugin = false,
      contentModules = mapOf("foo.core" to
        ContentModuleRegistrationDataForHeader(
          "foo.core",
          namespace = DEFAULT_NAMESPACE,
          RuntimeModuleLoadingRule.OPTIONAL,
          requiredIfAvailable = null,
          visibility = RuntimeModuleVisibility.PUBLIC,
          dependenciesOnPluginDescriptorModules = listOf(barAlias),
        )
      ),
      pluginDescriptorDependenciesOnPluginDescriptorModules = listOf(bazAlias),
    )
    val distributionEntries = listOf(
      moduleOutput("foo.plugin"),
      moduleOutput("foo.core"),
    )
    generateAndCheck(plugin, distributionEntries) {
      descriptor(legacyJpsModule("foo.plugin"), listOf("../lib/foo.plugin.jar"), dependencies = listOf(bazAlias))
      descriptor(contentModule("foo.core"), listOf("../lib/foo.core.jar"), dependencies = listOf(barAlias))
      pluginHeader("com.foo.plugin", legacyJpsModule("foo.plugin"),
                   includedJpsModule("foo.plugin"), includedContentModule("foo.core")
      )
    }
  }

  @Test
  fun `replacePluginsInRuntimeModuleRepository replaces OS-specific plugin descriptors and keeps other plugins`() {
    val platform = addModule("platform.core")
    addModule("other.plugin", platform)
    addModule("cross.plugin", platform)

    val osMacAlias = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.os.mac")
    val archArm64Alias = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.arch.arm64")
    val platformAlias = RuntimeModuleId.pluginDescriptorModule("com.intellij.modules.platform")

    val platformPlugin = createHeader("platform.core")
    val otherPlugin = createHeader("other.plugin")
    val osSpecificCrossPlugin = PluginDescriptorDataForHeader(
      pluginId = "com.cross.plugin",
      pluginDescriptorJpsModuleName = "cross.plugin",
      additionalFrontendOnlyPlugin = false,
      contentModules = emptyMap(),
      pluginDescriptorDependenciesOnPluginDescriptorModules = listOf(osMacAlias, archArm64Alias, platformAlias),
    )

    val baseContent = generateRuntimeModuleRepository(
      pluginDescriptorsData = listOf(platformPlugin, otherPlugin, osSpecificCrossPlugin),
      pluginConfigurationModuleToDistributionEntries = mapOf(
        "platform.core" to listOf(moduleOutput("platform.core")),
        "other.plugin" to listOf(moduleOutput("other.plugin", pathPrefix = "plugins/other/lib/")),
        "cross.plugin" to listOf(moduleOutput("cross.plugin", relativeOutput = "cross-mac.jar", pathPrefix = "plugins/cross/lib/")),
      ),
      additionalFrontendOnlyPluginModules = emptySet(),
      project = project,
    )
    val baseRepo = RawRuntimeModuleRepositoryData.create(
      baseContent.descriptors.associateBy { it.moduleId },
      baseContent.pluginHeaders,
      tempDirectory,
    )

    val crossPlatformPlugin = PluginDescriptorDataForHeader(
      pluginId = "com.cross.plugin",
      pluginDescriptorJpsModuleName = "cross.plugin",
      additionalFrontendOnlyPlugin = false,
      contentModules = emptyMap(),
      pluginDescriptorDependenciesOnPluginDescriptorModules = listOf(platformAlias),
    )
    val updated = replacePluginsInRuntimeModuleRepository(
      baseRepository = baseRepo,
      replacementPluginDescriptorsData = listOf(crossPlatformPlugin),
      replacementPluginConfigurationModuleToDistributionEntries = mapOf(
        "cross.plugin" to listOf(moduleOutput("cross.plugin", relativeOutput = "cross-all.jar", pathPrefix = "plugins/cross/lib/")),
      ),
      replacementPluginDirNames = setOf("cross"),
      project = project,
    )
    val updatedRepo = RawRuntimeModuleRepositoryData.create(
      updated.descriptors.associateBy { it.moduleId },
      updated.pluginHeaders,
      tempDirectory,
    )

    ExpectedRuntimeRepositoryBuilder().apply {
      descriptor(legacyJpsModule("platform.core"), listOf("../lib/platform.core.jar"))
      descriptor(legacyJpsModule("other.plugin"), listOf("../plugins/other/lib/other.plugin.jar"), dependencies = listOf(legacyJpsModule("platform.core")))
      descriptor(
        legacyJpsModule("cross.plugin"),
        listOf("../plugins/cross/lib/cross-all.jar"),
        dependencies = listOf(legacyJpsModule("platform.core"), platformAlias),
      )
      pluginHeader("com.platform.core", legacyJpsModule("platform.core"), includedJpsModule("platform.core"))
      pluginHeader("com.other.plugin", legacyJpsModule("other.plugin"), includedJpsModule("other.plugin"))
      pluginHeader("com.cross.plugin", legacyJpsModule("cross.plugin"), includedJpsModule("cross.plugin"))
    }.checkRuntimeModuleRepository(updatedRepo)
  }

  private fun generateAndCheck(
    plugin: PluginDescriptorDataForHeader,
    distributionEntries: List<PluginDistributionEntry>,
    expected: ExpectedRuntimeRepositoryBuilder.() -> Unit,
  ) {
    generateAndCheck(listOf(plugin), mapOf(plugin.pluginDescriptorJpsModuleName to distributionEntries), expected)
  }

  private fun generateAndCheck(
    plugins: List<PluginDescriptorDataForHeader>,
    pluginConfigurationModuleToDistributionEntries: Map<String, List<PluginDistributionEntry>>,
    expected: ExpectedRuntimeRepositoryBuilder.() -> Unit,
  ) {
    // the JPS project, and its facts written to a file and read back
    val jpsModel = JpsRuntimeModuleModel(project)
    val factsFile = tempDirectory.resolve("module-facts.json")
    writeRuntimeModuleFacts(jpsModel.toFactsTable(), factsFile)
    for (model in listOf(jpsModel, readRuntimeModuleFacts(factsFile))) {
      val pluginHeadersData = generateRuntimePluginHeaders(plugins, pluginConfigurationModuleToDistributionEntries, model)
      val descriptors = generateRuntimeModuleDescriptors(pluginHeadersData, model)
      val pluginHeaders = pluginHeadersData.map { it.header }
      val runtimeModuleRepositoryData = RawRuntimeModuleRepositoryData.create(descriptors.associateBy { it.moduleId }, pluginHeaders, tempDirectory)
      ExpectedRuntimeRepositoryBuilder().apply(expected).checkRuntimeModuleRepository(runtimeModuleRepositoryData)
    }
  }

  private fun createHeader(pluginDescriptorModuleName: String, vararg contentModules: String): PluginDescriptorDataForHeader {
    return PluginDescriptorDataForHeader(
      pluginId = "com.$pluginDescriptorModuleName",
      pluginDescriptorJpsModuleName = pluginDescriptorModuleName,
      additionalFrontendOnlyPlugin = false,
      contentModules = contentModules.associateWith {
        ContentModuleRegistrationDataForHeader(
          it,
          namespace = DEFAULT_NAMESPACE,
          RuntimeModuleLoadingRule.OPTIONAL,
          requiredIfAvailable = null,
          visibility = RuntimeModuleVisibility.PUBLIC,
          dependenciesOnPluginDescriptorModules = emptyList(),
        )
      },
      pluginDescriptorDependenciesOnPluginDescriptorModules = emptyList(),
    )
  }

  private fun moduleOutput(moduleName: String, relativeOutput: String = "$moduleName.jar", pathPrefix: String = "lib/"): PluginDistributionEntry {
    return PluginDistributionEntry(PluginDistributionEntry.Kind.MODULE_OUTPUT, moduleName, "$pathPrefix$relativeOutput", relativeOutput)
  }

  /** A file of the project-level library `lib`. */
  private fun libraryEntry(path: String, relativeOutputFile: String): PluginDistributionEntry {
    return PluginDistributionEntry(PluginDistributionEntry.Kind.PROJECT_LIBRARY, "lib", path, relativeOutputFile)
  }

  private fun includedContentModule(moduleName: String): IncludedRuntimeModule {
    return IncludedRuntimeModuleImpl(contentModule(moduleName), RuntimeModuleLoadingRule.OPTIONAL, null)
  }

  private fun includedJpsModule(moduleName: String): IncludedRuntimeModule {
    return IncludedRuntimeModuleImpl(legacyJpsModule(moduleName), RuntimeModuleLoadingRule.EMBEDDED, null)
  }

  private fun includedEmbeddedModule(moduleId: RuntimeModuleId): IncludedRuntimeModule {
    return IncludedRuntimeModuleImpl(moduleId, RuntimeModuleLoadingRule.EMBEDDED, null)
  }

  private fun addModule(name: String, vararg dependencies: JpsModule): JpsModule {
    val module = project.addModule(name, JpsJavaModuleType.INSTANCE)
    module.addSourceRoot(getUrl("$name/src"), JavaSourceRootType.SOURCE)
    for (dependency in dependencies) {
      module.dependenciesList.addModuleDependency(dependency)
    }
    return module
  }

  private fun getUrl(relativePath: String): String {
    return JpsPathUtil.pathToUrl(tempDirectory.resolve(relativePath).absolutePathString())
  }

  private fun contentModule(name: String): RuntimeModuleId = RuntimeModuleId.contentModule(name, DEFAULT_NAMESPACE)
}

