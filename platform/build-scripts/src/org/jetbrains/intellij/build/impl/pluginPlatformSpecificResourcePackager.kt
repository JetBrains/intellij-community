// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.CustomAssetShimSource
import org.jetbrains.intellij.build.FileSource
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.UnpackedZipSource
import org.jetbrains.intellij.build.dependencies.extractFileToCacheLocation
import org.jetbrains.intellij.build.impl.projectStructureMapping.CustomAssetEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/**
 * @param pluginDirs List of OS-specific plugin directories, with appended `plugin.directoryName` already
 * @param write whether the resources are written. Without a write, no generator runs, but the entries of the custom assets
 * are the same, see [handleCustomPlatformSpecificAssets].
 */
internal fun buildPlatformSpecificPluginResources(
  plugin: PluginLayout,
  pluginDirs: List<Pair<SupportedDistribution, Path>>,
  context: BuildContext,
  isDevMode: Boolean,
  write: Boolean = true,
): List<DistributionFileEntry> {
  if (write) {
    for (dist in plugin.platformResourceGenerators.keys) {
      handlePlatformResourceGenerator(dist, plugin.platformResourceGeneratorsFor(dist, classicDev = isDevMode), pluginDirs, context)
    }
  }

  val distEntries = ArrayList<DistributionFileEntry>()
  for ((platform, pluginDir) in pluginDirs) {
    distEntries.addAll(
      handleCustomPlatformSpecificAssets(
        layout = plugin,
        targetPlatform = platform,
        context = context,
        pluginDir = pluginDir,
        classicDev = isDevMode,
        write = write,
      )
    )
  }
  return distEntries
}

/**
 * Runs the platform resource generators of a published platform variant of [plugin] in [pluginDir].
 *
 * The non-bundled build lays out such a variant once for its one OS and architecture, so it runs the generators of that
 * distribution only. A published plugin that targets several platforms still gets no platform-specific resources.
 */
internal fun buildPublishedPlatformVariantResources(plugin: PluginLayout, os: OsFamily, arch: JvmArchitecture, pluginDir: Path, context: BuildContext) {
  val dist = SUPPORTED_DISTRIBUTIONS.firstOrNull { it.os == os && it.arch == arch } ?: return
  handlePlatformResourceGenerator(dist, plugin.platformResourceGeneratorsFor(dist, classicDev = context.options.isDevDistribution), listOf(dist to pluginDir), context)
}

/**
 * Runs the platform resource generators of a bundled platform variant of [plugin] in [pluginDir], for [dist] only.
 *
 * The OS-specific bundled build lays out such a variant once for each distribution, as the non-bundled build does for
 * [buildPublishedPlatformVariantResources]. A bundled build runs every generator, so the classic dev selection is off.
 */
internal fun buildBundledPlatformVariantResources(plugin: PluginLayout, dist: SupportedDistribution, pluginDir: Path, context: BuildContext) {
  handlePlatformResourceGenerator(dist, plugin.platformResourceGeneratorsFor(dist, classicDev = false), listOf(dist to pluginDir), context)
}

private fun handlePlatformResourceGenerator(
  dist: SupportedDistribution,
  generators: List<ResourceGenerator>,
  pluginDirs: List<Pair<SupportedDistribution, Path>>,
  context: BuildContext,
) {
  val pluginDir = pluginDirs.firstOrNull { it.first == dist }?.second ?: return
  val relativePluginDir = context.paths.buildOutputDir.relativize(pluginDir).toString()
  for (generator in generators) {
    spanBuilder("plugin platform-specific resources")
      .setAttribute("path", relativePluginDir)
      .setAttribute("os", dist.os.toString())
      .setAttribute("arch", dist.arch.toString())
      .use {
        generator(pluginDir, context)
      }
  }
}

/**
 * @param classicDev whether the build is the classic dev build. It selects the custom assets, see [PluginLayout.customAssetsFor].
 * @param runCustomAssetShimTasks whether a [CustomAssetShimSource] runs its task. A bundled build runs them; classic dev
 * mode and a published plugin do not.
 * @param write whether the assets are copied. Without a write, no file is extracted or copied and no shim task runs,
 * but each copied asset gets the same [CustomAssetEntry]. The entries of a shim task are missing then.
 */
internal fun handleCustomPlatformSpecificAssets(
  layout: PluginLayout,
  targetPlatform: SupportedDistribution?,
  context: BuildContext,
  pluginDir: Path,
  classicDev: Boolean,
  runCustomAssetShimTasks: Boolean = !classicDev,
  write: Boolean = true,
): List<DistributionFileEntry> {
  val distEntries = ArrayList<DistributionFileEntry>()
  for (customAsset in layout.customAssetsFor(classicDev)) {
    if (targetPlatform == null) {
      if (customAsset.platformSpecific != null) {
        continue
      }
    }
    else {
      val platformSpecific = customAsset.platformSpecific ?: continue
      if (platformSpecific != targetPlatform) {
        continue
      }
    }

    val rootDir = customAsset.relativePath?.let { pluginDir.resolve(it) } ?: pluginDir
    val lazySources = customAsset.getSources(context) ?: continue
    for (lazySource in lazySources) {
      require(lazySource.filter == null) {
        "please specify filter for wrapped sources, not for LazySource"
      }

      for (source in lazySource.getSources()) {
        when (source) {
          is UnpackedZipSource -> {
            if (write) {
              val dir = extractFileToCacheLocation(archiveFile = source.file, communityRoot = context.paths.communityHomeDirRoot)
              val dirPrefix = dir.toString().length + 1
              val filter = source.filter
              if (filter == null) {
                copyDir(sourceDir = dir, targetDir = rootDir, overwrite = true)
              }
              else {
                copyDir(
                  sourceDir = dir,
                  targetDir = rootDir,
                  fileFilter = { filter(it.invariantSeparatorsPathString.substring(dirPrefix)) },
                )
              }
            }

            distEntries.add(
              CustomAssetEntry(
                path = source.file,
                hash = lazySource.precomputedHash,
                relativeOutputFile = customAsset.relativePath,
                distributionPath = rootDir,
              )
            )
          }

          is CustomAssetShimSource -> {
            if (runCustomAssetShimTasks && write) {
              distEntries.addAll(source.task(pluginDir, context))
            }
          }

          is FileSource -> {
            val targetFile = rootDir.resolve(source.relativePath)
            if (write) {
              copyFile(file = source.file, target = targetFile, overwrite = true)
            }
            distEntries.add(
              CustomAssetEntry(
                path = targetFile,
                hash = lazySource.precomputedHash,
                relativeOutputFile = resolveRelativeOutputFile(customAsset.relativePath, source.relativePath),
              )
            )
          }

          else -> throw UnsupportedOperationException("Not supported source for custom plugin platform-specific assets, got $source for $customAsset")
        }
      }
    }
  }
  return distEntries
}

private fun resolveRelativeOutputFile(rootRelativePath: String?, sourceRelativePath: String): String {
  return rootRelativePath?.let { "$it/$sourceRelativePath" } ?: sourceRelativePath
}
