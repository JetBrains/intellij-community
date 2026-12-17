// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplaceJavaStaticMethodWithKotlinAnalog", "DestructuringDeclaration")

package org.jetbrains.intellij.build.classPath

import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.BufferExposingByteArrayOutputStream
import com.intellij.platform.util.putMoreLikelyPluginJarsFirst
import org.jdom.Element
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.ContentModuleFilter
import org.jetbrains.intellij.build.DescriptorSearchPass
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLATFORM_LOADER_JAR
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.UTIL_8_JAR
import org.jetbrains.intellij.build.UTIL_JAR
import org.jetbrains.intellij.build.getUnprocessedPluginXmlContent
import org.jetbrains.intellij.build.readDescriptor
import org.jetbrains.intellij.build.impl.DescriptorCacheContainer
import org.jetbrains.intellij.build.impl.IncludeAllContentModuleFilter
import org.jetbrains.intellij.build.impl.ModuleIncludeReasons
import org.jetbrains.intellij.build.impl.ModuleItem
import org.jetbrains.intellij.build.impl.PRODUCT_DESCRIPTOR_META_PATH
import org.jetbrains.intellij.build.impl.PlatformJarNames
import org.jetbrains.intellij.build.impl.PlatformJarNames.PLATFORM_CORE_NIO_FS
import org.jetbrains.intellij.build.impl.PlatformJarNames.PRODUCT_BACKEND_JAR
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.ProjectLibraryData
import org.jetbrains.intellij.build.impl.ScopedCachedDescriptorContainer
import org.jetbrains.intellij.build.impl.filterAndProcessContentModules
import org.jetbrains.intellij.build.impl.computeBundledPluginModulesForProduct
import org.jetbrains.intellij.build.impl.nameToJarFileName
import org.jetbrains.intellij.build.impl.projectStructureMapping.CustomAssetEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOwnedFileEntry
import org.jetbrains.intellij.build.io.readEntryFromZip
import org.jetbrains.intellij.build.isWindows
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Path
import java.util.TreeSet
import kotlin.io.path.invariantSeparatorsPathString

/**
 * [includeProductModules] keeps the jars that hold a product content module. The module system loads them, so a
 * launch leaves them out; a scramble classpath takes every jar of the platform.
 */
fun generateClassPathByLayoutReport(libDir: Path, entries: List<DistributionFileEntry>, skipNioFs: Boolean, includeProductModules: Boolean = false): Set<Path> {
  val classPath = LinkedHashSet<Path>()
  for (entry in entries) {
    if (!includeProductModules && entry is ModuleOwnedFileEntry && entry.owner?.reason == ModuleIncludeReasons.PRODUCT_MODULES) {
      continue
    }

    // exclude files like ext/platform-main.jar - if a file in lib, take only direct children in an account
    if ((entry.relativeOutputFile ?: "").contains('/') && !(entry is ModuleOutputEntry && entry.reason == ModuleIncludeReasons.PRODUCT_EMBEDDED_MODULES)) {
      continue
    }

    if (entry is ModuleOutputEntry) {
      val moduleName = entry.owner.moduleName
      if (moduleName.startsWith("intellij.platform.unitTestMode")) {
        continue
      }
      if (skipNioFs && moduleName == "intellij.platform.core.nio.fs") {
        continue
      }
      val fileName = entry.relativeOutputFile
      if (fileName == PlatformJarNames.TEST_FRAMEWORK_JAR) {
        continue
      }
    }

    val file = entry.path
    val parent = file.parent
    if (parent == libDir) {
      val fileName = file.fileName.toString()
      if (fileName == PlatformJarNames.TEST_FRAMEWORK_JAR) {
        continue
      }

      // This code excludes `PLATFORM_CORE_NIO_FS` because this JAR is supposed to be loaded with the boot classloader.
      // Without this code, it's possible that classes from nio-fs.jar are loaded twice, leading to sporadic `ClassCastException`.
      // nio-fs.jar added via -Xbootclasspath/a
      if (skipNioFs && fileName == PLATFORM_CORE_NIO_FS) {
        continue
      }
    }

    classPath.add(file)
  }

  val result = LinkedHashSet<Path>(classPath.size + 4)
  // add first - should be listed first
  CORE_CLASSPATH_LEADING_JARS.asSequence().map(libDir::resolve).filterTo(result, classPath::contains)
  // sorted to ensure stable performance results
  result.addAll(if (isWindows) classPath.sortedBy(Path::toString) else classPath.sorted())
  return result
}

/**
 * Which of [externallyPackedJars] belong on the core classpath, decided from the layout instead of from packed entries.
 *
 * A split distribution fragment hands these jars to another producer, so it neither packs them nor resolves the
 * modules in them. `dist_platform_payload` derives the core classpath of these jars in Bazel. The distribution
 * plan generator calls this function over the source layout of each product and fails when the two answers differ.
 * The core classpath has to stay complete: it is what `PreBuiltDevMain` starts the IDE with.
 *
 * The rule is [generateClassPathByLayoutReport]'s, read off the layout rather than off the entries it never produced.
 * Every entry such a jar can hold - the module output, and the libraries merged into it - is a `ModuleOwnedFileEntry`
 * owned by one of the jar's [ModuleItem]s (`JarPackager.packLibFilesIntoModuleJar`), and that function skips exactly
 * the ones whose owner is included as [ModuleIncludeReasons.PRODUCT_MODULES]: a content module is loaded by the module
 * system, not from the classpath. So a jar is on the classpath when some module in it is there for another reason -
 * `intellij.libraries.asm` is an ordinary platform dependency as well as a content module, `intellij.charts` is not.
 *
 * A destination is the whole `lib/`-relative path, and a jar under a subdirectory of `lib/` stays off the classpath,
 * for the reason [generateClassPathByLayoutReport] states: only a direct child of `lib/` is on it.
 *
 * A change to this has to be made in [generateClassPathByLayoutReport] too, and the composed distribution's
 * `core-classpath.txt` is what proves the two agree.
 */
@ApiStatus.Internal
fun contentModuleJarCoreClasspathEntries(
  libDir: Path,
  includedModules: Collection<ModuleItem>,
  externallyPackedJars: Set<String>,
  skipNioFs: Boolean,
): Set<Path> {
  if (externallyPackedJars.isEmpty()) {
    return emptySet()
  }

  val result = LinkedHashSet<Path>()
  for (item in includedModules) {
    val jarName = item.relativeOutputFile
    if (!externallyPackedJars.contains(jarName) || item.reason == ModuleIncludeReasons.PRODUCT_MODULES) {
      continue
    }
    // The nested-destination rule of `generateClassPathByLayoutReport`: the platform classloader takes only the direct
    // children of `lib/`, so a jar under a subdirectory of it is not on the core classpath. This is what keeps
    // `ext/platform-main.jar` and the two `frontend-split` jars off it now that another producer packs them.
    if (jarName.contains('/') && item.reason != ModuleIncludeReasons.PRODUCT_EMBEDDED_MODULES) {
      continue
    }
    // The two module-name exclusions of `generateClassPathByLayoutReport`. Neither module owns a content-module jar
    // today; they are here so that the two copies of the rule stay comparable line by line.
    if (item.moduleName.startsWith("intellij.platform.unitTestMode") ||
        (skipNioFs && item.moduleName == "intellij.platform.core.nio.fs")) {
      continue
    }
    result.add(libDir.resolve(jarName))
  }
  return result
}

/**
 * The core classpath of a split distribution of the platform [layout], as `lib/`-relative names in bytewise order.
 *
 * `dist_platform_payload` derives the same list in Bazel: every packed direct child of `lib/` that the module system
 * does not load. Here the module jars come from [contentModuleJarCoreClasspathEntries] over every module jar of
 * [layout]. A jar with project libraries and no module is on the list when it is a direct child of `lib/`, as in
 * [generateClassPathByLayoutReport]. The plan generator checks the Bazel derivation against this function, see decision 2026-09-30-the-core-classpath-is-derived-from-the-loading-rule.
 *
 * The list keeps `nio-fs.jar`. [launchBootClassPathJarNames] removes it for a launch with the multi-routing file system.
 */
@ApiStatus.Internal
fun splitDistributionCoreClassPathJarNames(layout: PlatformLayout): List<String> {
  val moduleDestinations = layout.includedModules.mapTo(HashSet()) { it.relativeOutputFile }
  val libDir = Path.of("lib")
  val result = TreeSet<String>()
  contentModuleJarCoreClasspathEntries(
    libDir = libDir,
    includedModules = layout.includedModules,
    externallyPackedJars = moduleDestinations,
    skipNioFs = false,
  ).mapTo(result) { libDir.relativize(it).invariantSeparatorsPathString }
  for (library in layout.getIncludedProjectLibraries()) {
    val destination = platformLibraryJarDestination(library)
    if ('/' !in destination && destination !in moduleDestinations) {
      result.add(destination)
    }
  }
  return result.toList()
}

/**
 * The destination within `lib/` where `JarPackager` writes the project library [library] of a platform layout. It is the
 * stated jar, or the library name as [nameToJarFileName] spells it, in the stated directory. See
 * `computeProjectLibrariesSources`.
 */
@ApiStatus.Internal
fun platformLibraryJarDestination(library: ProjectLibraryData): String {
  val outPath = library.outPath
  val jarName = nameToJarFileName(library.libraryName)
  return when {
    outPath == null -> jarName
    outPath.endsWith(".jar") -> outPath
    else -> "$outPath/$jarName"
  }
}

/**
 * The `bootClassPathJarNames` of a classic-loader launch whose core classpath holds the `lib/` jars
 * [coreClassPathJarNames].
 *
 * The result is what [generateClassPathByLayoutReport] gives for these jars. It has no `nio-fs.jar` when [skipNioFs] is
 * set. The leading jars come first, then the other names in sorted order. The tool `product-files` applies the same rule
 * to the core classpath of the distribution, and `DistProductLaunchModelTest` compares the two.
 */
@ApiStatus.Internal
fun launchBootClassPathJarNames(coreClassPathJarNames: Collection<String>, skipNioFs: Boolean): List<String> {
  val libDir = Path.of("lib")
  val entries = coreClassPathJarNames.map { CustomAssetEntry(path = libDir.resolve(it), hash = 0, relativeOutputFile = it) }
  return generateClassPathByLayoutReport(libDir = libDir, entries = entries, skipNioFs = skipNioFs).map {
    libDir.relativize(it).invariantSeparatorsPathString
  }
}

/**
 * The bundled plugins of [productProperties] that set `use-idea-classloader`, sorted. [generateCoreClasspathFromPlugins]
 * puts the jars of such a plugin on the boot class path of a classic-loader launch. The source descriptors decide.
 */
@ApiStatus.Internal
fun bundledPluginsWithIdeaClassloader(productProperties: ProductProperties, outputProvider: ModuleOutputProvider): List<String> {
  return computeBundledPluginModulesForProduct(productProperties, outputProvider).filter { mainModule ->
    getEmbeddedContentModulesOfPluginsWithUseIdeaClassloader(
      pluginMainModule = mainModule,
      cacheContainer = null,
      outputProvider = outputProvider,
      contentModuleFilter = IncludeAllContentModuleFilter,
      sourceOnly = true,
    ).isNotEmpty()
  }.sorted()
}

/** The `lib/` jars the core classpath lists before everything else, in this order. */
private val CORE_CLASSPATH_LEADING_JARS: List<String> = listOf(PLATFORM_LOADER_JAR, UTIL_8_JAR, UTIL_JAR, PRODUCT_BACKEND_JAR)

/**
 * Provides a set of paths that should be included in the core classpath.
 * This generation is based on the plugins' distribution,
 * so we would like to include all distribution entities of **embedded** modules (and their libraries) from plugins marked with `use-idea-classloader`.
 */
internal fun generateCoreClasspathFromPlugins(
  platformLayout: PlatformLayout,
  pluginBuildResults: List<PluginBuildResult>,
  context: BuildContext,
): Set<Path> {
  val classPathResult = LinkedHashSet<Path>()
  for (buildResult in pluginBuildResults) {
    val cacheContainer = platformLayout.descriptorCacheContainer.forPlugin(buildResult.dir)
    val classPathModules = getEmbeddedContentModulesOfPluginsWithUseIdeaClassloader(buildResult.mainModule, cacheContainer, context)
    for (distributionEntry in buildResult.distribution) {
      if (distributionEntry is ModuleOwnedFileEntry && distributionEntry.owner?.moduleName in classPathModules) {
        classPathResult.add(distributionEntry.path)
      }
    }
  }
  return classPathResult
}

/**
 * Provides a set of content modules ("embedded" ones) and the module of the plugin itself, if it uses `use-idea-classloader`.
 * These modules should be included in the core classpath, also their libraries should be treated as platform libraries.
 */
internal fun getEmbeddedContentModulesOfPluginsWithUseIdeaClassloader(
  pluginMainModule: String,
  cacheContainer: ScopedCachedDescriptorContainer?,
  context: BuildContext,
): Set<String> {
  return getEmbeddedContentModulesOfPluginsWithUseIdeaClassloader(
    pluginMainModule, cacheContainer, context.outputProvider, context.getContentModuleFilter(), sourceOnly = false,
  )
}

internal fun getEmbeddedContentModulesOfPluginsWithUseIdeaClassloader(
  pluginMainModule: String,
  cacheContainer: ScopedCachedDescriptorContainer?,
  outputProvider: ModuleOutputProvider,
  contentModuleFilter: ContentModuleFilter,
  sourceOnly: Boolean,
): Set<String> {
  // the main module of a synthetic test plugin is not in the project: the cache holds its patched descriptor
  val pluginXmlBytes = cacheContainer?.getCachedFileData(PLUGIN_XML_RELATIVE_PATH) ?: run {
    val pluginModule = outputProvider.findRequiredModule(pluginMainModule)
    if (sourceOnly) {
      requireNotNull(readDescriptor(pluginModule, PLUGIN_XML_RELATIVE_PATH, outputProvider, DescriptorSearchPass.PRODUCTION_SOURCES)) {
        "Cannot find the source plugin descriptor in $pluginMainModule"
      }
    }
    else {
      getUnprocessedPluginXmlContent(pluginModule, outputProvider)
    }
  }
  val pluginXmlContent = pluginXmlBytes.decodeToString()
  val rootElement = JDOMUtil.load(pluginXmlContent)
  if (rootElement.getAttribute("use-idea-classloader")?.value?.toBoolean() != true) {
    return emptySet()
  }

  val embeddedModules = LinkedHashSet<String>()
  embeddedModules.add(pluginMainModule)
  filterAndProcessContentModules(rootElement, pluginMainModule, contentModuleFilter) { _, moduleName, loadingRule, _ ->
    if (loadingRule == "embedded") {
      embeddedModules.add(moduleName)
    }
  }
  return embeddedModules
}

/** Describe a built plugin distribution */
@ApiStatus.Internal
data class PluginBuildResult(
  /** Name of JPS module containing `plugin.xml` file */
  @JvmField val mainModule: String,
  /** Path to the directory where the plugin distribution is built */
  @JvmField val dir: Path,
  @JvmField val os: OsFamily?,
  @JvmField val arch: JvmArchitecture?,
  @JvmField val distribution: Collection<DistributionFileEntry>,
  /**
   * The mode of each regular file in [dir] that has a mode other than `0644`, keyed by the path relative to [dir] with `/` as the separator.
   * Only a plugin that the `ij_plugin` Bazel rule builds fills it, from the `file-attributes.txt` file of the rule.
   */
  @JvmField val fileModes: Map<String, Int> = emptyMap(),
)

/**
 * Describes a built plugin distribution and includes the information about the original layout.
 * Since plugins built by Bazel won't have [PluginLayout] instance, [PluginBuildResult] should be used instead where possible.
 */
@ApiStatus.Internal
data class PluginBuildDescriptor(
  @JvmField val layout: PluginLayout,
  @JvmField val buildResult: PluginBuildResult,
)

/**
 * Writes everything in `plugin-classpath.txt` that precedes the plugin count: the format version and the product descriptor.
 *
 * The count is not written here because it is not always known to whoever knows the descriptor. A split assembly
 * has the platform component produce this prefix while each plugin component produces only its own records, so the count
 * is the sum the composer arrives at once every component is in - see `writePluginClassPathCount`.
 */
@Suppress("BlockingMethodInNonBlockingContext")
internal fun writePluginClassPathPrefix(
  out: DataOutputStream,
  platformLayout: PlatformLayout,
  descriptorCacheContainer: DescriptorCacheContainer,
  context: BuildContext,
) {
  out.write(PLUGIN_CLASSPATH_FORMAT_VERSION)

  val mainPluginDescriptorContent = BufferExposingByteArrayOutputStream().use {
    JDOMUtil.write(createCachedProductDescriptor(platformLayout, descriptorCacheContainer.forPlatform(platformLayout), context), it)
    it
  }

  out.writeInt(mainPluginDescriptorContent.size())
  out.write(mainPluginDescriptorContent.internalBuffer, 0, mainPluginDescriptorContent.size())
}

/**
 * The first byte of `plugin-classpath.txt`. The reader is `com.intellij.ide.plugins.PluginDescriptorLoader`, and it
 * falls back to the plugin directory scan when the byte does not match.
 */
private const val PLUGIN_CLASSPATH_FORMAT_VERSION = 3

/** Writes the bundled plugin count, which separates the prefix written by [writePluginClassPathPrefix] from the per-plugin records. */
internal fun writePluginClassPathCount(out: DataOutputStream, pluginCount: Int) {
  out.writeShort(pluginCount)
}

/**
 * Fills the platform descriptor cache with the product content-module descriptors and returns the root element.
 *
 * A complete assembly and the runtime module repository fragment both need this cache before they write
 * `plugin-classpath.txt` or `modules/module-descriptors.*`.
 */
fun createCachedProductDescriptor(
  platformLayout: PlatformLayout,
  platformDescriptorCache: ScopedCachedDescriptorContainer,
  context: BuildContext,
): Element {
  val mainPluginDescriptor = requireNotNull(platformDescriptorCache.getCachedFileData(PRODUCT_DESCRIPTOR_META_PATH)) {
    "Cannot find core plugin descriptor (module=${context.productProperties.applicationInfoModule})"
  }.let { JDOMUtil.load(it) }

  val xIncludeResolver = XIncludeElementResolverImpl(
    searchPath = listOf(DescriptorSearchScope(
      modules = platformLayout.includedModules.mapTo(LinkedHashSet()) { it.moduleName },
      descriptorCache = platformDescriptorCache,
    )),
    context = descriptorResolveContext(context),
  )
  for (content in mainPluginDescriptor.getChildren("content")) {
    for (moduleElement in content.getChildren("module")) {
      resolveAndEmbedContentModuleDescriptor(
        moduleElement = moduleElement,
        descriptorCache = platformDescriptorCache,
        xIncludeResolver = xIncludeResolver,
        outputProvider = context.outputProvider,
      )
    }
  }

  return mainPluginDescriptor
}

@Suppress("BlockingMethodInNonBlockingContext")
internal fun generatePluginClassPath(
  pluginEntries: List<PluginBuildResult>,
  descriptorFileProvider: DescriptorCacheContainer,
  platformLayout: PlatformLayout,
  layoutsOfPluginsToScramble: Map<String, PluginLayout>,
  context: BuildContext,
): ByteArray {
  val byteOut = ByteArrayOutputStream()
  val out = DataOutputStream(byteOut)

  for (plugin in pluginEntries) {
    val pluginDir = plugin.dir

    val files = ArrayList<Path>(plugin.distribution.size)
    val uniqueGuard = HashSet<Path>()
    for (entry in plugin.distribution) {
      val relativeOutputFile = entry.relativeOutputFile
      if (relativeOutputFile != null && relativeOutputFile.contains('/')) {
        continue
      }

      val file = entry.path
      if (!uniqueGuard.add(file) || (entry is CustomAssetEntry && !file.toString().endsWith(".jar"))) {
        continue
      }
      files.add(file)
    }
    val pluginDescriptorContainer = descriptorFileProvider.forPlugin(pluginDir)
    var pluginDescriptorContent = requireNotNull(pluginDescriptorContainer.getCachedFileData(PLUGIN_XML_RELATIVE_PATH)) {
      "Cannot find plugin descriptor file $PLUGIN_XML_RELATIVE_PATH in $pluginDir (descriptorFileProvider=$descriptorFileProvider"
    }
    val rootElement = JDOMUtil.load(pluginDescriptorContent)

    val pluginLayout = layoutsOfPluginsToScramble[plugin.mainModule]
    if (pluginLayout != null) {
      require(pluginLayout.pathsToScramble.isNotEmpty()) {
        "Plugin layout for ${plugin.mainModule} does not contain any paths to scramble"
      }
      val platformDescriptorContainer = descriptorFileProvider.forPlatform(platformLayout)
      val xIncludeResolver = XIncludeElementResolverImpl(
        searchPath = listOf(
          DescriptorSearchScope(pluginLayout.includedModules.mapTo(LinkedHashSet()) { it.moduleName }, pluginDescriptorContainer),
          DescriptorSearchScope(platformLayout.includedModules.mapTo(LinkedHashSet()) { it.moduleName }, platformDescriptorContainer),
        ),
        context = descriptorResolveContext(context))

      embedContentModules(
        rootElement = rootElement,
        pluginLayout = pluginLayout,
        pluginDescriptorContainer = pluginDescriptorContainer,
        xIncludeResolver = xIncludeResolver,
        context = context,
      )
    }

    pluginDescriptorContent = ByteArrayOutputStream().use {
      JDOMUtil.write(rootElement, it)
      it
    }.toByteArray()

    writePluginClassPathEntry(out = out, orderedFiles = files, pluginDir = pluginDir, pluginDescriptorContent = pluginDescriptorContent)
  }

  out.close()
  return byteOut.toByteArray()
}

private fun writePluginClassPathEntry(
  out: DataOutputStream,
  orderedFiles: List<Path>,
  pluginDir: Path,
  pluginDescriptorContent: ByteArray,
) {
  writeOrderedPluginClassPathEntry(out, orderedFiles, pluginDir, pluginDescriptorContent)
}

private fun writeEntry(out: DataOutputStream, files: Collection<Path>, pluginDir: Path, pluginDescriptorContent: ByteArray) {
  writePluginClassPathEntryData(out, files, pluginDir, pluginDescriptorContent)
}

internal fun generatePluginClassPathFromPrebuiltPluginFiles(pluginEntries: List<Pair<Path, List<Path>>>): ByteArray {
  val byteOut = ByteArrayOutputStream()
  val out = DataOutputStream(byteOut)

  for ((pluginDir, entries) in pluginEntries) {
    val files = entries.toMutableList()
    if (files.size > 1) {
      // always sort
      putMoreLikelyPluginJarsFirst(pluginDirName = pluginDir.fileName.toString(), filesInLibUnderPluginDir = files)
    }

    // move a dir with "plugin.xml" to the top (it may not exist if for some reason the main module dir still being packed into JAR)
    writeEntry(out = out, files = files, pluginDir = pluginDir, pluginDescriptorContent = reorderPluginClassPath(files))
  }

  out.close()
  return byteOut.toByteArray()
}

private fun reorderPluginClassPath(files: MutableList<Path>): ByteArray {
  for ((index, file) in files.withIndex()) {
    val pluginDescriptorContent = readEntryFromZip(file, PLUGIN_XML_RELATIVE_PATH)
    if (pluginDescriptorContent != null) {
      files.add(0, files.removeAt(index))
      return pluginDescriptorContent
    }
  }

  throw IllegalStateException("plugin descriptor is not found among\n  ${files.joinToString(separator = "\n  ")}")
}
