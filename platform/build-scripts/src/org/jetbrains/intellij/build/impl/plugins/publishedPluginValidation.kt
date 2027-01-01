// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.plugins

import com.intellij.platform.buildScripts.concurrency.taskScope
import com.jetbrains.plugin.structure.base.plugin.PluginCreationFail
import com.jetbrains.plugin.structure.base.plugin.PluginCreationResult
import com.jetbrains.plugin.structure.base.plugin.PluginCreationSuccess
import com.jetbrains.plugin.structure.base.problems.PluginProblem
import com.jetbrains.plugin.structure.intellij.plugin.IdePlugin
import com.jetbrains.plugin.structure.intellij.plugin.IdePluginManager
import com.jetbrains.plugin.structure.intellij.plugin.PluginArchiveManager
import com.jetbrains.plugin.structure.intellij.resources.DefaultResourceResolver
import com.jetbrains.plugin.structure.jar.CachingJarFileSystemProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.intellij.build.BuildMessages
import org.jetbrains.intellij.build.findJetBrainsPluginProblems
import org.jetbrains.intellij.build.impl.readPublishedPluginManifest
import org.jetbrains.intellij.build.impl.resolvePublishedPluginZips
import java.nio.file.Files
import java.nio.file.Path

private const val PUBLISHED_PLUGINS_OPTION = "--published-plugins="
private const val OUT_OPTION = "--out="

/** A rule violation of a published plugin. [identity] is stable between builds, because TeamCity mutes a build problem by it. */
@Serializable
internal data class PublishedPluginProblem(@JvmField val description: String, @JvmField val identity: String)

/**
 * Checks each zip of the published plugins of Bazel, and writes the violations to a file that [reportPublishedPluginProblems] reads.
 *
 * A violation is no failure of the tool. The build publishes the other artifacts, and TeamCity can mute the problem.
 */
internal object PublishedPluginValidator {
  @JvmStatic
  fun main(args: Array<String>) {
    fun option(prefix: String): Path {
      return Path.of(requireNotNull(args.singleOrNull { it.startsWith(prefix) }) { "Give $prefix one time" }.removePrefix(prefix))
    }

    writePublishedPluginProblems(publishedPlugins = option(PUBLISHED_PLUGINS_OPTION), out = option(OUT_OPTION))
  }
}

/** Writes the violations of the plugins in [publishedPlugins], the output directory of `ide_published_plugins`, in the order of its manifest. */
internal fun writePublishedPluginProblems(publishedPlugins: Path, out: Path) {
  val zips = resolvePublishedPluginZips(
    repositoryDir = publishedPlugins.resolve("repository"),
    zips = readPublishedPluginManifest(publishedPlugins.resolve("plugins.tsv")),
  ).filter { (zip, _) -> isPublishedPluginValidated(zip.module) }
  val problems = taskScope {
    val tasks = zips.map { (zip, file) ->
      fork("validate ${zip.path}") { findPublishedPluginProblems(file = file, name = zip.path, rules = ::findJetBrainsPluginProblems) }
    }
    join()
    tasks.flatMap { it.get() }
  }
  Files.writeString(out, Json.encodeToString(problems))
}

internal fun reportPublishedPluginProblems(file: Path, messages: BuildMessages) {
  for (problem in Json.decodeFromString<List<PublishedPluginProblem>>(Files.readString(file))) {
    messages.reportBuildProblem(description = problem.description, identity = problem.identity)
  }
}

/** The Air plugin is not validated. */
internal fun isPublishedPluginValidated(mainModule: String): Boolean = mainModule != "intellij.air.plugin"

/** The violations of [rules] and of the plugin structure checks in the plugin archive [file]. [name] stands for a plugin without an id. */
internal fun findPublishedPluginProblems(
  file: Path,
  name: String,
  rules: (pluginId: String?, result: PluginCreationResult<IdePlugin>) -> List<PluginProblem>,
): List<PublishedPluginProblem> {
  // `IdePluginManager.createManager()` never deletes the extracted plugins, and the plugins of an IDEA build take 23 GB.
  return PluginArchiveManager(extractDirectory = Path.of(System.getProperty("java.io.tmpdir"))).use { archiveManager ->
    // The shared provider would close the jars after the archive manager deletes them.
    CachingJarFileSystemProvider().use { jarProvider ->
      findPublishedPluginProblems(
        pluginManager = IdePluginManager.createManager(DefaultResourceResolver, archiveManager, jarProvider),
        file = file,
        name = name,
        rules = rules,
      )
    }
  }
}

private fun findPublishedPluginProblems(
  pluginManager: IdePluginManager,
  file: Path,
  name: String,
  rules: (pluginId: String?, result: PluginCreationResult<IdePlugin>) -> List<PluginProblem>,
): List<PublishedPluginProblem> {
  val result = pluginManager.createPlugin(pluginFile = file, validateDescriptor = true)
  // todo fix AddStatisticsEventLogListenerTemporary
  val id = when (result) {
    is PluginCreationSuccess -> result.plugin.pluginId
    is PluginCreationFail -> (pluginManager.createPlugin(pluginFile = file, validateDescriptor = false) as? PluginCreationSuccess)?.plugin?.pluginId
  }
  return rules(id, result).map { problem ->
    val problemType = problem::class.java.simpleName
    PublishedPluginProblem(description = "${id ?: name}, $problemType: $problem", identity = "${id ?: name}$problemType")
  }
}
