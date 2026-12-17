// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.productLayout.PluginBundleSpec
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText

@Serializable
private class PluginRepositoryJsonSpec(
  val buildNumber: String,
  val plugins: List<PluginJsonEntry>,
  val bundles: List<BundleJsonEntry> = emptyList(),
)

@Serializable
private class PluginJsonEntry(
  val zip: String,
  val relativePath: String,
  val pluginXml: String,
)

@Serializable
private class BundleJsonEntry(
  val id: String,
  val name: String,
  val vendor: String,
  val description: String,
  val included: List<String>,
  val recommended: List<String> = emptyList(),
  val iconSvg: String? = null,
  val productCode: String? = null,
  val replaces: String? = null,
)

/**
 * Generates `plugins.xml` and bundle descriptors in [targetDir] using `dist-installer plugin-repository-xml`.
 *
 * @param buildNumber build number to use in place of since-build/until-build for plugins which do not specify these constraints
 */
internal fun generatePluginRepositoryMetaFile(
  pluginSpecs: List<PluginRepositorySpec>,
  targetDir: Path,
  buildNumber: String,
  bundleSpecs: List<PluginBundleSpec> = emptyList(),
  tool: Path = NativeBinaryDownloader.getDistTool("dist-installer"),
): Path {
  val absoluteTargetDir = targetDir.toAbsolutePath().normalize()
  val spec = PluginRepositoryJsonSpec(
    buildNumber = buildNumber,
    plugins = pluginSpecs.map {
      val absoluteZip = it.pluginZip.toAbsolutePath().normalize()
      PluginJsonEntry(
        zip = absoluteZip.toString(),
        relativePath = absoluteTargetDir.relativize(absoluteZip).invariantSeparatorsPathString,
        pluginXml = it.pluginXml.decodeToString(),
      )
    },
    bundles = bundleSpecs.map {
      BundleJsonEntry(
        id = it.id,
        name = it.name,
        vendor = it.vendor,
        description = it.description,
        included = it.included,
        recommended = it.recommended,
        iconSvg = it.iconSvg?.toAbsolutePath()?.toString(),
        productCode = it.productCode,
        replaces = it.replaces,
      )
    },
  )
  withDistInstallerTempDirectory { directory ->
    val specFile = directory.resolve("plugin-repository-spec.json")
    specFile.writeText(Json.encodeToString(PluginRepositoryJsonSpec.serializer(), spec))
    runDistInstallerPrimitive(
      tool = tool,
      command = "plugin-repository-xml",
      arguments = listOf("--spec=$specFile", "--dir=$targetDir"),
      directory = directory,
    )
  }
  return targetDir.resolve("plugins.xml")
}

@VisibleForTesting
fun generatePluginRepositoryMetaFileForTests(
  pluginSpecs: List<PluginRepositorySpec>,
  targetDir: Path,
  buildNumber: String,
  bundleSpecs: List<PluginBundleSpec> = emptyList(),
): Path {
  return generatePluginRepositoryMetaFile(pluginSpecs, targetDir, buildNumber, bundleSpecs)
}


