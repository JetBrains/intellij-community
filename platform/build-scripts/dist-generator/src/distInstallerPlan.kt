// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.collectCoScramblePluginLayouts
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.TreeMap
import java.util.TreeSet

/**
 * The ZKM facts of a half whose products scramble their jars with ZKM. The scramble tool of the build scripts owns them.
 */
@ApiStatus.Internal
interface DistZkmSupport {
  /**
   * The names of the jars in `lib/` that the platform run scrambles when the home has them, in the order of the run.
   * [contentModulesToScramble] are `ProductProperties.contentModulesToScramble` with the product modules that the
   * layout marks for scrambling.
   */
  fun platformJarNamesToScramble(contentModulesToScramble: Collection<String>): List<String>
}

/**
 * The ZKM runs of the installers of a product that scrambles with ZKM. Every jar path is relative to the home, and every
 * script file is a label.
 *
 * The plan states them as `installer_zkm`. The installer targets declare one platform run and one run for each plugin of
 * [plugins].
 */
internal data class InstallerZkmPlan(
  /** The jars of `lib/` that the platform run scrambles, first in its `open` statement. */
  @JvmField val platformJars: List<String>,
  /** The jars of the bundled plugins that scramble with the platform, last in the `open` statement of the platform run. */
  @JvmField val coScrambleJars: List<String>,
  /** The script stub of the platform run: `alternativeScrambleStubPath`, else the default stub of the build scripts. */
  @JvmField val scriptStub: String,
  /** The `coScrambleZkmScriptInclude` files of the plugins that scramble with the platform, in their order. */
  @JvmField val coScrambleScriptIncludes: List<String>,
  /** The bundled and the published plugins with a run of their own, keyed by main module and sorted. */
  @JvmField val plugins: Map<String, InstallerZkmPlugin>,
)

/** One plugin with a ZKM run of its own. */
internal data class InstallerZkmPlugin(
  /** The plugin directory. */
  @JvmField val directory: String,
  /** The jars that the run scrambles. */
  @JvmField val jars: List<String>,
  /**
   * The script stub of the run: `zkmScriptStub` of the layout, else `plugins/<directory>/build/script.zkm.stub` as
   * `scramblePlugin` takes it. `null` when no such file exists.
   */
  @JvmField val scriptStub: String?,
  /** The main modules of `scrambleClasspathPlugin`, whose jars join the classpath of the run. */
  @JvmField val classpathPlugins: List<String>,
  /** Whether the home holds the plugin. Else the installers publish it. */
  @JvmField val bundled: Boolean,
  /** The classes of a jar that the run does not scramble (`scrambleSkip`), in their order. */
  @JvmField val scrambleSkip: List<InstallerZkmSkip> = emptyList(),
  /** The file names of the jars that the classpath of the run leaves out (`excludeFromScrambleClasspath`). */
  @JvmField val classpathExclusions: List<String> = emptyList(),
)

/** A `skip` element of the `open` statement of a plugin run: the classes [classFilter] of the jar [jar], relative to the home. */
internal data class InstallerZkmSkip(@JvmField val jar: String, @JvmField val classFilter: String)

/**
 * The ZKM runs of an installer product, as `ZkmScrambleTool` of the build scripts runs them.
 *
 * The platform run scrambles each jar of [DistZkmSupport.platformJarNamesToScramble] that a module or a project library of
 * [layout] places in `lib/`, as the run takes each such jar that exists. Then it scrambles the jars of the bundled plugins
 * that scramble with the platform, see [collectCoScramblePluginLayouts]. Each other bundled or published plugin with
 * `pathsToScramble` gets a run of its own, as `scrambleAlreadyLaidOutPlugins` gives it. A published plugin never
 * scrambles with the platform, as `validateCoScramblePluginsAreNotPublished` states. [communityRoot] resolves the
 * community-relative paths of a layout, [projectRoot] resolves the default script stub of a plugin, and [label] gives the
 * label of a checkout file.
 */
internal fun installerZkmPlan(
  product: String,
  properties: ProductProperties,
  zkm: DistZkmSupport,
  contentModulesToScramble: Collection<String>,
  layout: PlatformLayout,
  bundledPluginLayouts: Collection<PluginLayout>,
  publishedPluginLayouts: Collection<PluginLayout>,
  communityRoot: Path,
  projectRoot: Path,
  label: (Path) -> String,
): InstallerZkmPlan {
  val libJars = layout.includedModules.mapTo(HashSet()) { it.relativeOutputFile }
  layout.getIncludedProjectLibraries().mapNotNullTo(libJars) { it.outPath }
  val platformJars = zkm.platformJarNamesToScramble(contentModulesToScramble).filter { it in libJars }.map { "lib/$it" }
  val coScramblePlugins = collectCoScramblePluginLayouts(bundledPluginLayouts).filter { it.scrambleWithPlatform }
  val coScrambleJars = coScramblePlugins.asSequence()
    .flatMap { plugin -> plugin.pathsToScramble.map { "plugins/${plugin.directoryName}/$it" } }
    .distinct()
    .toList()
  val coScrambleScriptIncludes = coScramblePlugins.asSequence()
    .mapNotNull { it.coScrambleZkmScriptInclude }
    .distinct()
    .map { label(communityRoot.resolve(it).normalize()) }
    .toList()
  publishedPluginLayouts.firstOrNull { it.scrambleWithPlatform }?.let {
    error("$product: the installers publish '${it.mainModule}', which scrambles with the platform. A published zip of it would hold unscrambled jars.")
  }
  val plugins = TreeMap<String, InstallerZkmPlugin>()
  val runs = bundledPluginLayouts.asSequence().map { it to true } + publishedPluginLayouts.asSequence().map { it to false }
  for ((plugin, bundled) in runs) {
    if (plugin.scrambleWithPlatform || plugin.pathsToScramble.isEmpty()) {
      continue
    }
    val classpathPlugins = plugin.scrambleClasspathPlugins.map { entry ->
      check(entry.relativePath == null) {
        "$product: '${plugin.mainModule}' takes '${entry.relativePath}' of '${entry.pluginMainModuleName}' into its ZKM classpath, and the plan states only whole plugins"
      }
      entry.pluginMainModuleName
    }
    val run = InstallerZkmPlugin(
      directory = plugin.directoryName,
      jars = plugin.pathsToScramble.map { "plugins/${plugin.directoryName}/$it" },
      scriptStub = pluginScriptStub(plugin, communityRoot, projectRoot)?.let(label),
      classpathPlugins = classpathPlugins,
      bundled = bundled,
      scrambleSkip = plugin.scrambleSkipStatements.map { (jar, classFilter) ->
        InstallerZkmSkip(jar = "plugins/${plugin.directoryName}/$jar", classFilter = classFilter)
      },
      classpathExclusions = plugin.scrambleClasspathExclusions.toList(),
    )
    val other = plugins.putIfAbsent(plugin.mainModule, run)
    check(other == null || other == run) {
      "$product: two layouts of '${plugin.mainModule}' scramble differently, $other and $run. One ZKM run cannot state both."
    }
  }
  return InstallerZkmPlan(
    platformJars = platformJars,
    coScrambleJars = coScrambleJars,
    scriptStub = label(properties.alternativeScrambleStubPath ?: communityRoot.resolve(DEFAULT_PLATFORM_SCRIPT_STUB).normalize()),
    coScrambleScriptIncludes = coScrambleScriptIncludes,
    plugins = plugins,
  )
}

/** The script stub of the run of [plugin], or `null` when the default stub does not exist, see [InstallerZkmPlugin.scriptStub]. */
private fun pluginScriptStub(plugin: PluginLayout, communityRoot: Path, projectRoot: Path): Path? {
  plugin.zkmScriptStub?.let { return communityRoot.resolve(it).normalize() }
  return projectRoot.resolve("plugins/${plugin.directoryName}/build/script.zkm.stub").takeIf { Files.isRegularFile(it) }
}

/** The script stub of the platform run without `alternativeScrambleStubPath`, relative to the community root, as `scramblePlatform` states it. */
private const val DEFAULT_PLATFORM_SCRIPT_STUB = "../build/conf/script.zkm.stub"

/**
 * The published plugins of an installer product whose component is one label per host platform. Each list is sorted.
 *
 * The plan states them as `installer_per_platform_plugins` and `installer_host_variant_plugins`. Each other published
 * plugin has one zip for every platform.
 */
internal data class InstallerPluginZips(
  /**
   * The plugins that the build scripts publish once per target platform: the version of each zip names its platform. The
   * installer index has a pool of each platform of the component.
   */
  @JvmField val perPlatform: List<String>,
  /**
   * The plugins that the build scripts publish as one zip for every platform or for one OS. No component has that
   * content, so the installers publish the variant of the host platform.
   */
  @JvmField val hostVariant: List<String>,
  /**
   * The label of the published variant of each plugin that has one, keyed by main module and sorted, see
   * [DistPluginRequest.published]. For a plugin of [perPlatform], the installers publish that marketplace layout as one
   * more zip. For each other plugin, it is the layout without its platform content and the only zip, so [hostVariant]
   * leaves the plugin out.
   */
  @JvmField val neutral: Map<String, String> = emptyMap(),
)

/**
 * Sorts the published plugins of [platformComponents] by their zips, see [InstallerPluginZips].
 *
 * A plugin is per platform when the build scripts publish each layout of [publishedPluginLayouts] for one OS and one
 * architecture, as `satisfiesOsArchRestrictions` of `nonBundledPluginBuilder.kt` states. The marketplace layout beside
 * such layouts does not count: the component of the plugin holds the per-platform layouts, see `devModePluginCandidates`.
 * Each other plugin of [platformComponents] is a host variant plugin. Its zip is for every platform or for one OS.
 * [publishedComponents] holds the label of the published variant of a plugin of [platformComponents], see
 * [InstallerPluginZips.neutral].
 */
internal fun installerPluginZips(
  publishedPluginLayouts: Collection<PluginLayout>,
  platformComponents: Set<String>,
  publishedComponents: Map<String, String> = emptyMap(),
): InstallerPluginZips {
  val perPlatform = TreeSet<String>()
  val hostVariant = TreeSet<String>()
  for ((mainModule, layouts) in publishedPluginLayouts.groupBy { it.mainModule }) {
    if (mainModule !in platformComponents) {
      continue
    }
    val platformLayouts = layouts.filter { it.bundlingRestrictions != PluginBundlingRestrictions.MARKETPLACE }
    if (platformLayouts.isNotEmpty() &&
        platformLayouts.all { it.bundlingRestrictions.supportedOs.size == 1 && it.bundlingRestrictions.supportedArch.size == 1 }) {
      perPlatform.add(mainModule)
    }
    else {
      hostVariant.add(mainModule)
    }
  }
  val neutral = TreeMap(publishedComponents)
  val withoutComponent = neutral.keys.filter { it !in perPlatform && it !in hostVariant }
  check(withoutComponent.isEmpty()) {
    "The published variants of $withoutComponent have no per-platform component, so no installer publishes them"
  }
  hostVariant.removeAll(neutral.keys)
  return InstallerPluginZips(
    perPlatform = java.util.List.copyOf(perPlatform),
    hostVariant = java.util.List.copyOf(hostVariant),
    neutral = Collections.unmodifiableMap(neutral),
  )
}

/**
 * The plan fields `installer_zkm`, `installer_per_platform_plugins`, `installer_host_variant_plugins` and
 * `installer_neutral_plugins`, each line after [indent]. A product without a published variant states no
 * `installer_neutral_plugins`.
 */
internal fun renderInstallerPlanFields(zkm: InstallerZkmPlan?, zips: InstallerPluginZips?, indent: String): String = buildString {
  fun appendList(prefix: String, items: List<String>, itemIndent: String) {
    if (items.isEmpty()) {
      append(prefix).append("[]")
      return
    }
    append(prefix).append("[\n")
    for (item in items) {
      append(itemIndent).append("    ").append(quoteStarlarkString(item)).append(",\n")
    }
    append(itemIndent).append("]")
  }
  if (zkm != null) {
    // The installer targets declare the ZKM runs from these facts.
    append(indent).append("installer_zkm = struct(\n")
    appendList("$indent    platform_jars = ", zkm.platformJars, "$indent    ")
    append(",\n")
    appendList("$indent    co_scramble_jars = ", zkm.coScrambleJars, "$indent    ")
    append(",\n")
    append(indent).append("    script_stub = ").append(quoteStarlarkString(zkm.scriptStub)).append(",\n")
    appendList("$indent    co_scramble_script_includes = ", zkm.coScrambleScriptIncludes, "$indent    ")
    append(",\n")
    if (zkm.plugins.isEmpty()) {
      append(indent).append("    plugins = {},\n")
    }
    else {
      append(indent).append("    plugins = {\n")
      for ((mainModule, plugin) in zkm.plugins) {
        append(indent).append("        ").append(quoteStarlarkString(mainModule)).append(": struct(\n")
        append(indent).append("            directory = ").append(quoteStarlarkString(plugin.directory)).append(",\n")
        appendList("$indent            jars = ", plugin.jars, "$indent            ")
        append(",\n")
        append(indent).append("            script_stub = ").append(plugin.scriptStub?.let(::quoteStarlarkString) ?: "None").append(",\n")
        appendList("$indent            classpath_plugins = ", plugin.classpathPlugins, "$indent            ")
        append(",\n")
        append(indent).append("            bundled = ").append(if (plugin.bundled) "True" else "False").append(",\n")
        if (plugin.scrambleSkip.isEmpty()) {
          append(indent).append("            scramble_skip = [],\n")
        }
        else {
          append(indent).append("            scramble_skip = [\n")
          for (skip in plugin.scrambleSkip) {
            append(indent).append("                struct(jar = ").append(quoteStarlarkString(skip.jar))
              .append(", class_filter = ").append(quoteStarlarkString(skip.classFilter)).append("),\n")
          }
          append(indent).append("            ],\n")
        }
        appendList("$indent            classpath_exclusions = ", plugin.classpathExclusions, "$indent            ")
        append(",\n")
        append(indent).append("        ),\n")
      }
      append(indent).append("    },\n")
    }
    append(indent).append("),\n")
  }
  if (zips != null) {
    // The installer index takes a pool of each platform, or the pool of the host platform, for these published plugins.
    appendList("${indent}installer_per_platform_plugins = ", zips.perPlatform, indent)
    append(",\n")
    appendList("${indent}installer_host_variant_plugins = ", zips.hostVariant, indent)
    append(",\n")
    if (zips.neutral.isNotEmpty()) {
      // The installer index takes the pool of each published variant beside the pools of its platforms.
      append(indent).append("installer_neutral_plugins = {\n")
      for ((mainModule, label) in zips.neutral) {
        append(indent).append("    ").append(quoteStarlarkString(mainModule)).append(": ").append(quoteStarlarkString(label)).append(",\n")
      }
      append(indent).append("},\n")
    }
  }
}
