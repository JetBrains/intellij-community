// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.platform.buildScripts.concurrency.withLockInterruptibly
import io.opentelemetry.api.trace.Span
import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.CompilationContext
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.getProductionLibraryDependencies
import org.jetbrains.intellij.build.productRunner.runJavaForIntellijModule
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.module.JpsModuleReference
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.locks.ReentrantLock
import kotlin.io.path.exists
import kotlin.io.path.isDirectory

@ApiStatus.Internal
const val BUILT_IN_HELP_MODULE_NAME: String = "intellij.builtInHelp"

@Serializable
internal class HelpPluginReport(
  val out: String,
  val directoryName: String,
  val pluginXml: String,
)

/**
 * Indexes help topics with `HelpIndexer` and builds `<Product>Help.zip` in [targetDir] using `dist-installer help-plugin`.
 * Returns `null` when `help/plugin-resources/topics/app.js` is absent.
 */
internal fun buildHelpPlugin(pluginVersion: String, targetDir: Path, context: BuildContext): PluginRepositorySpec? {
  val productName = context.applicationInfo.fullProductName
  val resourceRoot = context.paths.projectHome.resolve("help/plugin-resources")
  if (Files.notExists(resourceRoot.resolve("topics/app.js"))) {
    Span.current().addEvent("skip $productName Help plugin because $resourceRoot/topics/app.js not present")
    return null
  }

  val directoryName = "${productName.replace(" ", "")}Help"
  val destFile = targetDir.resolve("$directoryName.zip")
  val module = context.outputProvider.findRequiredModule(BUILT_IN_HELP_MODULE_NAME)
  val classPath = context.getModuleRuntimeClasspath(module, false)
  val mainJar = context.outputProvider.getModuleOutputRoots(module, forTests = false).single()
  val libJars = getProductionLibraryDependencies(module)
    .filter { it.libraryReference.parentReference is JpsModuleReference }
    .flatMap { dep ->
      context.outputProvider.findLibraryRoots(dep.libraryReference.libraryName, moduleLibraryModuleName = module.name)
    }
    .sorted()

  val report = spanBuilder("build help plugin").setAttribute("dir", directoryName).use {
    indexHelpTopics(resourceRoot = resourceRoot, classPath = classPath, context = context)
    val topicsDir = resourceRoot.resolve("topics")
    val searchDir = resourceRoot.resolve("search")
    val imagesDir = resourceRoot.resolve("images").takeIf { it.isDirectory() }
    val zhCnTopicsDir = resourceRoot.resolve("zh-cn/topics").takeIf { it.isDirectory() }
    val zhCnSearchDir = if (zhCnTopicsDir != null) resourceRoot.resolve("zh-cn/search") else null
    if (context.options.planOnlyPackaging) {
      withDistInstallerTempDirectory { directory ->
        runHelpPluginTool(
          tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
          productName = productName,
          buildNumber = context.buildNumber,
          pluginVersion = pluginVersion,
          expectedDirectory = directoryName,
          mainJar = mainJar,
          libJars = libJars,
          topicsDir = topicsDir,
          imagesDir = imagesDir,
          searchDir = searchDir,
          zhCnTopicsDir = zhCnTopicsDir,
          zhCnSearchDir = zhCnSearchDir,
          out = directory.resolve("$directoryName.zip"),
        )
      }
    }
    else {
      runHelpPluginTool(
        tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
        productName = productName,
        buildNumber = context.buildNumber,
        pluginVersion = pluginVersion,
        expectedDirectory = directoryName,
        mainJar = mainJar,
        libJars = libJars,
        topicsDir = topicsDir,
        imagesDir = imagesDir,
        searchDir = searchDir,
        zhCnTopicsDir = zhCnTopicsDir,
        zhCnSearchDir = zhCnSearchDir,
        out = destFile,
      )
    }
  }
  return PluginRepositorySpec(pluginZip = destFile, pluginXml = report.pluginXml.encodeToByteArray())
}

internal fun runHelpPluginTool(
  tool: Path,
  productName: String,
  buildNumber: String,
  pluginVersion: String,
  expectedDirectory: String? = null,
  mainJar: Path,
  libJars: List<Path> = emptyList(),
  topicsDir: Path,
  imagesDir: Path? = null,
  searchDir: Path,
  zhCnTopicsDir: Path? = null,
  zhCnSearchDir: Path? = null,
  out: Path,
): HelpPluginReport {
  val arguments = buildList {
    add("--product-name=$productName")
    add("--build-number=$buildNumber")
    add("--plugin-version=$pluginVersion")
    if (expectedDirectory != null) {
      add("--expected-directory=$expectedDirectory")
    }
    add("--main-jar=$mainJar")
    for (libJar in libJars) {
      add("--lib-jar=$libJar")
    }
    add("--topics=$topicsDir")
    if (imagesDir != null) {
      add("--images=$imagesDir")
    }
    add("--search=$searchDir")
    if (zhCnTopicsDir != null && zhCnSearchDir != null) {
      add("--zh-cn-topics=$zhCnTopicsDir")
      add("--zh-cn-search=$zhCnSearchDir")
    }
    add("--out=$out")
  }
  return withDistInstallerTempDirectory { directory ->
    runDistInstallerJson(
      tool = tool,
      command = "help-plugin",
      arguments = arguments,
      directory = directory,
      serializer = HelpPluginReport.serializer(),
    )
  }
}

/**
 * Required due to write lock in [org.apache.lucene.index.IndexWriter.IndexWriter]
 */
private val helpIndexerLock = ReentrantLock()

private val supportedLanguagePaths = mapOf(
  "zh-cn" to "zh-cn/",
  "en-us" to "",
)

private fun indexHelpTopics(resourceRoot: Path, classPath: Collection<Path>, context: CompilationContext) {
  spanBuilder("index help topics").use {
    helpIndexerLock.withLockInterruptibly {
      supportedLanguagePaths.forEach { (lang, resPath) ->
        val topicPath = resourceRoot.resolve("${resPath}topics")
        if (topicPath.exists()) {
          runJavaForIntellijModule(
            context = context,
            mainClass = "com.jetbrains.builtInHelp.indexer.HelpIndexer",
            args = listOf(
              resourceRoot.resolve("${resPath}search").toString(),
              topicPath.toString(),
            ),
            jvmArgs = emptyList(),
            classPath = classPath.map { it.toString() },
          )
        }
        else {
          Span.current().addEvent("skip \"$lang\" for offline help plugin because it was not supplied. ")
        }
      }
    }
  }
}
