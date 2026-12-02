// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package org.jetbrains.intellij.build.impl

import com.dynatrace.hash4j.hashing.HashFunnel
import com.dynatrace.hash4j.hashing.HashStream64
import com.dynatrace.hash4j.hashing.Hashing
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.jetbrains.util.filetype.FileType
import com.jetbrains.util.filetype.FileTypeDetector.DetectFileType
import io.opentelemetry.api.common.AttributeKey
import it.unimi.dsi.fastutil.objects.ObjectLinkedOpenHashSet
import it.unimi.dsi.fastutil.objects.Reference2ObjectLinkedOpenHashMap
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.CompilationContext
import org.jetbrains.intellij.build.DirSource
import org.jetbrains.intellij.build.LazySource
import org.jetbrains.intellij.build.MAVEN_REPO
import org.jetbrains.intellij.build.NativeFileHandler
import org.jetbrains.intellij.build.SearchableOptionSetDescriptor
import org.jetbrains.intellij.build.SignNativeFileMode
import org.jetbrains.intellij.build.Source
import org.jetbrains.intellij.build.USER_HOME
import org.jetbrains.intellij.build.ZipSource
import org.jetbrains.intellij.build.buildJar
import org.jetbrains.intellij.build.checkForNoDiskSpace
import org.jetbrains.intellij.build.checkModuleManifests
import org.jetbrains.intellij.build.collectPresignedNativeFiles
import org.jetbrains.intellij.build.computeModuleSourcesByContent
import org.jetbrains.intellij.build.dev.DevDistRecipe
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.getLibraryRoots
import org.jetbrains.intellij.build.impl.projectStructureMapping.CustomAssetEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleLibraryFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ModuleOutputEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.inferModuleSources
import org.jetbrains.intellij.build.io.WRITE_OPEN_OPTION
import org.jetbrains.intellij.build.io.defaultLibrarySourcesNamesFilter
import org.jetbrains.intellij.build.io.writeToFileChannelFully
import org.jetbrains.intellij.build.jarCache.JarCacheManager
import org.jetbrains.intellij.build.jarCache.NonCachingJarCacheManager
import org.jetbrains.intellij.build.jarCache.SourceBuilder
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.jps.model.library.JpsLibrary
import org.jetbrains.jps.model.library.JpsOrderRootType
import org.jetbrains.jps.model.module.JpsModule
import org.jetbrains.jps.model.module.JpsModuleReference
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileSystemException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.attribute.BasicFileAttributes
import java.util.TreeMap
import kotlin.io.path.invariantSeparatorsPathString

private fun isJarPreSigned(file: Path, context: BuildContext): Boolean {
  return context.productProperties.presignedNativeLibs.containsKey(getLibNameBySourceFile(file))
}

/**
 * Selects the jars an assembly actually writes, out of everything the layout put in them.
 *
 * A split dev-distribution fragment lays the whole layout out - that part is metadata, and cheap - and then packs only
 * the jars it owns, so that reading and zipping is what the split divides. Ownership is decided per jar name against
 * an explicit generated set (see `org.jetbrains.intellij.build.dev.PlatformJarSelector`): a name is all a filter sees,
 * because a jar as a whole belongs to one producer regardless of what the layout put into it.
 */
@ApiStatus.Internal
fun interface DistributionAssetFilter {
  fun accept(relativeOutputFile: String): Boolean
}

/** What [JarPackager] does with the jars of a layout. */
internal enum class JarPackMode {
  /** Writes each jar and unpacks the presigned native files. */
  WRITE,

  /**
   * Checks the sources of each jar as [WRITE] does, and registers the presigned native files, but writes no file.
   * See [BuildOptions.planOnlyPackaging].
   */
  PLAN,

  /** Computes the layout only: no jar check, no native file and no custom asset. */
  LAYOUT_ONLY,
}

class JarPackager private constructor(
  private val outDir: Path,
  private val context: BuildContext,
  private val platformLayout: PlatformLayout?,
  @JvmField internal val moduleOutputPatcher: ModuleOutputPatcher,
  private val mode: JarPackMode,
) {
  private val assets = LinkedHashMap<Path, AssetDescriptor>()

  private val copiedFiles = LibraryFileCopyTracker()

  private val helper = (context as BuildContextImpl).jarPackagerDependencyHelper

  companion object {
    fun pack(includedModules: Collection<ModuleItem>, outputDir: Path, context: BuildContext) {
      val packager = JarPackager(outDir = outputDir, context = context, platformLayout = null, moduleOutputPatcher = ModuleOutputPatcher(), mode = JarPackMode.WRITE)
      packager.computeModuleSources(includedModules = includedModules, layout = null, searchableOptionSet = null, cachedDescriptorWriterProvider = null)
      buildJars(
        assets = packager.assets.values,
        cache = if (context is BuildContextImpl) context.jarCacheManager else NonCachingJarCacheManager,
        isCodesignEnabled = false,
        mode = JarPackMode.WRITE,
        layout = null,
        context = context
      )
    }

    fun pack(
      includedModules: Collection<ModuleItem>,
      outputDir: Path,
      isCodesignEnabled: Boolean = true,
      layout: BaseLayout,
      platformLayout: PlatformLayout?,
      moduleOutputPatcher: ModuleOutputPatcher,
      dryRun: Boolean,
      searchableOptionSet: SearchableOptionSetDescriptor? = null,
      descriptorCache: ScopedCachedDescriptorContainer? = null,
      assetFilter: DistributionAssetFilter? = null,
      context: BuildContext,
    ): Collection<DistributionFileEntry> {
      return packWithMode(
        includedModules = includedModules,
        outputDir = outputDir,
        isCodesignEnabled = isCodesignEnabled,
        layout = layout,
        platformLayout = platformLayout,
        moduleOutputPatcher = moduleOutputPatcher,
        mode = if (dryRun) JarPackMode.LAYOUT_ONLY else JarPackMode.WRITE,
        searchableOptionSet = searchableOptionSet,
        descriptorCache = descriptorCache,
        assetFilter = assetFilter,
        context = context,
      )
    }

    internal fun packWithMode(
      includedModules: Collection<ModuleItem>,
      outputDir: Path,
      isCodesignEnabled: Boolean = true,
      layout: BaseLayout,
      platformLayout: PlatformLayout?,
      moduleOutputPatcher: ModuleOutputPatcher,
      mode: JarPackMode,
      searchableOptionSet: SearchableOptionSetDescriptor? = null,
      descriptorCache: ScopedCachedDescriptorContainer? = null,
      assetFilter: DistributionAssetFilter? = null,
      context: BuildContext,
    ): Collection<DistributionFileEntry> {
      val packager = JarPackager(
        outDir = outputDir,
        context = context,
        platformLayout = platformLayout,
        moduleOutputPatcher = moduleOutputPatcher,
        mode = mode,
      )
      packager.computeModuleSources(
        includedModules = includedModules,
        layout = layout,
        searchableOptionSet = searchableOptionSet,
        cachedDescriptorWriterProvider = descriptorCache
      )
      packager.computeModuleCustomLibrarySources(layout, assetFilter)

      packager.computeProjectLibrariesSources(
        outDir = outputDir,
        layout = layout,
        copiedFiles = packager.copiedFiles,
        assetFilter = assetFilter,
      )
      // The whole layout is computed above, but only the owned jars are packed and reported: everything downstream -
      // the built files, the distribution entries, the classpath - must see one consistent subset.
      val assets = if (assetFilter == null) {
        packager.assets.values
      }
      else {
        // By the path of the jar and not by `relativePath`, which is empty for a module library jar directly under `lib/`.
        packager.assets.values.filter { assetFilter.accept(outputDir.relativize(it.file).invariantSeparatorsPathString) }
      }

      val cacheManager = if (context is BuildContextImpl) context.jarCacheManager else NonCachingJarCacheManager
      val buildAssetResult = buildJars(
        assets = assets,
        cache = cacheManager,
        isCodesignEnabled = isCodesignEnabled,
        mode = mode,
        layout = layout,
        context = context,
      )

      val writesFiles = mode == JarPackMode.WRITE
      return taskScope {
        if (buildAssetResult.sourceToNativeFiles.isNotEmpty()) {
          // A plugin keeps the native tree in its own `lib/`, next to the jar that owns it. Platform content keeps it in `lib/`.
          val libDirPrefix = if (layout is PluginLayout) "$PLUGINS_DIRECTORY/${layout.directoryName}/$LIB_DIRECTORY" else LIB_DIRECTORY
          packNativePresignedFiles(nativeFiles = buildAssetResult.sourceToNativeFiles, libDirPrefix = libDirPrefix, dryRun = !writesFiles, context = context)
        }

        val list = mutableListOf<DistributionFileEntry>()
        val hasher = Hashing.xxh3_64().hashStream()
        for (item in assets) {
          computeDistributionFileEntries(asset = item, hasher = hasher, list = list, dryRun = !writesFiles, buildAssetResult = buildAssetResult)
        }
        join { list }
      }
    }
  }

  private fun computeModuleSources(
    includedModules: Collection<ModuleItem>,
    layout: BaseLayout?,
    searchableOptionSet: SearchableOptionSetDescriptor?,
    cachedDescriptorWriterProvider: ScopedCachedDescriptorContainer?,
  ) {
    val addedModules = HashSet<String>()

    val modulesWithCustomPath = HashSet<String>()
    for (item in includedModules) {
      if (layout is PluginLayout && !item.relativeOutputFile.contains('/')) {
        if (item.relativeOutputFile != layout.getMainJarName()) {
          modulesWithCustomPath.add(item.moduleName)
        }
      }
    }

    // First, check the content. This is done prior to everything else since we might configure a custom relativeOutputFile.
    val refusedContentModules = if (layout is PluginLayout) {
      computeModuleSourcesByContent(
        helper = helper,
        context = context,
        pluginLayout = layout,
        addedModules = addedModules,
        jarPackager = this,
        searchableOptionSet = searchableOptionSet,
        modulesWithCustomPath = modulesWithCustomPath,
        pluginCachedDescriptorContainer = cachedDescriptorWriterProvider!!,
      )
    }
    else {
      emptySet()
    }

    for (item in includedModules) {
      // The distribution holds no jar of a content module the product's filter refuses, whatever path the layout states.
      if (item.moduleName in refusedContentModules) {
        continue
      }
      if (layout is PluginLayout && addedModules.contains(item.moduleName) && !item.relativeOutputFile.contains('/')) {
        check(item.relativeOutputFile == layout.getMainJarName()) {
          "Custom output path is not allowed for content modules ($item)"
        }
        continue
      }

      computeSourcesForModule(item, layout, searchableOptionSet)
      addedModules.add(item.moduleName)
    }

    if (layout is PluginLayout && layout.auto) {
      inferModuleSources(
        layout = layout,
        addedModules = addedModules,
        platformLayout = platformLayout!!,
        helper = helper,
        jarPackager = this,
        searchableOptionSet = searchableOptionSet,
        context = context,
      )
    }
  }

  internal fun computeSourcesForModule(item: ModuleItem, layout: BaseLayout?, searchableOptionSet: SearchableOptionSetDescriptor?) {
    val moduleName = item.moduleName
    val patchedSources = moduleOutputPatcher.getPatchedSources(moduleName)

    val module = context.outputProvider.findRequiredModule(moduleName)
    val useTestModuleOutput = helper.isTestPluginModule(moduleName, module)
    val moduleOutputRoots = context.outputProvider.getModuleOutputRoots(module, forTests = useTestModuleOutput)
    val extraExcludes = layout?.moduleExcludes?.get(moduleName) ?: emptyList()
    val filterCacheKey = if (extraExcludes.isEmpty()) emptyList() else extraExcludes.toSortedSet().toList()

    val asset = getJarAsset(targetFile = outDir.resolve(item.relativeOutputFile), relativeOutputFile = item.relativeOutputFile)

    val moduleSources = asset.includedModules.computeIfAbsent(item) { mutableListOf() }

    // One loop over both kinds of patch, in the order the patcher recorded them. That order reaches the jar, so a loop
    // per kind re-orders a module which states both and changes the jar's `__index__` while every entry stays
    // byte-identical.
    for ((relativePath, source) in patchedSources) {
      if (layout is PluginLayout && moduleName != layout.mainModule && relativePath == "META-INF/plugin.xml") {
        continue
      }
      moduleSources.add(source)
    }

    if (searchableOptionSet != null) {
      addSearchableOptionSources(layout = layout, moduleName = moduleName, module = module, sources = asset.sources, searchableOptionSet = searchableOptionSet)
    }

    val excludes = if (extraExcludes.isEmpty()) {
      commonModuleExcludes
    }
    else {
      val fileSystem = FileSystems.getDefault()
      val result = ArrayList<PathMatcher>(commonModuleExcludes.size + extraExcludes.size)
      result.addAll(commonModuleExcludes)
      extraExcludes.mapTo(result) { fileSystem.getPathMatcher("glob:$it") }
      result
    }

    for (moduleOutDir in moduleOutputRoots) {
      val source = createModuleSource(module = module, outputDir = moduleOutDir, excludes = excludes, filterCacheKey = filterCacheKey)
      if (source != null) {
        moduleSources.add(source)
      }
    }

    if (layout is PluginLayout && layout.mainModule == moduleName) {
      handleCustomAssets(layout, asset)
    }

    if (layout != null && (layout !is PluginLayout || !layout.modulesWithExcludedModuleLibraries.contains(moduleName))) {
      computeSourcesForModuleLibs(item = item, layout = layout, module = module, copiedFiles = copiedFiles, asset = asset, withTests = useTestModuleOutput)
    }
  }

  private fun handleCustomAssets(layout: PluginLayout, jarAsset: AssetDescriptor) {
    // A layout-only pack packs no jar, and an asset supplier resolves the library roots and the files it reads, and a
    // reference fragment declares only the files it packs. So it evaluates no custom asset. A planned pack evaluates
    // them: the content report names each custom asset, and `CompileServerPluginJarsValidation` reads those names.
    if (mode == JarPackMode.LAYOUT_ONLY) {
      return
    }

    for (customAsset in layout.customAssetsFor(classicDev = context.options.isDevDistribution)) {
      if (customAsset.platformSpecific != null) {
        continue
      }

      val relativePath = customAsset.relativePath
      if (relativePath == null) {
        customAsset.getSources(context)?.let { jarAsset.sources.addAll(it) }
      }
      else {
        val targetFile = outDir.resolveSibling(relativePath)
        val assetDescriptor = AssetDescriptor(file = targetFile, relativePath = relativePath)
        customAsset.getSources(context)?.let { assetDescriptor.sources.addAll(it) }
        val existing = assets.putIfAbsent(targetFile, assetDescriptor)
        require(existing == null) {
          "CustomAsset must be packed into separate target file (existing=$existing, new=$assetDescriptor)"
        }
      }
    }
  }

  private fun addSearchableOptionSources(
    layout: BaseLayout?,
    moduleName: String,
    module: JpsModule,
    sources: MutableList<Source>,
    searchableOptionSet: SearchableOptionSetDescriptor,
  ) {
    if (layout is PluginLayout) {
      if (moduleName == BUILT_IN_HELP_MODULE_NAME) {
        return
      }

      if (moduleName == layout.mainModule) {
        val pluginId = helper.getPluginIdByModule(module)
        sources.addAll(searchableOptionSet.createSourceByPlugin(pluginId))
      }
      else {
        // is it a product module?
        context.outputProvider.findFileInModuleSources(module, "$moduleName.xml")?.let {
          sources.addAll(searchableOptionSet.createSourceByModule(moduleName))
        }
      }
    }
    else if (moduleName == context.productProperties.applicationInfoModule) {
      sources.addAll(searchableOptionSet.createSourceByPlugin("com.intellij"))
    }
  }

  private fun computeSourcesForModuleLibs(
    item: ModuleItem,
    layout: BaseLayout,
    module: JpsModule,
    copiedFiles: LibraryFileCopyTracker,
    asset: AssetDescriptor,
    withTests: Boolean,
  ) {
    val moduleName = module.name
    val excludedModuleLibraries = if (layout is PluginLayout) layout.excludedModuleLibraries.get(moduleName) ?: emptyList() else emptyList()
    for (element in helper.getLibraryDependencies(module, withTests = withTests)) {
      val libRef = element.libraryReference
      val isProjectLibrary = libRef.parentReference !is JpsModuleReference
      val projectLibraryData: ProjectLibraryData?
      if (isProjectLibrary) {
        val libName = libRef.libraryName
        // only a platform product module packs its own project library, and only when the layout does not declare it
        // and no module of the same group already brings it; a plugin module never packs one
        if (layout is PluginLayout ||
            !item.isProductModule() ||
            layout.hasLibrary(libName) ||
            helper.hasLibraryInDependencyChainOfModuleDependencies(dependentModule = module, libraryName = libName, siblings = layout.includedModules, withTests = withTests)) {
          continue
        }

        projectLibraryData = ProjectLibraryData(libraryName = libName, reason = null, owner = item)
      }
      else {
        projectLibraryData = null
      }

      val library = requireNotNull(element.library) { "cannot find $libRef" }
      val libraryName = getLibraryFileName(library)
      if ((!isProjectLibrary && excludedModuleLibraries.contains(libraryName)) ||
          layout.includedModuleLibraries.any { it.libraryName == libraryName && !it.extraCopy }) {
        continue
      }

      if (item.reason == ModuleIncludeReasons.PRODUCT_MODULES) {
        packLibFilesIntoModuleJar(
          asset = asset,
          item = item,
          files = getLibraryRoots(library, context.outputProvider),
          projectLibraryData = projectLibraryData,
          library = library,
        )
      }
      else {
        fun addLibrary(relativeOutputFile: String, files: List<Path>) {
          val asset = getJarAsset(targetFile = outDir.resolve(relativeOutputFile), relativeOutputFile = relativeOutputFile)
          filesToSourceWithMapping(asset = asset, files = files, library = library, relativeOutputFile = relativeOutputFile, projectLibraryData = projectLibraryData)
        }

        fun addSeparateLibrary(fileName: String, file: Path) {
          val relativeOutputFile = removeVersionFromJar(fileName)
          if (copiedFiles.markLibraryFileForCopy(file = file, targetFile = outDir.resolve(relativeOutputFile))) {
            addLibrary(relativeOutputFile = relativeOutputFile, files = listOf(file))
          }
        }

        val targetFile = outDir.resolve(item.relativeOutputFile)
        val files = copiedFiles.getLibraryFiles(library = library, targetFile = targetFile, outputProvider = context.outputProvider)
        if (layout is PluginLayout && item.relativeOutputFile == layout.getMainJarName()) {
          if (files.size > 1) {
            for (i in (files.size - 1) downTo 0) {
              val file = files[i]
              val fileName = file.fileName.toString()
              if (fileName.endsWith("-rt.jar") || fileName.startsWith("maven-")) {
                files.removeAt(i)
                addSeparateLibrary(fileName = fileName, file = file)
              }
            }
          }

          addLibrary(relativeOutputFile = removeVersionFromJar(fileName = nameToJarFileName(getLibraryFileName(library))), files = files)
        }
        else {
          for (i in (files.size - 1) downTo 0) {
            val file = files[i]
            val fileName = file.fileName.toString()
            if (isSeparateLibraryJar(fileName)) {
              files.removeAt(i)
              addSeparateLibrary(fileName = fileName, file = file)
            }
          }

          packLibFilesIntoModuleJar(asset = asset, item = item, files = files, projectLibraryData = projectLibraryData, library = library)
        }
      }
    }
  }

  private fun packLibFilesIntoModuleJar(
    asset: AssetDescriptor,
    item: ModuleItem,
    files: List<Path>,
    projectLibraryData: ProjectLibraryData?,
    library: JpsLibrary,
  ) {
    val libraryName = getLibraryFileName(library)
    val mavenPaths = library.getPaths(JpsOrderRootType.COMPILED).map { toCanonicalReportPath(it, context.paths) }
    for (file in files) {
      val canonicalPath = getCanonicalPath(mavenPaths, file)
      asset.sources.add(
        ZipSource(
          file = file,
          distributionFileEntryProducer = {
            if (projectLibraryData == null) {
              ModuleLibraryFileEntry(
                path = asset.file,
                moduleName = item.moduleName,
                libraryName = libraryName,
                libraryFile = file,
                canonicalLibraryPath = canonicalPath,
                size = 0,
                hash = 0,
                relativeOutputFile = item.relativeOutputFile,
                owner = item,
              )
            }
            else {
              ProjectLibraryEntry(
                path = asset.file,
                data = projectLibraryData,
                libraryFile = file,
                canonicalLibraryPath = canonicalPath,
                hash = 0,
                size = 0,
                relativeOutputFile = item.relativeOutputFile,
              )
            }
          },
          isPreSignedAndExtractedCandidate = isJarPreSigned(file, context),
          filter = ::defaultLibrarySourcesNamesFilter,
          moduleName = null,
        )
      )
    }
  }

  private fun computeModuleCustomLibrarySources(layout: BaseLayout, assetFilter: DistributionAssetFilter?) {
    for (item in layout.includedModuleLibraries) {
      var relativePath = item.relativeOutputPath
      val targetFile: Path
      if (relativePath.endsWith(".jar")) {
        targetFile = outDir.resolve(relativePath)
        if (!relativePath.contains('/')) {
          relativePath = ""
        }
      }
      else {
        val fileName = nameToJarFileName(item.libraryName)
        if (relativePath.isEmpty()) {
          targetFile = outDir.resolve(fileName)
        }
        else {
          targetFile = outDir.resolve(relativePath).resolve(fileName)
          relativePath += "/$fileName"
        }
      }

      // The filter names a jar by its `lib/`-relative path. `relativePath` is empty for a jar directly under `lib/`, so
      // the filter reads the path of the target file instead.
      if (assetFilter != null && !assetFilter.accept(outDir.relativize(targetFile).invariantSeparatorsPathString)) continue
      val library = context.outputProvider.findRequiredModule(item.moduleName).libraryCollection.libraries.find { getLibraryFileName(it) == item.libraryName }
                    ?: throw IllegalArgumentException("Cannot find library ${item.libraryName} in '${item.moduleName}' module")
      val asset = getJarAsset(targetFile, relativePath)
      val files = copiedFiles.getLibraryFiles(library = library, targetFile = targetFile, outputProvider = context.outputProvider)
      filesToSourceWithMapping(asset = asset, files = files, library = library, relativeOutputFile = relativePath, projectLibraryData = null)
    }
  }

  private fun computeProjectLibrariesSources(
    outDir: Path,
    layout: BaseLayout,
    copiedFiles: LibraryFileCopyTracker,
    assetFilter: DistributionAssetFilter?,
  ) {
    if (layout.includedProjectLibraries.isEmpty()) {
      return
    }

    val outputProvider = context.outputProvider
    val projectLibs = layout.includedProjectLibraries.sortedBy { it.libraryName }
    for (libraryData in projectLibs) {
      val library = context.project.libraryCollection.findLibrary(libraryData.libraryName)
                    ?: throw IllegalArgumentException("Cannot find library ${libraryData.libraryName} in the project")
      val libName = library.name
      val outPath = libraryData.outPath
      var libOutputDir = outDir
      if (outPath != null) {
        if (outPath.endsWith(".jar")) {
          val targetFile = outDir.resolve(outPath)
          if (assetFilter != null && !assetFilter.accept(outPath)) continue
          val asset = getJarAsset(targetFile, outPath)
          val files = copiedFiles.getLibraryFiles(library = library, targetFile = targetFile, outputProvider = outputProvider)
          filesToSourceWithMapping(asset, files, library, outPath, libraryData)
          continue
        }

        libOutputDir = outDir.resolve(outPath)
      }

      fun addLibrary(targetFile: Path, relativeOutputFile: String, files: List<Path>) {
        val asset = getJarAsset(targetFile, relativeOutputFile)
        filesToSourceWithMapping(asset = asset, files = files, library = library, relativeOutputFile = relativeOutputFile, projectLibraryData = libraryData)
      }

      if (libraryData.packMode == LibraryPackMode.STANDALONE_MERGED) {
        val targetFile = libOutputDir.resolve(nameToJarFileName(libName))
        val relativeOutputFile = outDir.relativize(targetFile).invariantSeparatorsPathString
        if (assetFilter != null && !assetFilter.accept(relativeOutputFile)) continue
        addLibrary(
          targetFile = targetFile,
          relativeOutputFile = relativeOutputFile,
          files = copiedFiles.getLibraryFiles(library = library, targetFile = targetFile, outputProvider = outputProvider)
        )
      }
      else {
        if (assetFilter != null && !assetFilter.accept(nameToJarFileName(libName))) continue
        for (file in getLibraryRoots(library, outputProvider)) {
          val targetFile = libOutputDir.resolve(file.fileName.toString())
          val relativeOutputFile = outDir.relativize(targetFile).invariantSeparatorsPathString
          addLibrary(targetFile = targetFile, relativeOutputFile = relativeOutputFile, files = listOf(file))
        }
      }
    }
  }

  private fun filesToSourceWithMapping(
    asset: AssetDescriptor,
    files: List<Path>,
    library: JpsLibrary,
    relativeOutputFile: String?,
    projectLibraryData: ProjectLibraryData?,
  ) {
    val libraryName = library.name
    val moduleName = (library.createReference().parentReference as? JpsModuleReference)?.moduleName
    if (moduleName == null && projectLibraryData == null) {
      throw IllegalStateException("Metadata not specified for $libraryName")
    }

    val sources = asset.sources
    val mavenPaths = library.getPaths(JpsOrderRootType.COMPILED).map { toCanonicalReportPath(it, context.paths) }
    for (file in files) {
      val canonicalPath = getCanonicalPath(mavenPaths, file)
      sources.add(
        ZipSource(
          file = file,
          distributionFileEntryProducer = {
            if (moduleName == null) {
              val data = projectLibraryData ?: throw IllegalStateException("Metadata not specified for $libraryName")
              ProjectLibraryEntry(
                path = asset.file,
                data = data,
                libraryFile = file,
                canonicalLibraryPath = canonicalPath,
                hash = 0,
                size = 0,
                relativeOutputFile = relativeOutputFile,
              )
            }
            else {
              ModuleLibraryFileEntry(
                path = asset.file,
                moduleName = moduleName,
                libraryName = getLibraryFileName(library),
                libraryFile = file,
                canonicalLibraryPath = canonicalPath,
                size = 0,
                hash = 0,
                relativeOutputFile = relativeOutputFile,
                owner = ModuleItem(moduleName, relativeOutputFile = asset.file.fileName.toString(), reason = null),
              )
            }
          },
          filter = ::defaultLibrarySourcesNamesFilter,
          moduleName = null,
        )
      )
    }
  }

  private fun getJarAsset(targetFile: Path, relativeOutputFile: String): AssetDescriptor {
    return assets.computeIfAbsent(targetFile) {
      AssetDescriptor(file = targetFile, relativePath = relativeOutputFile)
    }
  }
}

private fun getCanonicalPath(mavenPaths: List<String>, file: Path): String {
  return mavenPaths.singleOrNull()
         ?: mavenPaths.firstOrNull { it.endsWith("/${file.fileName}") }
         ?: throw IllegalStateException("Cannot find canonical path for $file in $mavenPaths")
}

private fun toCanonicalReportPath(file: Path, buildPaths: BuildPaths): String {
  val projectHome = buildPaths.projectHome
  val mavenHome = MAVEN_REPO
  for (root in listOf(bazelMavenHome, mavenHome, projectHome)) {
    if (file.startsWith(root)) {
      val macro = if (root === projectHome) $$"$PROJECT_DIR$/" else $$"$MAVEN_REPOSITORY$/"
      return macro + root.relativize(file).invariantSeparatorsPathString
    }
  }
  return file.invariantSeparatorsPathString
}

private val bazelMavenHome = USER_HOME.resolve(".m2/repository-do-not-use-maven-repository-with-bazel")

/** One jar the packer writes. Identity is the [file]; `assets` is keyed by it, so the class needs no equality of its own. */
private class AssetDescriptor(
  @JvmField val file: Path,
  @JvmField val relativePath: String,
) {
  // must be sorted - we use it as is for Jar Cache
  @JvmField
  val sources: MutableList<Source> = mutableListOf()

  // must be sorted - we use it as is for Jar Cache
  @JvmField
  val includedModules = Reference2ObjectLinkedOpenHashMap<ModuleItem, MutableList<Source>>()

  override fun toString(): String = "AssetDescriptor(file=$file, relativePath=$relativePath, sources=${sources.size}, modules=${includedModules.size})"
}

private fun buildJars(
  assets: Collection<AssetDescriptor>,
  cache: JarCacheManager,
  isCodesignEnabled: Boolean,
  mode: JarPackMode,
  layout: BaseLayout?,
  context: BuildContext,
): BuildAssetResult {
  checkAssetUniqueness(assets)

  when (mode) {
    JarPackMode.WRITE -> {}
    JarPackMode.PLAN -> return planJars(assets = assets, isCodesignEnabled = isCodesignEnabled, layout = layout, context = context)
    JarPackMode.LAYOUT_ONLY -> return emptyBuildJarsResult()
  }

  val list = assets.mapConcurrent { asset ->
    buildAsset(
      asset = asset,
      isCodesignEnabled = isCodesignEnabled,
      context = context,
      cache = cache,
      layout = layout,
    )
  }

  val sourceToNativeFiles = TreeMap<ZipSource, List<String>>(compareBy { it.file.fileName.toString() })
  val sourceToMetadata = HashMap<Source, SizeAndHash>()

  for (item in list) {
    sourceToNativeFiles.putAll(item.sourceToNativeFiles)
    sourceToMetadata.putAll(item.sourceToMetadata)
  }
  return BuildAssetResult(sourceToNativeFiles = sourceToNativeFiles.ifEmpty { emptyMap() }, sourceToMetadata = sourceToMetadata)
}

/**
 * Checks the sources of each jar as [buildAsset] does, and collects the presigned native files, but writes no jar.
 *
 * A jar gets the same checks: one source at most once, and at most one module manifest with a valid `Boot-Class-Path`.
 * The native files are those that [NativeFileHandlerImpl] collects, see [collectPresignedNativeFiles]. Each jar with
 * a source goes to the planned files of the context, see [BuildContext.hasDistributionFile].
 */
private fun planJars(
  assets: Collection<AssetDescriptor>,
  isCodesignEnabled: Boolean,
  layout: BaseLayout?,
  context: BuildContext,
): BuildAssetResult {
  val list = assets.mapConcurrent { asset ->
    val sources = orderedSources(asset, layout)
    if (sources.isEmpty()) {
      return@mapConcurrent emptyMap<ZipSource, List<String>>()
    }

    val uniqueSources = HashSet<Source>(sources.size)
    for (source in sources) {
      require(uniqueSources.add(source)) {
        buildDuplicateSourceErrorMessage(file = asset.file, asset = asset, source = source, metadata = null, includedModules = asset.includedModules)
      }
    }
    checkModuleManifests(sources = sources, targetFile = asset.file, jarName = asset.file.fileName.toString())
    (context as BuildContextImpl).addPlannedDistributionFile(asset.file)
    // the same condition as the creation of `NativeFileHandlerImpl` in `buildAsset`
    if (isCodesignEnabled) collectPresignedNativeFiles(sources) else emptyMap()
  }

  val sourceToNativeFiles = TreeMap<ZipSource, List<String>>(compareBy { it.file.fileName.toString() })
  for (item in list) {
    sourceToNativeFiles.putAll(item)
  }
  return BuildAssetResult(sourceToNativeFiles = sourceToNativeFiles.ifEmpty { emptyMap() }, sourceToMetadata = emptyMap())
}

private data class SizeAndHash(@JvmField val size: Int, @JvmField val hash: Long)

private data class BuildAssetResult(
  @JvmField val sourceToNativeFiles: Map<ZipSource, List<String>>,
  @JvmField val sourceToMetadata: Map<Source, SizeAndHash>,
)

/** [metadata] is the size and the hash of the first and of the new occurrence, or `null` when the jar is not written. */
private fun buildDuplicateSourceErrorMessage(
  file: Path,
  asset: AssetDescriptor,
  source: Source,
  metadata: Pair<SizeAndHash, SizeAndHash>?,
  includedModules: Map<ModuleItem, MutableList<Source>>,
): String = buildString {
  appendLine("Source is duplicated:")
  appendLine("  Target JAR: $file")
  appendLine("  Relative path: ${asset.relativePath}")
  appendLine("  Duplicate source: $source")
  if (source is ZipSource) {
    appendLine("  Source file: ${source.file}")
  }
  if (metadata != null) {
    val (old, new) = metadata
    appendLine("  Already processed: size=${old.size}, hash=${old.hash}")
    appendLine("  New occurrence:    size=${new.size}, hash=${new.hash}")
  }
  if (includedModules.isEmpty()) {
    appendLine("  Sources being packed into this JAR (no modules, direct library merge):")
    appendLine("    Total sources: ${asset.sources.size}")

    // Count how many times the duplicate source appears
    val duplicateCount = asset.sources.count { it == source }
    if (duplicateCount > 1) {
      appendLine("    Duplicate source appears $duplicateCount times in the list below:")
    }

    var duplicateIndex = 0
    for (s in asset.sources) {
      if (s == source) {
        duplicateIndex++
        appendLine("    >>> $s [DUPLICATE #$duplicateIndex]")
      }
      else {
        appendLine("    - $s")
      }
    }
  }
  else {
    appendLine("  Modules being packed into this JAR:")
    for (module in includedModules.keys) {
      appendLine("    - ${module.moduleName} (reason: ${module.reason}, output: ${module.relativeOutputFile})")
    }
  }
}

private fun buildAsset(
  asset: AssetDescriptor,
  isCodesignEnabled: Boolean,
  context: BuildContext,
  cache: JarCacheManager,
  layout: BaseLayout?,
): BuildAssetResult {
  val includedModules = asset.includedModules
  val sources = orderedSources(asset, layout)

  // The merged list, not the two collections it came from: this is the order the jar writer and the jar cache use, so
  // it is the only order a recipe of this run can state. Recorded before the early return below, because an output with
  // no sources is a fact about the run too.
  DevDistRecipe.record(
    outputFile = asset.file,
    sources = sources,
    includedModules = includedModules.keys,
    layout = layout,
  )

  if (sources.isEmpty()) {
    return emptyBuildJarsResult()
  }

  val nativeFileHandler = if (isCodesignEnabled) NativeFileHandlerImpl(context) else null
  val sourceToMetadata = HashMap<Source, SizeAndHash>(sources.size)

  val file = asset.file
  spanBuilder("build jar")
    .setAttribute("jar", file.toString())
    .use { span ->
      // Behind `isRecording`, because a builder argument is evaluated whatever the tracer does with it. A packaging
      // suite installs a no-op tracer and still builds every jar, so this list would be formatted and dropped more
      // than 14 000 times per run.
      if (span.isRecording) {
        span.setAttribute(AttributeKey.stringArrayKey("sources"), sources.map(Source::toString))
      }
      cache.computeIfAbsent(
        sources = sources,
        targetFile = file,
        nativeFiles = nativeFileHandler?.sourceToNativeFiles,
        span = span,
        producer = object : SourceBuilder {
          override fun updateDigest(digest: HashStream64) {
            val isScramblingEnabled = !context.options.buildStepsToSkip.contains(BuildOptions.SCRAMBLING_STEP)
            digest.putInt(if (isScramblingEnabled) 1 else 0)
            if (layout is PluginLayout) {
              digest.putString(layout.mainModule)
              layout.bundlingRestrictions.updateDigest(digest)
              digest.putUnorderedIterable(layout.pathsToScramble, HashFunnel.forString(), Hashing.xxh3_64())
            }
            else {
              digest.putInt(0)
            }
          }

          override fun produce(targetFile: Path) {
            // The cache can hand a temporary sibling file, so the manifest check takes the name of the jar in the distribution.
            buildJar(targetFile = targetFile, sources = sources, nativeFileHandler = nativeFileHandler, jarName = file.fileName.toString())
          }

          override fun consumeInfo(source: Source, size: Int, hash: Long) {
            val old = sourceToMetadata.putIfAbsent(source, SizeAndHash(size, hash))
            require(old == null) {
              buildDuplicateSourceErrorMessage(
                file = file,
                asset = asset,
                source = source,
                metadata = old!! to SizeAndHash(size, hash),
                includedModules = includedModules,
              )
            }
          }
        },
      )
    }

  return BuildAssetResult(sourceToNativeFiles = nativeFileHandler?.sourceToNativeFiles ?: emptyMap(), sourceToMetadata)
}

private fun emptyBuildJarsResult() = BuildAssetResult(sourceToNativeFiles = emptyMap(), sourceToMetadata = emptyMap())

/** The sources of [asset] in the order of the jar, see [assembleOrderedJarSources]. */
private fun orderedSources(asset: AssetDescriptor, layout: BaseLayout?): Collection<Source> {
  val includedModules = asset.includedModules
  return assembleOrderedJarSources(
    assetSources = asset.sources,
    includedModuleSources = includedModules.values,
    descriptorModuleSources = includedModules.entries.find { it.key.moduleName == (layout as? PluginLayout)?.mainModule }?.value,
  )
}

@ApiStatus.Internal
/**
 * Orders the sources of one jar the way the jar writer and the recipe state them.
 *
 * The module that holds the plugin descriptor comes first, then the other module outputs, then the libraries.
 * A duplicate source is refused, because the writer would resolve it by position.
 */
fun <T> assembleOrderedJarSources(
  assetSources: List<T>,
  includedModuleSources: Collection<List<T>>,
  descriptorModuleSources: List<T>? = null,
): Collection<T> {
  if (includedModuleSources.isEmpty()) {
    return assetSources
  }
  if (assetSources.isEmpty() && includedModuleSources.size == 1 && includedModuleSources.first().size == 1) {
    return listOf(includedModuleSources.first().first())
  }

  val sources = ObjectLinkedOpenHashSet<T>(assetSources.size + includedModuleSources.sumOf { it.size })
  if (descriptorModuleSources != null) {
    sources.addAll(descriptorModuleSources)
  }
  for (moduleSources in includedModuleSources) {
    if (moduleSources === descriptorModuleSources) continue
    for (source in moduleSources) {
      val old = sources.get(source)
      require(old == null) {
        "Source is duplicated: new $source, old: $old"
      }
      sources.add(source)
    }
  }
  for (source in assetSources) {
    val old = sources.get(source)
    require(old == null) {
      "Source is duplicated: new $source, old: $old"
    }
    sources.add(source)
  }
  return sources
}

private fun checkAssetUniqueness(assets: Collection<AssetDescriptor>) {
  val uniqueFiles = HashMap<Path, List<Source>>(assets.size)
  for (asset in assets) {
    val existing = uniqueFiles.putIfAbsent(asset.file, asset.sources)
    check(existing == null) {
      "File ${asset.file} is already associated." +
      "\nPrevious:\n  ${existing!!.joinToString(separator = "\n  ")}" +
      "\nCurrent:\n  ${asset.sources.joinToString(separator = "\n  ")}"
    }
  }
}

internal class NativeFileHandlerImpl(private val context: BuildContext) : NativeFileHandler {
  override val sourceToNativeFiles = HashMap<ZipSource, List<String>>()

  @Suppress("SpellCheckingInspection", "RedundantSuppression")
  override fun isNative(name: String): Boolean {
    return isNativeDistributionEntry(name)
  }

  override fun isCompatibleWithTargetPlatform(name: String): Boolean {
    return !isNative(name) || NativeFilesMatcher.isCompatibleWithTargetPlatform(name, context.options.targetOs, context.options.targetArch)
  }

  override fun sign(name: String, dataSupplier: () -> ByteBuffer): Path? {
    if (!context.isMacCodeSignEnabled || context.proprietaryBuildTools.signTool.signNativeFileMode != SignNativeFileMode.ENABLED) {
      return null
    }

    // we allow using .so for macOS binraries (binaries/macOS/libasyncProfiler.so), but removing obvious Linux binaries
    // (binaries/linux-aarch64/libasyncProfiler.so) to avoid detecting by binary content
    if (name.endsWith(".dll") || name.endsWith(".exe") || name.contains("/linux/") || name.contains("/linux-") || name.contains("icudtl.dat")) {
      return null
    }

    val data = dataSupplier()
    data.mark()
    val byteBufferChannel = ByteBufferChannel(data)
    if (byteBufferChannel.DetectFileType().first != FileType.MachO) {
      return null
    }

    data.reset()
    if (isSigned(byteBufferChannel, name)) {
      return null
    }

    data.reset()

    val options = macSigningOptions("application/x-mac-app-bin", context)
    val file = Files.createTempFile(context.paths.tempDir, "", "")
    FileChannel.open(file, WRITE_OPEN_OPTION).use { fileChannel ->
      writeToFileChannelFully(fileChannel, data)
    }
    context.proprietaryBuildTools.signTool.signFiles(listOf(file), context, options)
    if (!context.options.isInDevelopmentMode) {
      check(isSigned(file)) { "Missing signature for $file ($name)" }
    }
    return file
  }
}

internal fun isNativeDistributionEntry(name: String): Boolean {
  return isMacLibrary(name) ||
         name.endsWith(".exe") ||
         name.endsWith(".dll") ||
         name.endsWith("pty4j-unix-spawn-helper") ||
         name.endsWith("icudtl.dat")
}

fun buildJar(targetFile: Path, moduleNames: List<String>, context: CompilationContext, forTests: Boolean = false) {
  checkForNoDiskSpace(context) {
    buildJar(
      targetFile = targetFile,
      sources = moduleNames.flatMap { moduleName ->
        val module = context.outputProvider.findRequiredModule(moduleName)
        context.outputProvider.getModuleOutputRoots(module, forTests).mapNotNull { output ->
          createModuleSource(module = module, outputDir = output, excludes = commonModuleExcludes)
        }
      },
    )
  }
}

private fun createModuleSource(module: JpsModule, outputDir: Path, excludes: List<PathMatcher>, filterCacheKey: List<String> = emptyList()): Source? {
  val attributes = try {
    Files.readAttributes(outputDir, BasicFileAttributes::class.java)
  }
  catch (_: FileSystemException) {
    null
  }

  return when {
    attributes != null && attributes.isDirectory -> DirSource(dir = outputDir, excludes = excludes, moduleName = module.name, filterCacheKey = filterCacheKey)
    attributes != null -> ZipSource(
      file = outputDir,
      distributionFileEntryProducer = null,
      filter = createModuleSourcesNamesFilter(excludes),
      moduleName = module.name,
      filterCacheKey = filterCacheKey,
    )
    module.sourceRoots.any { !it.rootType.isForTests } -> error("Module ${module.name} output does not exist: $outputDir")
    else -> null
  }
}

private fun computeDistributionFileEntries(
  asset: AssetDescriptor,
  hasher: HashStream64,
  list: MutableList<DistributionFileEntry>,
  dryRun: Boolean,
  buildAssetResult: BuildAssetResult,
) {
  for ((module, sources) in asset.includedModules) {
    var size = 0
    hasher.reset()
    if (!dryRun) {
      for (source in sources) {
        val info = buildAssetResult.sourceToMetadata.get(source) ?: continue
        size += info.size
        hasher.putInt(size)
        hasher.putLong(info.hash)
      }
    }

    hasher.putInt(sources.size)

    val hash = hasher.asLong
    list.add(
      ModuleOutputEntry(
        path = asset.file,
        owner = module,
        size = size,
        hash = hash,
        relativeOutputFile = module.relativeOutputFile,
        reason = module.reason,
      )
    )
  }

  for (source in asset.sources) {
    if (source is ZipSource) {
      source.distributionFileEntryProducer?.produce()?.let(list::add)
    }
    else if (source is LazySource) {
      list.add(CustomAssetEntry(path = asset.file, hash = 0))
    }
  }
}
