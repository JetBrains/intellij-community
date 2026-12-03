// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.classPath.PluginBuildDescriptor
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.impl.ModuleItem
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import java.io.File
import java.nio.file.Path
import java.util.TreeMap

/**
 * Implement this interface and pass the implementation to [ProprietaryBuildTools] constructor to support scrambling the product JAR files.
 */
interface ScrambleTool {
  /**
   * @return list of modules used by the tool which needs to be compiled before [scramble] method is invoked
   */
  val additionalModulesToCompile: List<String>

  /**
   * Scramble [PluginLayout.mainJarName] in "[BuildPaths.distAllDir]/lib" directory.
   *
   * [coScrambleEntries] are extra plugin jars (already laid out under their plugin target dirs)
   * that must be scrambled in the same ZKM run as the platform — see [PluginLayout.scrambleWithPlatform].
   * Cross-plugin/platform references then share one consistent renaming.
   *
   * [classpathDirs] are extra directories whose jar entries must be on the ZKM classpath
   * (for resolving cross-plugin references during trim/obfuscate). Typically the `lib/modules`
   * subdir of every bundled plugin laid out before this run.
   */
  fun scramble(
    platformLayout: PlatformLayout,
    platformContent: List<DistributionFileEntry>,
    coScrambleEntries: List<CoScrambleEntry>,
    classpathDirs: List<Path>,
    context: BuildContext,
  )

  /**
   * One plugin jar to be scrambled together with the platform.
   *
   * - [jarFile] absolute path of the jar (under the plugin's target dir, e.g.
   *   `dist.all/plugins/<dir>/lib/modules/<name>.jar`). The same path is used for the scrambled output.
   * - [pluginLayout] the originating plugin's layout (for descriptor-cache update + reporting).
   * - [pluginDir] the plugin's target dir (`dist.all/plugins/<dir>`) — used to scope the per-plugin
   *   descriptor cache.
   */
  class CoScrambleEntry(
    @JvmField val jarFile: Path,
    @JvmField val pluginLayout: PluginLayout,
    @JvmField val pluginDir: Path,
  )

  fun scramblePlugin(request: PluginScrambleRequest, context: BuildContext)

  /**
   * Scrambles in place the jars of the staged IDE home [StagedHomeScrambleRequest.home].
   *
   * One ZKM run scrambles the platform jars and the jars of the co-scramble plugins, as [scramble] does. Then one ZKM run
   * scrambles each bundled plugin that has its own [PluginLayout.pathsToScramble], as [scramblePlugin] does. The
   * classpath of each run is every jar of the home.
   *
   * Returns the paths of the changed jars, relative to the home, with `/` as the separator. The list is empty when the build
   * skips the scrambling step.
   */
  fun scrambleStagedHome(request: StagedHomeScrambleRequest, context: BuildContext): List<String>

  /**
   * Scrambles in place the jars of the staged plugin directory [StagedPluginScrambleRequest.plugin], as [scramblePlugin] does.
   *
   * Use it for a plugin to publish. Call it after [scrambleStagedHome], because the classpath holds the scrambled
   * platform jars of the home.
   *
   * Returns the paths of the changed jars, relative to the plugin directory, with `/` as the separator. The list is empty
   * when the build skips the scrambling step.
   */
  fun scrambleStagedPlugin(request: StagedPluginScrambleRequest, context: BuildContext): List<String>

  /**
   * Returns list of module names which cannot be included in the product without scrambling.
   */
  val namesOfModulesRequiredToBeScrambled: List<String>

  fun validatePlatformLayout(modules: Collection<ModuleItem>, context: BuildContext)
}

@ApiStatus.Internal
class PluginScrambleRequest(
  @JvmField val currentDescriptor: PluginBuildDescriptor,
  @JvmField val laidOutPlugins: Collection<PluginBuildResult>,
  @JvmField val platformLayout: PlatformLayout,
  @JvmField val platformContent: List<DistributionFileEntry>,
)

/**
 * A plugin whose files are already in the directory [dir], for example `<home>/plugins/<directoryName>`.
 */
@ApiStatus.Internal
class StagedPlugin(
  @JvmField val layout: PluginLayout,
  @JvmField val dir: Path,
)

/**
 * A jar of a staged home.
 *
 * [relativePath] is the path relative to the home, with `/` as the separator. [ownerModules] are the modules whose output
 * the jar holds.
 */
@ApiStatus.Internal
class StagedHomeJar(
  @JvmField val relativePath: String,
  @JvmField val ownerModules: List<String>,
)

/**
 * The input of [ScrambleTool.scrambleStagedHome].
 *
 * - [home] is the directory that holds `lib` and `plugins`.
 * - [platformLayout] and the layouts of [bundledPlugins] name the jars to scramble.
 * - [jars] are the jars of the home with their owner modules, see [collectStagedHomeJars]. The run checks with them
 *   that each module that must be scrambled is in a scrambled jar.
 */
@ApiStatus.Internal
class StagedHomeScrambleRequest(
  @JvmField val home: Path,
  @JvmField val platformLayout: PlatformLayout,
  @JvmField val bundledPlugins: List<StagedPlugin>,
  @JvmField val jars: List<StagedHomeJar>,
)

/**
 * The input of [ScrambleTool.scrambleStagedPlugin].
 *
 * - [plugin] is the staged plugin to scramble.
 * - [home] is the staged home after [ScrambleTool.scrambleStagedHome]. Its jars are the classpath.
 * - [classpathPlugins] are the staged plugins that [PluginLayout.scrambleClasspathPlugins] of the plugin names.
 */
@ApiStatus.Internal
class StagedPluginScrambleRequest(
  @JvmField val plugin: StagedPlugin,
  @JvmField val home: Path,
  @JvmField val classpathPlugins: List<StagedPlugin>,
  @JvmField val platformLayout: PlatformLayout,
)

/**
 * Returns the jars under [distRoot] of the content report of a build, with their owner modules.
 *
 * Pass the platform entries and the bundled plugins of a build with [BuildOptions.planOnlyPackaging], and the
 * distribution directory of that build as [distRoot]. The relative paths of the result are then the paths in a staged home.
 */
@ApiStatus.Internal
fun collectStagedHomeJars(
  distRoot: Path,
  platform: List<DistributionFileEntry>,
  bundledPlugins: List<PluginBuildResult>,
): List<StagedHomeJar> {
  val jarToOwners = TreeMap<String, LinkedHashSet<String>>()
  val entries = platform.asSequence() + bundledPlugins.asSequence().flatMap { it.distribution }
  for (entry in entries) {
    val file = entry.path
    if (!file.startsWith(distRoot) || !file.fileName.toString().endsWith(".jar")) {
      continue
    }

    val owners = jarToOwners.computeIfAbsent(distRoot.relativize(file).toString().replace(File.separatorChar, '/')) { LinkedHashSet() }
    if (entry is ModuleOutputEntry) {
      owners.add(entry.owner.moduleName)
    }
  }
  return jarToOwners.map { (relativePath, owners) -> StagedHomeJar(relativePath = relativePath, ownerModules = owners.toList()) }
}
