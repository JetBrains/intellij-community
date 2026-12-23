// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.buildScripts.testFramework

import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItemKind
import com.intellij.platform.productMode.ProductMode
import com.intellij.util.xml.dom.readXmlAsModel
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.SoftAssertions
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.ContentModuleFilter
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.ProprietaryBuildTools
import org.jetbrains.intellij.build.impl.readBuiltinModulesFile
import org.junit.jupiter.api.TestInfo
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipInputStream
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Checks that frontend distribution (ex JetBrains Client) described by [frontendProperties] can be built successfully.
 */
fun runTestBuildForFrontend(
  homePath: Path,
  frontendProperties: ProductProperties,
  buildTools: ProprietaryBuildTools,
  testInfo: TestInfo,
  softly: SoftAssertions,
) {
  runTestBuild(
    homeDir = homePath,
    productProperties = frontendProperties,
    buildTools = buildTools,
    testInfo = testInfo,
    onSuccess = { context ->
      checkFrontendDistribution(
        context = context,
        artifactDir = context.paths.artifactDir,
        repositoryFiles = RuntimeModuleRepositoryChecker.findRepositoryFiles(context),
        // a plugin of one operating system is not under dist.all
        pluginFiles = { directoryName -> listFiles(context.paths.distAllDir.resolve("plugins").resolve(directoryName)) },
        softly = softly,
      )
    }
  )
}

/**
 * Checks a built frontend distribution.
 *
 * [artifactDir] holds `builtinModules.json`, and [repositoryFiles] are the runtime module repositories of the distribution.
 * [pluginFiles] returns the files of a plugin directory by their path in it. The map is empty if the distribution has no such plugin.
 */
fun checkFrontendDistribution(
  context: BuildContext,
  artifactDir: Path,
  repositoryFiles: List<Path>,
  pluginFiles: (directoryName: String) -> Map<String, Path>,
  softly: SoftAssertions,
) {
  val frontendProperties = context.productProperties
  verifyBuiltInModules(artifactDir.resolve("${context.applicationInfo.productCode}-builtinModules.json"))
  assertThat(context.useModularLoader)
    .withFailMessage { "Frontend distribution must use the modular loader, but $frontendProperties doesn't use it" }
    .isTrue()
  if (!frontendProperties.loadAllBundledPluginsWithModularLoader) {
    val rootModule = frontendProperties.rootModuleForModularLoader
    assertThat(rootModule)
      .withFailMessage { "Root module for the modular loader is not specified in $frontendProperties" }
      .isNotNull()
    RuntimeModuleRepositoryChecker.checkProductModules(rootModule!!, context, softly, repositoryFiles)
    RuntimeModuleRepositoryChecker.checkBundledPluginsArePresent(rootModule, context, isEmbeddedVariant = false, softly, repositoryFiles)
  }
  checkRefusedModulesStayInDescriptorWithoutJar(context, pluginFiles, softly)
}

private fun listFiles(directory: Path): Map<String, Path> {
  if (!Files.isDirectory(directory)) return emptyMap()
  return Files.walk(directory).use { stream ->
    stream.filter { Files.isRegularFile(it) }.toList().associateBy { directory.relativize(it).invariantSeparatorsPathString }
  }
}

/**
 * A content module the product mode refuses stays in the built `plugin.xml` with its body, and the plugin holds no jar of it.
 * The run time excludes the module from its descriptor, so the distribution needs the descriptor and not the jar.
 */
private fun checkRefusedModulesStayInDescriptorWithoutJar(
  context: BuildContext,
  pluginFiles: (directoryName: String) -> Map<String, Path>,
  softly: SoftAssertions,
) {
  if (context.productProperties.productMode == ProductMode.MONOLITH) {
    return
  }
  val filter = context.getContentModuleFilter()
  val bundled = context.getBundledPluginModules().toHashSet()
  var checked = 0
  for (layout in context.productProperties.productLayout.pluginLayouts.value) {
    if (layout.mainModule !in bundled) continue
    val files = pluginFiles(layout.directoryName)
    val mainJar = files.get("lib/${layout.getMainJarName()}") ?: continue
    val pluginXml = readZipEntry(mainJar, "META-INF/plugin.xml") ?: continue
    checked += checkRefusedModules(
      mainModule = layout.mainModule,
      pluginXml = pluginXml,
      jarNames = files.keys.asSequence().map { it.substringAfterLast('/') }.filter { it.endsWith(".jar") }.toHashSet(),
      filter = filter,
      softly = softly,
    )
  }
  softly.assertThat(checked).withFailMessage { "the frontend build refused no plugin module, so the check ran over nothing" }.isGreaterThan(0)
}

/**
 * Checks the content modules that [filter] refuses in the built [pluginXml] of [mainModule], and returns their number.
 */
@VisibleForTesting
fun checkRefusedModules(mainModule: String, pluginXml: ByteArray, jarNames: Set<String>, filter: ContentModuleFilter, softly: SoftAssertions): Int {
  var checked = 0
  for (content in readXmlAsModel(pluginXml).children("content")) {
    for (module in content.children("module")) {
      val name = module.getAttributeValue("name") ?: continue
      val loading = module.getAttributeValue("loading")
      if (loading == "required" || loading == "embedded") continue
      if (filter.isOptionalModuleIncluded(moduleName = name.substringBeforeLast('/'), pluginMainModuleName = mainModule)) continue
      checked++
      if (module.content.isNullOrBlank()) {
        softly.fail<Unit>("'$name' of '$mainModule' is refused by $filter, and its <module/> in the built plugin.xml has no embedded body. The run time needs the body to exclude the module.")
      }
      if ("$name.jar" in jarNames) {
        softly.fail<Unit>("'$name' of '$mainModule' is refused by $filter, and the plugin directory still holds $name.jar.")
      }
    }
  }
  return checked
}

private fun readZipEntry(jar: Path, entryName: String): ByteArray? {
  return ZipInputStream(Files.newInputStream(jar)).use { zip ->
    generateSequence { zip.nextEntry }.firstOrNull { it.name == entryName }?.let { zip.readAllBytes() }
  }
}

/**
 * Checks the plugin aliases of a `builtinModules.json`. The default lists are those of a frontend distribution.
 */
fun verifyBuiltInModules(
  file: Path,
  required: List<String> = listOf("com.intellij.jetbrains.client", "com.intellij.modules.platform"),
  forbidden: List<String> = listOf("com.intellij.modules.remoteServers"),
) {
  val data = readBuiltinModulesFile(file)
  assertThat(data.fileExtensions).isEmpty()
  val modules = data.layout.asSequence().filter { it.kind == ProductInfoLayoutItemKind.pluginAlias }.map { it.name }.toHashSet()
  assertThat(modules)
    .containsAll(required)
    .doesNotContainAnyElementsOf(forbidden)
}
