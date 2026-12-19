// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplacePutWithAssignment", "DestructuringForParameter")

package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.util.text.StringUtilRt
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import com.intellij.platform.buildScripts.concurrency.Joiner
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.util.system.CpuArch
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import kotlinx.collections.immutable.persistentListOf
import org.apache.commons.compress.archivers.zip.Zip64Mode
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuildTasks
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.jetbrains.intellij.build.CompilationContext
import org.jetbrains.intellij.build.DistFileContent
import org.jetbrains.intellij.build.InMemoryDistFileContent
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.LocalDistFileContent
import org.jetbrains.intellij.build.MacLibcImpl
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OhosLibcImpl
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLUGIN_XML_RELATIVE_PATH
import org.jetbrains.intellij.build.PluginBundlingRestrictions
import org.jetbrains.intellij.build.PluginDistribution
import org.jetbrains.intellij.build.SignNativeFileMode
import org.jetbrains.intellij.build.VmProperties
import org.jetbrains.intellij.build.WindowsLibcImpl
import org.jetbrains.intellij.build.add64IfNeeded
import org.jetbrains.intellij.build.buildSearchableOptionsForAllPlugins
import org.jetbrains.intellij.build.classPath.PluginBuildDescriptor
import org.jetbrains.intellij.build.classPath.PluginBuildResult
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.findProductModulesFile
import org.jetbrains.intellij.build.getLibraryFileName
import org.jetbrains.intellij.build.impl.moduleRepository.MODULE_DESCRIPTORS_COMPACT_PATH
import org.jetbrains.intellij.build.impl.moduleRepository.MODULE_DESCRIPTORS_JAR_PATH
import org.jetbrains.intellij.build.impl.moduleRepository.RUNTIME_REPOSITORY_MODULES_DIR_NAME
import org.jetbrains.intellij.build.impl.moduleRepository.generateCrossPlatformRepository
import org.jetbrains.intellij.build.impl.moduleRepository.generateCrossPlatformRepositoryFromBazelDist
import org.jetbrains.intellij.build.impl.plugins.buildNonBundledPlugins
import org.jetbrains.intellij.build.impl.plugins.buildPlugins
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.generateProductInfoJson
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.projectStructureMapping.ContentReport
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectedContentReport
import org.jetbrains.intellij.build.impl.projectStructureMapping.getIncludedModules
import org.jetbrains.intellij.build.impl.projectStructureMapping.projectContentReport
import org.jetbrains.intellij.build.impl.sbom.SoftwareBillOfMaterialsImpl
import org.jetbrains.intellij.build.io.DEFAULT_TIMEOUT
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.logFreeDiskSpace
import org.jetbrains.intellij.build.io.writeNewFile
import org.jetbrains.intellij.build.io.zipWithCompression
import org.jetbrains.intellij.build.isLanguageServer
import org.jetbrains.intellij.build.productRunner.IntellijProductRunner
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.block
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.intellij.build.zipSourcesOfModules
import java.nio.file.FileSystems
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.DosFileAttributeView
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermission
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.relativeTo

internal const val PROPERTIES_FILE_NAME: String = "idea.properties"

fun buildNonBundledPlugins(mainPluginModules: List<String>, context: BuildContext, dependencyModules: List<String> = emptyList()): List<PluginBuildResult> {
  checkProductProperties(context)
  checkPluginModules(pluginModules = mainPluginModules, fieldName = "mainPluginModules", context = context)
  copyDependenciesFile(context)
  context.compileProductionModules()
  val pluginsToPublish = getPluginLayoutsByJpsModuleNames(modules = mainPluginModules, productLayout = context.productProperties.productLayout, toPublish = true)
  val pluginsToPublishEffective = pluginsToPublish.toMutableSet()
  filterPluginsToPublish(pluginsToPublishEffective, context)
  val platformLayout = createPlatformLayout(context)
  val distState = DistributionBuilderState(platformLayout = platformLayout, pluginsToPublish = pluginsToPublishEffective, context = context)

  val searchableOptionSet = if (context.isStepSkipped(BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP)) {
    null
  }
  else {
    buildSearchableOptionsForAllPlugins(
      context = context,
      pluginsToPublish = pluginsToPublishEffective,
      extraModules = dependencyModules
    )
  }

  return buildNonBundledPlugins(
    pluginsToPublish = pluginsToPublish,
    compressPluginArchive = context.options.compressZipFiles,
    platformEntriesProvider = null,
    state = distState,
    searchableOptionSet = searchableOptionSet,
    isUpdateFromSources = false,
    descriptorCacheContainer = distState.platformLayout.descriptorCacheContainer,
    context = context,
  )
}

internal class BuildTasksImpl(private val context: BuildContextImpl) : BuildTasks {
  override fun buildDistributions() {
    buildDistributions(context)
  }

  override fun buildNonBundledPlugins(mainPluginModules: List<String>, dependencyModules: List<String>) {
    buildNonBundledPlugins(mainPluginModules = mainPluginModules, dependencyModules = dependencyModules, context = context)
  }

  override fun buildUnpackedDistribution(targetDirectory: Path) {
    val currentOs = OsFamily.currentOs
    context.paths.distAllDir = targetDirectory
    context.options.targetOs = persistentListOf(currentOs)
    context.options.buildStepsToSkip += sequenceOf(
      SoftwareBillOfMaterials.STEP_ID,
    )
    context.reportDistributionBuildNumber()
    BundledMavenDownloader.resolveMaven4Libs(context.paths.communityHomeDirRoot, context.httpSession)
    BundledMavenDownloader.resolveMaven3Libs(context.paths.communityHomeDirRoot, context.httpSession)
    BundledMavenDownloader.downloadMavenDistribution(context.paths.communityHomeDirRoot, context.httpSession)
    BundledMavenDownloader.resolveMavenTelemetryDependencies(context.paths.communityHomeDirRoot, context.httpSession)
    val arch = if (SystemInfoRt.isMac && CpuArch.isIntel64() && CpuArch.isEmulated()) {
      JvmArchitecture.aarch64
    }
    else {
      JvmArchitecture.currentJvmArch
    }
    context.options.targetArch = arch
    buildDistribution(context = context, isUpdateFromSources = true)
    val targetLibcImpl = LibcImpl.current(OsFamily.currentOs)
    layoutShared(context)
    val propertiesFile = createIdeaPropertyFile(context)
    val builder = getOsDistributionBuilder(os = currentOs, libcImpl = targetLibcImpl, ideaProperties = propertiesFile, context = context)!!
    builder.copyFilesForOsDistribution(targetDirectory, arch)
    val osSpecificDistDirectory = getOsAndArchSpecificDistDirectory(currentOs, JvmArchitecture.currentJvmArch, targetLibcImpl, context)
    if (osSpecificDistDirectory.exists()) {
      copyDir(sourceDir = osSpecificDistDirectory, targetDir = targetDirectory)
    }
    context.bundledRuntime.extractTo(os = currentOs, arch = arch, libc = targetLibcImpl, destinationDir = targetDirectory.resolve("jbr"))
    updateExecutablePermissions(targetDirectory, builder.generateExecutableFilesMatchers(includeRuntime = true, arch, targetLibcImpl).keys)
    builder.checkExecutablePermissions(distribution = targetDirectory, root = "", includeRuntime = true, arch = arch, libc = targetLibcImpl, context = context)
    builder.writeProductInfoFile(targetDirectory, arch)
  }
}

data class SupportedDistribution(@JvmField val os: OsFamily, @JvmField val arch: JvmArchitecture, @JvmField val libcImpl: LibcImpl)

@JvmField
val SUPPORTED_DISTRIBUTIONS: List<SupportedDistribution> = listOf(
  SupportedDistribution(OsFamily.WINDOWS, JvmArchitecture.x64, WindowsLibcImpl.DEFAULT),
  SupportedDistribution(OsFamily.WINDOWS, JvmArchitecture.aarch64, WindowsLibcImpl.DEFAULT),
  SupportedDistribution(OsFamily.MACOS, JvmArchitecture.x64, MacLibcImpl.DEFAULT),
  SupportedDistribution(OsFamily.MACOS, JvmArchitecture.aarch64, MacLibcImpl.DEFAULT),
  SupportedDistribution(OsFamily.LINUX, JvmArchitecture.x64, LinuxLibcImpl.GLIBC),
  SupportedDistribution(OsFamily.LINUX, JvmArchitecture.aarch64, LinuxLibcImpl.GLIBC),
)

/**
 * The distributions that a build produces only when [BuildOptions.targetOs] names their OS, see [OsFamily.ALL].
 *
 * Plugin layouts declare their platform-specific content (native files, executables, OS-specific variants) for each
 * entry of [SUPPORTED_DISTRIBUTIONS], and the build runs these declarations for all entries, regardless of the target OS.
 * There is no such content for these distributions, so [SUPPORTED_DISTRIBUTIONS] does not list them.
 */
@JvmField
val ON_REQUEST_DISTRIBUTIONS: List<SupportedDistribution> = listOf(
  SupportedDistribution(OsFamily.OHOS, JvmArchitecture.aarch64, OhosLibcImpl.DEFAULT),
)

/**
 * [SUPPORTED_DISTRIBUTIONS] and the [ON_REQUEST_DISTRIBUTIONS] that the build of [context] targets.
 * The result is equal to [SUPPORTED_DISTRIBUTIONS] when the build targets no on-request OS.
 *
 * Use it where the build produces or fills an OS-specific distribution. Use [SUPPORTED_DISTRIBUTIONS] where a plugin
 * layout declares platform-specific content.
 */
internal fun supportedAndRequestedDistributions(context: BuildContext): List<SupportedDistribution> {
  return SUPPORTED_DISTRIBUTIONS + ON_REQUEST_DISTRIBUTIONS.filter { context.shouldBuildDistributionForOS(it.os, it.arch) }
}

fun createIdeaPropertyFile(context: BuildContext): CharSequence {
  val builder = StringBuilder(
    Files.readString(
      context.paths.communityHomeDir.resolve(
        when {
          context.isLanguageServer -> "../language-server/build/idea.properties"
          else -> "bin/idea.properties"
        }
      )
    )
  )
  for (it in context.productProperties.additionalIDEPropertiesFilePaths) {
    builder.append('\n').append(Files.readString(it))
  }

  val temp = builder.toString()
  builder.setLength(0)
  val map = LinkedHashMap<String, String>(1)
  map["settings_dir"] = ideaPropertiesSettingsDir(context.systemSelector)
  builder.append(BuildUtils.replaceAll(temp, map, "@@"))

  if (!context.isLanguageServer) {
    builder.append(ideaPropertiesFatalErrorNotification(context.applicationInfo.isEAP))
  }
  return builder
}

/** The `@@settings_dir@@` value of `idea.properties`: the system selector without its version. */
//todo introduce special systemSelectorWithoutVersion instead?
internal fun ideaPropertiesSettingsDir(systemSelector: String): String = systemSelector.replaceFirst(Regex("\\d+(\\.\\d+)?"), "")

/** The block an IDE that is not a language server appends to `idea.properties`. */
internal fun ideaPropertiesFatalErrorNotification(isEap: Boolean): String {
  return if (isEap) {
    "\n#-----------------------------------------------------------------------\n" +
    "# Change to 'disabled' if you don't want to receive instant visual notifications\n" +
    "# about fatal errors that happen to an IDE or plugins installed.\n" +
    "#-----------------------------------------------------------------------\n" +
    "idea.fatal.error.notification=enabled\n"
  }
  else {
    "\n#-----------------------------------------------------------------------\n" +
    "# Change to 'enabled' if you want to receive instant visual notifications\n" +
    "# about fatal errors that happen to an IDE or plugins installed.\n" +
    "#-----------------------------------------------------------------------\n" +
    "idea.fatal.error.notification=disabled\n"
  }
}

/**
 * The `bin/idea.properties` text that the distribution of [os] writes from [ideaProperties], see [createIdeaPropertyFile].
 *
 * macOS appends the system properties of the platform and [macCustomProperties], except for a language server. Windows
 * converts the line separators to CRLF. Linux writes the text as it is.
 */
internal fun osIdeaProperties(os: OsFamily, ideaProperties: CharSequence, isLanguageServer: Boolean, macCustomProperties: Map<String, String>): String {
  return when (os) {
    OsFamily.MACOS -> if (isLanguageServer) {
      ideaProperties.toString()
    }
    else {
      val platformProperties = MAC_IDEA_PROPERTIES + macCustomProperties.map { (key, value) -> "$key=$value" }
      (ideaProperties.lineSequence() + platformProperties).joinToString(separator = "\n")
    }
    OsFamily.WINDOWS -> StringUtilRt.convertLineSeparators(ideaProperties.toString(), "\r\n")
    else -> ideaProperties.lineSequence().joinToString("\n")
  }
}

/** The lines that a macOS distribution appends to `idea.properties`. */
private val MAC_IDEA_PROPERTIES: List<String> = listOf(
  "\n#---------------------------------------------------------------------",
  "# macOS-specific system properties",
  "#---------------------------------------------------------------------",
  "com.apple.mrj.application.live-resize=false",
  "apple.awt.fileDialogForDirectories=true",
  "apple.awt.graphics.UseQuartz=true",
  "apple.awt.fullscreencapturealldisplays=false",
)

private fun layoutShared(context: BuildContext) {
  spanBuilder("copy files shared among all distributions").use {
    val licenseOutDir = context.paths.distAllDir.resolve("license")
    copyDir(context.paths.communityHomeDir.resolve("license"), licenseOutDir)
    for (additionalDirWithLicenses in context.productProperties.additionalDirectoriesWithLicenses) {
      copyDir(additionalDirWithLicenses, licenseOutDir)
    }
    context.applicationInfo.svgRelativePath?.let { svgRelativePath ->
      val from = findBrandingResource(svgRelativePath, context)
      val to = context.paths.distAllDir.resolve("bin/${context.productProperties.baseFileName}.svg")
      Files.createDirectories(to.parent)
      Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING)
    }
    context.productProperties.copyAdditionalFiles(context.paths.distAllDir, context)
    for (file in context.productProperties.sharedDistFiles()) {
      val target = context.paths.distAllDir.resolve(file.relativePath)
      Files.createDirectories(target.parent)
      file.write(target, context)
    }
    for (tree in context.productProperties.sharedDistArchiveTrees()) {
      val targetDir = context.paths.distAllDir.resolve(tree.relativePath)
      Files.createDirectories(targetDir)
      tree.write(targetDir, context)
    }
    registerPlatformDistFiles(context.distributionState().platformLayout, context)
    context.productProperties.registerDistFiles(context)
  }
  checkClassFiles(root = context.paths.distAllDir, isDistAll = true, context)
}

private fun findBrandingResource(relativePath: String, context: BuildContext): Path {
  val normalizedRelativePath = relativePath.removePrefix("/")
  val inModule = context.findFileInModuleSources(context.productProperties.applicationInfoModule, normalizedRelativePath)
  if (inModule != null) {
    return inModule
  }

  for (brandingResourceDir in context.productProperties.brandingResourcePaths) {
    val file = brandingResourceDir.resolve(normalizedRelativePath)
    if (Files.exists(file)) {
      return file
    }
  }

  throw RuntimeException(
    "Cannot find '$normalizedRelativePath' " +
    "neither in sources of '${context.productProperties.applicationInfoModule}' " +
    "nor in ${context.productProperties.brandingResourcePaths}"
  )
}

fun updateExecutablePermissions(destinationDir: Path, executableFilesMatchers: Collection<PathMatcher>) {
  spanBuilder("update executable permissions").setAttribute("dir", "$destinationDir").use {
    val executable = EnumSet.of(
      PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.OWNER_EXECUTE,
      PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_EXECUTE,
      PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_EXECUTE
    )
    val regular = EnumSet.of(
      PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
      PosixFilePermission.GROUP_READ, PosixFilePermission.OTHERS_READ
    )
    Files.walk(destinationDir).use { stream ->
      for (file in stream) {
        if (Files.isDirectory(file)) {
          continue
        }
        if (SystemInfoRt.isUnix) {
          val relativeFile = destinationDir.relativize(file)
          val isExecutable = Files.getPosixFilePermissions(file).contains(PosixFilePermission.OWNER_EXECUTE) ||
                             executableFilesMatchers.any { it.matches(relativeFile) }
          Files.setPosixFilePermissions(file, if (isExecutable) executable else regular)
        }
        else {
          (Files.getFileAttributeView(file, DosFileAttributeView::class.java) as DosFileAttributeView).setReadOnly(false)
        }
      }
    }
  }
}

@ApiStatus.Internal
class DistributionForOsTaskResult(
  @JvmField val builder: OsSpecificDistributionBuilder,
  @JvmField val arch: JvmArchitecture,
  @JvmField val libc: LibcImpl,
  @JvmField val outDir: Path,
)

private fun buildOsSpecificDistributions(context: BuildContext): List<DistributionForOsTaskResult> {
  return context.executeStep(spanBuilder("build OS-specific distributions"), BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP) {
    setLastModifiedTime(context.paths.distAllDir, context)

    if (context.isMacCodeSignEnabled) {
      // the OS-specific builds below pack `distAll`, so the signing must end before they start
      taskScope {
        for (file in Files.newDirectoryStream(context.paths.distAllDir).use { stream ->
          stream.filter { !it.endsWith("help") && !it.endsWith("license") && !it.endsWith("lib") }
        }) {
          fork("recursively signing macOS binaries in ${file.relativeTo(context.paths.distAllDir)}") {
            // todo exclude plugins - layoutAdditionalResources should perform codesign -
            //  that's why we process files and zip in plugins (but not JARs)
            // and also kotlin compiler includes JNA
            recursivelySignMacBinaries(file, context)
          }
        }
        join()
      }
    }

    val ideaPropertyFileContent = createIdeaPropertyFile(context)

    updateExecutablePermissions(context.paths.distAllDir, executableFilesMatchers = emptyList())

    taskScope(joiner = Joiner.awaitAllOrThrow()) {
      val tasks = supportedAndRequestedDistributions(context).mapNotNull { (os, arch, libcImpl) ->
        if (!context.shouldBuildDistributionForOS(os, arch)) {
          return@mapNotNull null
        }

        val builder = getOsDistributionBuilder(os = os, libcImpl = libcImpl, ideaProperties = ideaPropertyFileContent, context = context) ?: return@mapNotNull null

        val stepId = "${os.osId} ${arch.name}"
        if (context.options.buildStepsToSkip.contains(stepId)) {
          Span.current().addEvent("skip step", Attributes.of(AttributeKey.stringKey("id"), stepId))
          return@mapNotNull null
        }

        fork("$stepId build step") {
          spanBuilder(stepId).use {
            val osAndArchSpecificDistDirectory = getOsAndArchSpecificDistDirectory(osFamily = os, arch = arch, libc = libcImpl, context = context)
            builder.buildArtifacts(osAndArchSpecificDistDirectory, arch)
            checkClassFiles(root = osAndArchSpecificDistDirectory, isDistAll = false, context = context)
            DistributionForOsTaskResult(builder = builder, arch = arch, libc = libcImpl, outDir = osAndArchSpecificDistDirectory)
          }
        }
      }
      join { tasks.map { it.get() } }
    }
  } ?: emptyList()
}

internal fun copyDependenciesFile(context: BuildContext): Path {
  val outputFile = context.paths.artifactDir.resolve("dependencies.txt")
  Files.createDirectories(outputFile.parent)
  context.dependenciesProperties.copy(outputFile)
  context.notifyArtifactBuilt(outputFile)
  return outputFile
}

private fun checkProjectLibraries(names: Collection<String>, fieldName: String, context: CompilationContext) {
  val unknownLibraries = names.filter { context.project.libraryCollection.findLibrary(it) == null }
  check(unknownLibraries.isEmpty()) {
    "The following libraries from $fieldName aren't found in the project: $unknownLibraries"
  }
}

/** Writes the sources archive of the open source modules of [modules], see [org.jetbrains.intellij.build.ProductProperties.includeIntoSourcesArchiveFilter]. */
internal fun buildSourcesArchive(modules: Sequence<String>, context: BuildContext) {
  val productProperties = context.productProperties
  val archiveName = "${productProperties.getBaseArtifactName(context.applicationInfo, context.buildNumber)}-sources.zip"
  val openSourceModules = modules.filter { moduleName ->
    productProperties.includeIntoSourcesArchiveFilter.test(context.outputProvider.findRequiredModule(moduleName), context)
  }.toList()
  zipSourcesOfModules(modules = openSourceModules, targetFile = context.paths.artifactDir.resolve(archiveName), includeLibraries = true, context = context)
}

internal fun createDistributionState(context: BuildContext): DistributionBuilderState {
  val productLayout = context.productProperties.productLayout
  val pluginsToPublish = getPluginLayoutsByJpsModuleNames(modules = productLayout.pluginModulesToPublish, productLayout = productLayout, toPublish = true)
  filterPluginsToPublish(pluginsToPublish, context)

  val platform = createPlatformLayout(context)

  if (context.shouldBuildDistributions() && productLayout.buildAllCompatiblePlugins) {
    spanBuilder("collecting compatible plugins").use {
      collectCompatiblePluginsToPublish(pluginsToPublish = pluginsToPublish, platformLayout = platform, context = context)
      filterPluginsToPublish(pluginsToPublish, context)
    }
  }

  return DistributionBuilderState(platformLayout = platform, pluginsToPublish = pluginsToPublish, context = context)
}

/**
 * Starts the product in headless mode and reads the list of the built-in modules that it reports.
 *
 * The run needs a packed development distribution, so the call is expensive. The function blocks the calling
 * virtual thread until the IDE has exited. See [BuildOptions.PROVIDED_MODULES_LIST_STEP].
 */
internal fun buildProvidedModuleList(context: BuildContext): BuiltinModulesFileData {
  return spanBuilder("build provided module list").use {
    val providedModuleFile = context.paths.artifactDir.resolve("${context.applicationInfo.productCode}-builtinModules.json")
    Files.deleteIfExists(providedModuleFile)
    // start the product in headless mode using com.intellij.ide.plugins.BundledPluginsLister
    spanBuilder("run BundledPluginsLister").use {
      context.createProductRunner().runProduct(
        args = listOf("listBundledPlugins", providedModuleFile.toString()),
        additionalVmProperties = additionalProperties(),
        timeout = DEFAULT_TIMEOUT,
      )
    }

    context.productProperties.customizeBuiltinModules(context = context, builtinModulesFile = providedModuleFile)
    val builtinModuleData = try {
      readBuiltinModulesFile(providedModuleFile)
    }
    catch (_: NoSuchFileException) {
      throw IllegalStateException("Failed to build provided modules list: $providedModuleFile doesn't exist")
    }

    context.notifyArtifactBuilt(providedModuleFile)
    builtinModuleData
  }
}

/**
JDK17 falls back to `?` which is normal dir name. But JDK21 falls back to the `$HOME` which is `/` making all paths absolute causing permission
problems. The script we start has a proper home directory passed via property, but it is not implicitly passed to the subprocesses, so we need to
do this explicitly.

@see https://youtrack.jetbrains.com/issue/IJPL-203604
 **/
internal fun additionalProperties(): VmProperties = VmProperties(mapOf("user.home" to System.getProperty("user.home")))

/**
 * Builds the distributions and returns the packed content, in the shape the content checks read.
 *
 * The result is `null` when the build skips the product distributions, because `intellij.build.target.os` is
 * [BuildOptions.OS_NONE]. Such a build packs the plugins to publish and nothing else.
 */
fun buildDistributions(context: BuildContext): ProjectedContentReport? = block("build distributions") {
  if (context.options.planOnlyPackaging) {
    checkPlanOnlyPackagingPreconditions(context)
  }
  prepareDistributionBuild(context)

  val distributionState = context.distributionState()

  taskScope {
    // the headless IDE start is expensive, so it runs beside the JAR packing
    fork("provided module list") { context.builtinModules() }

    createMavenArtifactJob(distributionState.platformLayout, context)

    if (!context.shouldBuildDistributions()) {
      Span.current().addEvent("skip building product distributions because 'intellij.build.target.os' property is set to '${BuildOptions.OS_NONE}'")
      val pluginsToPublish = getPluginLayoutsByJpsModuleNames(
        modules = context.productProperties.productLayout.pluginModulesToPublish,
        productLayout = context.productProperties.productLayout,
        toPublish = true,
      )
      val searchableOptionSet = if (context.isStepSkipped(BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP)) {
        null
      }
      else {
        buildSearchableOptionsForAllPlugins(
          context = context,
          pluginsToPublish = if (context.productProperties.productLayout.buildSearchableOptionsForPluginsToPublish) {
            pluginsToPublish
          }
          else {
            emptyList()
          },
        )
      }
      buildNonBundledPlugins(
        pluginsToPublish = pluginsToPublish,
        compressPluginArchive = context.options.compressZipFiles,
        platformEntriesProvider = null,
        state = distributionState,
        searchableOptionSet = searchableOptionSet,
        isUpdateFromSources = false,
        descriptorCacheContainer = distributionState.platformLayout.descriptorCacheContainer,
        context = context,
      )
      join()
      return@taskScope null
    }

    val contentReport = spanBuilder("build platform and plugin JARs").use {
      val contentReport = buildDistribution(context)
      if (context.productProperties.buildSourcesArchive) {
        buildSourcesArchive(modules = getIncludedModules(contentReport.bundled()), context = context)
      }
      contentReport
    }

    layoutShared(context)

    val projectedContentReport = spanBuilder("project content report").use {
      projectContentReport(contentReport = contentReport, context = context)
    }

    val distDirs = buildOsSpecificDistributions(context)

    lookForJunkFiles(context = context, paths = listOf(context.paths.distAllDir) + distDirs.map { it.outDir })

    fork("generate software bill of materials") {
      context.executeStep(spanBuilder("generate software bill of materials"), SoftwareBillOfMaterials.STEP_ID) {
        SoftwareBillOfMaterialsImpl(context = context, distributions = distDirs, distributionFiles = contentReport.bundled().toList()).generate()
      }
    }

    if (context.productProperties.buildCrossPlatformDistribution) {
      if (distDirs.size == SUPPORTED_DISTRIBUTIONS.size) {
        context.executeStep(spanBuilder("build cross-platform distribution"), BuildOptions.CROSS_PLATFORM_DISTRIBUTION_STEP) {
          buildCrossPlatformZip(distDirs, context, contentReport, distributionState.platformLayout)
        }
      }
      else {
        Span.current().addEvent("skip building cross-platform distribution because some OS/arch-specific distributions were skipped")
      }
    }

    join()
    logFreeDiskSpace("after building distributions", context)
    projectedContentReport
  }
}

/**
 * The steps that every distribution build runs first: the build number report, the check of the product properties,
 * `dependencies.txt` and the compilation of the production modules.
 */
internal fun prepareDistributionBuild(context: BuildContext) {
  context.reportDistributionBuildNumber()

  taskScope {
    fork("check product properties") { checkProductProperties(context) }

    fork("copy dependencies file") { copyDependenciesFile(context) }
    join()
  }

  logFreeDiskSpace("before compilation", context)
  context.compileProductionModules()
  logFreeDiskSpace("after compilation", context)
}

/**
 * Fails when a step of the build reads a file that [BuildOptions.planOnlyPackaging] does not write.
 *
 * An OS-specific distribution and a plugin archive copy the packed jars. The searchable options and scrambling run the
 * packed product or read its jars. Bazel writes the plugins that it builds. Signing reads and writes the native files.
 */
internal fun checkPlanOnlyPackagingPreconditions(context: BuildContext) {
  val problems = ArrayList<String>()
  for (step in listOf(BuildOptions.OS_SPECIFIC_DISTRIBUTIONS_STEP, BuildOptions.ARCHIVE_PLUGINS, BuildOptions.SEARCHABLE_OPTIONS_INDEX_STEP)) {
    if (!context.isStepSkipped(step)) {
      problems.add("the step '$step' is not skipped")
    }
  }
  if (!context.isStepSkipped(BuildOptions.SCRAMBLING_STEP) && context.proprietaryBuildTools.scrambleTool != null) {
    problems.add("the step '${BuildOptions.SCRAMBLING_STEP}' is not skipped, and the build has a scramble tool")
  }
  if (context.options.buildPluginsByBazel) {
    problems.add("the option 'buildPluginsByBazel' is on")
  }
  val signNativeFileMode = context.proprietaryBuildTools.signTool.signNativeFileMode
  if (signNativeFileMode != SignNativeFileMode.DISABLED) {
    problems.add("the sign tool signs native files in the mode $signNativeFileMode")
  }
  check(problems.isEmpty()) {
    "The option 'planOnlyPackaging' writes no jar, but the build reads packed files: ${problems.joinToString(separator = "; ")}"
  }
}

@Suppress("DEPRECATION")
private fun checkProductProperties(context: BuildContext) {
  checkProductLayout(context)

  val properties = context.productProperties
  val imagesDirectoryPath = properties.imagesDirectoryPath
  if (imagesDirectoryPath != null) {
    checkPaths(listOf(imagesDirectoryPath), "productProperties.imagesDirectoryPath")
    verifyThatProductImageFilesExist(imagesDirectoryPath, context)
  }
  checkPaths(properties.brandingResourcePaths, "productProperties.brandingResourcePaths")
  checkPaths(properties.additionalIDEPropertiesFilePaths, "productProperties.additionalIDEPropertiesFilePaths")
  checkPaths(properties.additionalDirectoriesWithLicenses, "productProperties.additionalDirectoriesWithLicenses")
  checkModule(properties.applicationInfoModule, "productProperties.applicationInfoModule", context)
  val outputProvider = context.outputProvider
  properties.embeddedFrontendRootModule?.let { embeddedFrontendRootModule ->
    checkModule(embeddedFrontendRootModule, "productProperties.embeddedFrontendRootModule", context)
    if (findProductModulesFile(embeddedFrontendRootModule, outputProvider) == null) {
      context.messages.logErrorAndThrow(
        "Cannot find product-modules.xml file in sources of '$embeddedFrontendRootModule' module specified as " +
        "'productProperties.embeddedFrontendRootModule'."
      )
    }
  }
  properties.rootModuleForModularLoader?.let { rootModule ->
    checkModule(rootModule, "productProperties.rootModuleForModularLoader", context)
    if (!properties.loadAllBundledPluginsWithModularLoader && properties.productLayout.bundledPluginModules.isNotEmpty()) {
      context.messages.logErrorAndThrow(
        """
        |'${properties.javaClass.name}' uses module-based loader, so the following bundled plugins must be specified in product-modules.xml file 
        |located in '$rootModule', not via 'productLayout.bundledPluginModules' property: 
        |${properties.productLayout.bundledPluginModules.joinToString("\n")}
        |""".trimMargin()
      )
    }
  }

  checkModules(properties.modulesToCompileTests, "productProperties.modulesToCompileTests", outputProvider)

  context.windowsDistributionCustomizer?.let { winCustomizer ->
    checkPaths(listOfNotNull(winCustomizer.icoPath), "productProperties.windowsCustomizer.icoPath")
    checkPaths(listOfNotNull(winCustomizer.icoPathForEAP), "productProperties.windowsCustomizer.icoPathForEAP")
    checkPaths(listOfNotNull(winCustomizer.installerImagesPath), "productProperties.windowsCustomizer.installerImagesPath")
  }

  context.linuxDistributionCustomizer?.let { linuxDistributionCustomizer ->
    checkPaths(listOfNotNull(linuxDistributionCustomizer.iconPngPath), "productProperties.linuxCustomizer.iconPngPath")
    checkPaths(listOfNotNull(linuxDistributionCustomizer.iconPngPathForEAP), "productProperties.linuxCustomizer.iconPngPathForEAP")
  }

  context.macDistributionCustomizer?.let { macCustomizer ->
    checkNotNull(macCustomizer.bundleIdentifier) {
      "Mandatory property '${"productProperties.macCustomizer.bundleIdentifier"}' is not specified"
    }
    checkPaths(listOfNotNull(macCustomizer.icnsPath), "productProperties.macCustomizer.icnsPath")
    checkPaths(listOfNotNull(macCustomizer.icnsPathForEAP), "productProperties.macCustomizer.icnsPathForEAP")
    @Suppress("DEPRECATION")
    checkPaths(listOfNotNull(macCustomizer.icnsPathForAlternativeIcon), "productProperties.macCustomizer.icnsPathForAlternativeIcon")
    @Suppress("DEPRECATION")
    checkPaths(
      listOfNotNull(macCustomizer.icnsPathForAlternativeIconForEAP),
      "productProperties.macCustomizer.icnsPathForAlternativeIconForEAP"
    )
    context.executeStep(spanBuilder("check .dmg images"), BuildOptions.MAC_DMG_STEP) {
      checkPaths(listOfNotNull(macCustomizer.dmgImagePath), "productProperties.macCustomizer.dmgImagePath")
      checkPaths(listOfNotNull(macCustomizer.dmgImagePathForEAP), "productProperties.macCustomizer.dmgImagePathForEAP")
    }
  }

  checkModules(properties.mavenArtifacts.additionalModules, "productProperties.mavenArtifacts.additionalModules", outputProvider)
  checkModules(properties.mavenArtifacts.squashedModules, "productProperties.mavenArtifacts.squashedModules", outputProvider)
  if (context.productProperties.scrambleMainJar) {
    context.proprietaryBuildTools.scrambleTool?.let {
      checkModules(modules = it.namesOfModulesRequiredToBeScrambled, fieldName = "ProprietaryBuildTools.scrambleTool.namesOfModulesRequiredToBeScrambled", outputProvider)
    }
  }
  checkModules(properties.contentModulesToScramble, "productProperties.contentModulesToScramble", outputProvider)
  if (properties.contentModulesToScramble.isNotEmpty() && !properties.scrambleMainJar) {
    context.messages.logErrorAndThrow("productProperties.contentModulesToScramble specifies some modules, but productProperties.scrambleMainJar is not set to true")
  }
}

private fun checkProductLayout(context: BuildContext) {
  val layout = context.productProperties.productLayout
  // todo mainJarName type specified as not-null - does it work?
  val messages = context.messages

  val pluginLayouts = layout.pluginLayouts.value
  checkPluginDuplicates(pluginLayouts)
  checkPluginModules(context.getBundledPluginModules(), "effective bundled plugin modules", context)
  checkPluginModules(layout.pluginModulesToPublish, "productProperties.productLayout.pluginModulesToPublish", context)
  checkPluginModules(layout.compatiblePluginsToIgnore, "productProperties.productLayout.compatiblePluginsToIgnore", context)
  checkPluginModules(layout.pluginModulesWithoutSearchableOptions, "productProperties.productLayout.pluginModulesWithoutSearchableOptions", context)
  if (!layout.buildAllCompatiblePlugins && !layout.compatiblePluginsToIgnore.isEmpty()) {
    messages.warning(
      "layout.buildAllCompatiblePlugins option isn't enabled. Value of " +
      "layout.compatiblePluginsToIgnore property will be ignored (${layout.compatiblePluginsToIgnore})"
    )
  }
  if (layout.buildAllCompatiblePlugins && !layout.compatiblePluginsToIgnore.isEmpty()) {
    checkPluginModules(layout.compatiblePluginsToIgnore, "productProperties.productLayout.compatiblePluginsToIgnore", context)
  }
  if (!context.shouldBuildDistributions() && layout.buildAllCompatiblePlugins) {
    messages.warning(
      "Distribution is not going to build. Hence all compatible plugins won't be built despite " +
      "layout.buildAllCompatiblePlugins option is enabled. layout.pluginModulesToPublish will be used (" +
      layout.pluginModulesToPublish + ")"
    )
  }
  check(
    !layout.prepareCustomPluginRepositoryForPublishedPlugins ||
    !layout.pluginModulesToPublish.isEmpty() ||
    layout.buildAllCompatiblePlugins
  ) {
    "productProperties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins option is enabled" +
    " but no pluginModulesToPublish are specified"
  }
  val outputProvider = context.outputProvider
  checkModules(layout.productImplementationModules, "productProperties.productLayout.productImplementationModules", outputProvider)
  for (plugin in pluginLayouts) {
    checkBaseLayout(plugin, "'${plugin.mainModule}' plugin", context)
  }
  checkPlatformSpecificPluginResources(pluginLayouts, layout.pluginModulesToPublish)
}

private fun checkBaseLayout(layout: BaseLayout, description: String, context: CompilationContext) {
  val outputProvider = context.outputProvider
  checkModules(layout.includedModules.asSequence().map { it.moduleName }.distinct().toList(), "moduleJars in $description", outputProvider)
  checkModules(layout.resourcePaths.map { it.moduleName }, "resourcePaths in $description", outputProvider)
  checkModules(layout.moduleExcludes.keys, "moduleExcludes in $description", outputProvider)

  checkProjectLibraries(names = layout.includedProjectLibraries.map { it.libraryName }, fieldName = "includedProjectLibraries in $description", context)

  for ((moduleName, libraryName) in layout.includedModuleLibraries) {
    checkModules(listOf(moduleName), "includedModuleLibraries in $description", outputProvider)
    check(context.outputProvider.findRequiredModule(moduleName).libraryCollection.libraries.any { getLibraryFileName(it) == libraryName }) {
      "Cannot find library '$libraryName' in '$moduleName' (used in $description)"
    }
  }

  if (layout is PluginLayout) {
    checkModules(modules = layout.excludedModuleLibraries.keys, fieldName = "excludeModuleLibrary in $description", outputProvider)
    for ((moduleName, libraryNames) in layout.excludedModuleLibraries) {
      val libraries = context.outputProvider.findRequiredModule(moduleName).libraryCollection.libraries
      for (libraryName in libraryNames) {
        check(libraries.any { getLibraryFileName(it) == libraryName }) {
          "Cannot find library '$libraryName' in module '$moduleName' (used in 'excludeModuleLibrary' in $description)"
        }
      }
    }

    checkModules(modules = layout.modulesWithExcludedModuleLibraries, fieldName = "modulesWithExcludedModuleLibraries in $description", outputProvider = outputProvider)
  }
}

private fun checkPluginDuplicates(nonTrivialPlugins: List<PluginLayout>) {
  val pluginsGroupedByMainModule = nonTrivialPlugins.groupBy { it.mainModule to it.bundlingRestrictions }.values
  for (duplicatedPlugins in pluginsGroupedByMainModule) {
    check(duplicatedPlugins.size <= 1) {
      "Duplicated plugin description in productLayout.pluginLayouts: main module ${duplicatedPlugins.first().mainModule}"
    }
  }

  // indexing-shared-ultimate has a separate layout for bundled and public plugins
  val duplicateDirectoryNameExceptions = setOf("indexing-shared-ultimate")

  val pluginsGroupedByDirectoryName = nonTrivialPlugins.groupBy { it.directoryName to it.bundlingRestrictions }.values
  for (duplicatedPlugins in pluginsGroupedByDirectoryName) {
    val pluginDirectoryName = duplicatedPlugins.first().directoryName
    if (duplicateDirectoryNameExceptions.contains(pluginDirectoryName)) {
      continue
    }

    check(duplicatedPlugins.size <= 1) {
      "Duplicated plugin description in productLayout.pluginLayouts: directory name '$pluginDirectoryName', main modules: ${duplicatedPlugins.joinToString { it.mainModule }}"
    }
  }
}

private fun checkModules(modules: Collection<String>?, fieldName: String, outputProvider: ModuleOutputProvider) {
  if (modules != null) {
    val unknownModules = modules.filter { outputProvider.findModule(it) == null }
    check(unknownModules.isEmpty()) {
      "The following modules from $fieldName aren't found in the project: $unknownModules, ensure you use module name instead of plugin id"
    }
  }
}

private fun checkModule(moduleName: String?, fieldName: String, context: CompilationContext) {
  if (moduleName != null && context.outputProvider.findModule(moduleName) == null) {
    context.messages.logErrorAndThrow("Module '$moduleName' from $fieldName isn't found in the project")
  }
}

private fun checkPluginModules(pluginModules: Collection<String>?, fieldName: String, context: BuildContext) {
  if (pluginModules == null) {
    return
  }

  checkModules(modules = pluginModules, fieldName = fieldName, outputProvider = context.outputProvider)

  val unknownBundledPluginModules = pluginModules.filter { name ->
    context.outputProvider.findModule(name)?.let { context.outputProvider.findFileInModuleSources(it, PLUGIN_XML_RELATIVE_PATH) } == null
  }
  check(unknownBundledPluginModules.isEmpty()) {
    "The following modules from $fieldName don't contain META-INF/plugin.xml file and aren't specified as optional plugin modules " +
    "in productProperties.productLayout.pluginLayouts: ${unknownBundledPluginModules.joinToString()}."
  }
}

private fun checkPaths(paths: Collection<Path>, propertyName: String) {
  val nonExistingFiles = paths.filter { Files.notExists(it) }
  check(nonExistingFiles.isEmpty()) {
    "$propertyName contains non-existing files: ${nonExistingFiles.joinToString()}"
  }
}

private fun logFreeDiskSpace(phase: String, context: CompilationContext) {
  if (context.options.printFreeSpace) {
    logFreeDiskSpace(context.paths.buildOutputDir, phase)
  }
}

internal fun buildCrossPlatformZip(
  distResults: List<DistributionForOsTaskResult>,
  context: BuildContext,
  contentReport: ContentReport? = null,
  platformLayout: PlatformLayout? = null,
  builtinModules: BuiltinModulesFileData? = context.builtinModules(),
  bootClassPathJarNames: List<String> = context.bootClassPathJarNames,
  crossPlatformPlugins: Pair<Path?, List<PluginBuildDescriptor>> = buildCrossPlatformOnlyPlugins(context),
): Path {
  val executableName = context.productProperties.baseFileName
  val executableName64 = context.add64IfNeeded(executableName)

  val productJson = generateProductInfoJson(
    relativePathToBin = "bin",
    builtinModules = builtinModules,
    launch = sequenceOf(JvmArchitecture.x64, JvmArchitecture.aarch64).flatMap { arch ->
      listOf(
        ProductInfoLaunchData.create(
          os = OsFamily.WINDOWS.osName,
          arch = arch.dirName,
          launcherPath = "bin/${executableName}.bat",
          javaExecutablePath = null,
          vmOptionsFilePath = "bin/win/${executableName64}.exe.vmoptions",
          bootClassPathJarNames = bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.WINDOWS, arch, isPortableDist = true),
          mainClass = context.ideMainClassName,
        ),
        ProductInfoLaunchData.create(
          os = OsFamily.LINUX.osName,
          arch = arch.dirName,
          launcherPath = "bin/${executableName}.sh",
          javaExecutablePath = null,
          vmOptionsFilePath = "bin/linux/${executableName64}.vmoptions",
          bootClassPathJarNames = bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.LINUX, arch, isPortableDist = true),
          mainClass = context.ideMainClassName,
          startupWmClass = getLinuxFrameClass(context),
        ),
        ProductInfoLaunchData.create(
          os = OsFamily.MACOS.osName,
          arch = arch.dirName,
          launcherPath = "bin/${executableName}.sh",
          javaExecutablePath = null,
          vmOptionsFilePath = "bin/mac/${executableName}.vmoptions",
          bootClassPathJarNames = bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.MACOS, arch, isPortableDist = true),
          mainClass = context.ideMainClassName,
        )
      )
    }.toList(),
    context,
  )

  val (crossPlatformPluginsDir, crossPlatformBuiltPlugins) = crossPlatformPlugins
  val isBazelDist = contentReport == null && platformLayout == null

  val runtimeModuleRepositoryDirPath = if (context.generateRuntimeModuleRepository) {
    if (contentReport != null && platformLayout != null) {
      spanBuilder("generate runtime repository for cross-platform distribution").use {
        generateCrossPlatformRepository(
          contentReport = contentReport,
          platformLayout = platformLayout,
          context = context,
          crossPlatformPluginsDir = crossPlatformPluginsDir,
          crossPlatformBuiltPlugins = crossPlatformBuiltPlugins,
        )
      }
    }
    else {
      spanBuilder("generate runtime repository for cross-platform Bazel distribution").use {
        generateCrossPlatformRepositoryFromBazelDist(
          distResults = distResults,
          context = context,
          crossPlatformPluginsDir = crossPlatformPluginsDir,
          crossPlatformBuiltPlugins = crossPlatformBuiltPlugins,
        )
      }
    }
  }
  else {
    null
  }

  val zipFileName = context.productProperties.getCrossPlatformZipFileName(context.applicationInfo, context.buildNumber)
  val targetFile = context.paths.artifactDir.resolve(zipFileName)
  val extraFiles = mutableMapOf(
    "dependencies.txt" to copyDependenciesFile(context),
  )
  if (runtimeModuleRepositoryDirPath != null) {
    runtimeModuleRepositoryDirPath.listDirectoryEntries().forEach { file ->
      extraFiles.put("$RUNTIME_REPOSITORY_MODULES_DIR_NAME/${file.fileName}", file)
    }
  }

  crossPlatformZip(
    distResults = distResults.filter { it.libc != LinuxLibcImpl.MUSL },
    targetFile = targetFile,
    productJson = productJson,
    extraFiles = extraFiles,
    crossPlatformPluginsDir = crossPlatformPluginsDir,
    crossPlatformBuiltPlugins = crossPlatformBuiltPlugins,
    context = context,
    canonicalizeSharedNativeFiles = isBazelDist,
  )

  validateProductJson(targetFile, pathInArchive = "", context)

  context.notifyArtifactBuilt(targetFile)
  return targetFile
}

fun getCrossPlatformOnlyBundledPlugins(context: BuildContext): List<PluginLayout> {
  val bundledPluginModules = context.getBundledPluginModules().toSet()
  return context.productProperties.productLayout.pluginLayouts.value
    .filter {
      it.bundlingRestrictions.includeInDistribution == PluginDistribution.CROSS_PLATFORM_DIST_ONLY &&
      it.mainModule in bundledPluginModules
    }
}

private fun buildCrossPlatformOnlyPlugins(context: BuildContext): Pair<Path?, List<PluginBuildDescriptor>> {
  val crossPlatformPlugins = getCrossPlatformOnlyBundledPlugins(context)

  if (crossPlatformPlugins.isEmpty()) {
    return null to emptyList()
  }

  val targetDir = context.paths.tempDir.resolve("cross-platform-only-plugins")

  val mainModuleToPluginLayout = crossPlatformPlugins.associateBy { it.mainModule }
  val builtPlugins = spanBuilder("build cross-platform-only plugins")
    .setAttribute("count", crossPlatformPlugins.size.toLong())
    .use {
      val state = context.distributionState()
      buildPlugins(
        plugins = crossPlatformPlugins,
        os = null,
        arch = null,
        targetDir = targetDir,
        state = state,
        platformEntriesProvider = null,
        searchableOptionSet = null,
        descriptorCacheContainer = state.platformLayout.descriptorCacheContainer,
        context = context,
      )
    }

  val descriptorsOfBuiltPlugins = builtPlugins.map { buildResult ->
    PluginBuildDescriptor(mainModuleToPluginLayout.getValue(buildResult.mainModule), buildResult)
  }
  return targetDir to descriptorsOfBuiltPlugins
}

internal fun checkClassFiles(root: Path, isDistAll: Boolean, context: BuildContext) {
  // version checking patterns are only for dist all (all non-os and non-arch specific files)
  if (!isDistAll) {
    return
  }

  context.executeStep(spanBuilder("checkClassFiles"), BuildOptions.VERIFY_CLASS_FILE_VERSIONS) { span ->
    val ruleFiles = context.productProperties.classFileRules
    span.setAttribute(AttributeKey.stringArrayKey("ruleFiles"), ruleFiles.map { it.toString() })
    if (ruleFiles.isNotEmpty()) {
      checkClassFiles(tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"), ruleFiles = ruleFiles, root = root)
    }
  }
}

private fun checkPlatformSpecificPluginResources(pluginLayouts: List<PluginLayout>, pluginModulesToPublish: Set<String>) {
  val offenders = pluginLayouts.filter {
    it.hasPlatformSpecificResources
    && it.mainModule in pluginModulesToPublish
    && !pluginLayouts.any { p -> p.bundlingRestrictions == PluginBundlingRestrictions.MARKETPLACE && p.mainModule == it.mainModule }
  }

  check(offenders.isEmpty()) {
    "Non-bundled plugins are not allowed yet to specify platform-specific resources. Offenders:\n  ${offenders.joinToString("  \n")}"
  }
}

internal fun getOsDistributionBuilder(os: OsFamily, libcImpl: LibcImpl, ideaProperties: CharSequence? = null, context: BuildContext): OsSpecificDistributionBuilder? {
  return when (os) {
    OsFamily.WINDOWS -> context.windowsDistributionCustomizer?.let {
      WindowsDistributionBuilder(customizer = it, ideaProperties = ideaProperties, context = context)
    }
    OsFamily.MACOS -> context.macDistributionCustomizer?.let {
      MacDistributionBuilder(customizer = it, ideaProperties = ideaProperties, context = context)
    }
    OsFamily.LINUX -> context.linuxDistributionCustomizer?.let {
      LinuxDistributionBuilder(customizer = it, ideaProperties = ideaProperties, targetLibcImpl = libcImpl as LinuxLibcImpl, context = context)
    }
    OsFamily.OHOS -> context.ohosDistributionCustomizer?.let {
      OhosDistributionBuilder(customizer = it, ideaProperties = ideaProperties, context = context)
    }
  }
}

internal fun getLinuxFrameClass(context: BuildContext): String = linuxFrameClass(context.applicationInfo.productNameWithEdition)

// keep in sync with AppUIUtil#getFrameClass
internal fun linuxFrameClass(productNameWithEdition: String): String {
  val name = productNameWithEdition
    .lowercase()
    .replace(' ', '-')
    .replace("intellij-idea", "idea")
    .replace("android-studio", "studio")
    .replace("-community-edition", "-ce")
    .replace("-ultimate-edition", "")
    .replace("-professional-edition", "")
  return if (name.startsWith("jetbrains-")) name else "jetbrains-$name"
}

private fun crossPlatformZip(
  distResults: List<DistributionForOsTaskResult>,
  targetFile: Path,
  productJson: String,
  extraFiles: Map<String, Path>,
  crossPlatformPluginsDir: Path?,
  crossPlatformBuiltPlugins: List<PluginBuildDescriptor>,
  context: BuildContext,
  canonicalizeSharedNativeFiles: Boolean = false,
) {
  val executableName = context.productProperties.baseFileName
  val executableName64 = context.add64IfNeeded(executableName)

  val winX64DistDir = distResults.first { it.builder.targetOs == OsFamily.WINDOWS && it.arch == JvmArchitecture.x64 }.outDir
  val macArm64DistDir = distResults.first { it.builder.targetOs == OsFamily.MACOS && it.arch == JvmArchitecture.aarch64 }.outDir
  val linuxX64DistDir = distResults.first { it.builder.targetOs == OsFamily.LINUX && it.arch == JvmArchitecture.x64 && it.libc == LinuxLibcImpl.GLIBC }.outDir

  val distPatterns = distResults.flatMap {
    it.builder.generateExecutableFilesMatchers(includeRuntime = false, JvmArchitecture.x64).keys +
    it.builder.generateExecutableFilesMatchers(includeRuntime = false, JvmArchitecture.aarch64).keys
  }

  val crossPlatformPluginDirNames = crossPlatformBuiltPlugins.mapTo(HashSet()) { it.layout.directoryName }

  val fileSystem = FileSystems.getDefault()
  val crossPlatformPluginPatterns = crossPlatformBuiltPlugins
    .flatMap { descriptor ->
      descriptor.layout.executableDeclarations.map { declaration ->
        fileSystem.getPathMatcher("glob:plugins/${descriptor.layout.directoryName}/${declaration.path}")
      }
    }

  val entryCustomizer: (ZipArchiveEntry, Path, String) -> Unit = { entry, _, relativePathString ->
    // distPatterns are authored flat relative to a per-OS dist root (e.g. "bin/fsnotifier"), matching the
    // caller-supplied relative path, while bin content is written under a nested "bin/<os>/<arch>/" prefix in the zip.
    // crossPlatformPluginPatterns are authored relative to the zip root ("plugins/<dir>/<pattern>"), so they must
    // match the full entry name instead. Matching both families against the same path breaks one of them.
    val relativePath = Path.of(relativePathString)
    val entryPath = Path.of(entry.name)
    if (distPatterns.any { it.matches(relativePath) } || crossPlatformPluginPatterns.any { it.matches(entryPath) }) {
      entry.unixMode = executableFileUnixMode
    }
  }

  writeNewFile(targetFile) { outFileChannel ->
    NoDuplicateZipArchiveOutputStream(outFileChannel, context.options.compressZipFiles).use { out ->
      out.setUseZip64(
        if (context.options.useZip64ForCrossPlatformDistribution) {
          Zip64Mode.AlwaysWithCompatibility
        }
        else {
          Zip64Mode.Never
        }
      )

      // for the `bin/` directory layout, see `PathManager.getBinDirectories(Path)`

      out.entryToDir(winX64DistDir.resolve("bin/${executableName}.bat"), "bin")
      out.entryToDir(linuxX64DistDir.resolve("bin/${executableName}.sh"), "bin", executableFileUnixMode)

      out.entryToDir(winX64DistDir.resolve("bin/idea.properties"), "bin/win")
      out.entryToDir(macArm64DistDir.resolve("bin/idea.properties"), "bin/mac")
      out.entryToDir(linuxX64DistDir.resolve("bin/idea.properties"), "bin/linux")

      out.entryToDir(winX64DistDir.resolve("bin/${executableName64}.exe.vmoptions"), "bin/win")
      out.entryToDir(macArm64DistDir.resolve("bin/${executableName}.vmoptions"), "bin/mac")
      out.entryToDir(linuxX64DistDir.resolve("bin/${executableName64}.vmoptions"), "bin/linux")

      if (context.applicationInfo.svgRelativePath != null &&
          !context.paths.distAllDir.resolve("bin/${executableName}.svg").exists()
      ) {
        val svgFile = linuxX64DistDir.resolve("bin/${executableName}.svg")
        if (svgFile.exists()) {
          out.entryToDir(svgFile, "bin")
        }
      }

      val zipFileUniqueGuard = HashMap<String, DistFileContent>()

      val nonConflictingBinDirs = when (context.applicationInfo.productCode) {
        "CL" -> listOf("clang/", "cmake/", "gdb/", "lldb/", "mingw/", "ninja/", "profiler/")
        else -> emptyList()
      }
      val binEntryCustomizer = { entry: ZipArchiveEntry, path: Path, relative: String ->
        entryCustomizer.invoke(entry, path, "bin/${relative}")
      }
      for (result in distResults) {
        val prefix = "bin/${result.builder.targetOs.dirName}/${result.arch.dirName}/"
        out.dir(
          startDir = result.outDir.resolve("bin"),
          prefix = prefix,
          fileFilter = { _, relPath ->
            relPath != "brokenPlugins.db" &&
            !(relPath.startsWith(executableName) && relPath.endsWith(".exe")) &&
            relPath != "${executableName}.bat" &&
            relPath != executableName &&
            relPath != "${executableName}.sh" &&
            relPath != "${executableName}.svg" &&
            relPath != "idea.properties" &&
            !relPath.endsWith(".vmoptions") &&
            !relPath.startsWith("repair") &&
            !relPath.startsWith("restart") &&
            !nonConflictingBinDirs.any(relPath::startsWith)
          },
          entryCustomizer = binEntryCustomizer,
        )

        out.dir(
          startDir = result.outDir.resolve("bin"),
          prefix = "bin/",
          fileFilter = { file, relPath ->
            nonConflictingBinDirs.any(relPath::startsWith) &&
            filterFileIfAlreadyInZip(relPath, file, zipFileUniqueGuard)
          },
          entryCustomizer = binEntryCustomizer,
        )
      }

      out.dir(
        startDir = context.paths.distAllDir,
        prefix = "",
        fileFilter = { _, relPath -> relPath != "bin/idea.properties" },
        entryCustomizer = entryCustomizer,
      )

      if (crossPlatformPluginsDir != null) {
        out.dir(
          startDir = crossPlatformPluginsDir,
          prefix = "plugins/",
          fileFilter = { _, _ -> true },
          entryCustomizer = entryCustomizer,
        )
      }

      // not extracted into product properties because it (hopefully) will become obsolete soon
      val productFilter = when {
        context.applicationInfo.fullProductName.contains("Rider") -> { dist, _, relPath ->
          !relPath.startsWith("tools/") || dist.builder.targetOs == OsFamily.WINDOWS && dist.arch == JvmArchitecture.x64
        }
        else -> { _: DistributionForOsTaskResult, _: Path, _: String -> true }
      }

      val canonicalNativeDistCache = HashMap<String, DistributionForOsTaskResult>()
      distResults.forEach {
        out.dir(
          startDir = it.outDir,
          prefix = "",
          fileFilter = { file, relPath ->
            if (relPath.startsWith("bin/") ||
                relPath.startsWith("help/") ||
                relPath.startsWith("jbr/") ||
                relPath.startsWith("jre/") ||
                relPath == "jbr" ||
                relPath == "jre" ||
                relPath == "core-classpath.txt" ||
                relPath == "fingerprint.txt" ||
                relPath == PRODUCT_INFO_FILE_NAME ||
                relPath == MODULE_DESCRIPTORS_JAR_PATH ||
                relPath == MODULE_DESCRIPTORS_COMPACT_PATH ||
                relPath == PLUGIN_CLASSPATH ||
                relPath.startsWith("bin/remote-dev-server") ||
                relPath.startsWith("license/remote-dev-server") ||
                relPath.startsWith("plugins/remote-dev-server") ||
                relPath.startsWith("MacOS/") ||
                relPath.startsWith("Resources/") ||
                relPath.startsWith("Info.plist") ||
                relPath.startsWith("Helpers/") ||
                relPath.startsWith("lib/build-marker") ||
                crossPlatformPluginDirNames.any { dir -> relPath.startsWith("plugins/$dir/") } ||
                !productFilter(it, file, relPath)
            ) {
              return@dir false
            }
            if (canonicalizeSharedNativeFiles) {
              val preferredOs = preferredOsForSharedNativeFile(relPath, file)
              if (preferredOs != null) {
                val canonicalDist = canonicalNativeDistCache.computeIfAbsent(relPath) {
                  canonicalDistForSharedNativeFile(relPath, preferredOs, distResults)
                }
                if (canonicalDist !== it) {
                  return@dir false
                }
              }
            }
            filterFileIfAlreadyInZip(relPath, file, zipFileUniqueGuard)
          },
          entryCustomizer = entryCustomizer,
        )
      }

      val distFiles = context.getDistFiles(os = null, arch = null, libcImpl = null)
      for (distFile in distFiles) {
        // Linux and Windows: we don't add specific dist dirs for ARM, so, copy dist files explicitly.
        // macOS: we don't copy dist files to avoid an extra copy operation
        val content = distFile.content

        // Skip OS-specific plugin-classpath.txt; not published in cross-platform SDK
        if (distFile.relativePath == PLUGIN_CLASSPATH && distFile.os != null) continue

        if (zipFileUniqueGuard.putIfAbsent(distFile.relativePath, content) == null) {
          when (content) {
            is LocalDistFileContent -> out.entry(distFile.relativePath, content.file)
            is InMemoryDistFileContent -> out.entry(distFile.relativePath, content.readAllBytes())
          }
        }
      }

      for ((p, f) in extraFiles) {
        out.entry(p, f)
      }

      out.entry(PRODUCT_INFO_FILE_NAME, productJson.encodeToByteArray())
    }
  }
}

private val NON_NATIVE_EXTENSIONS: Set<String> = setOf(
  "bat", "c", "cfg", "class", "cmd", "cpp", "css", "csv", "dtd", "eot", "gif", "gz", "h", "hpp",
  "html", "ico", "ini", "jar", "java", "js", "json", "kt", "map", "md", "png", "properties", "pxd",
  "py", "pyi", "pyx", "rst", "sh", "sql", "svg", "tar", "toml", "ts", "ttf", "txt", "typed", "woff",
  "woff2", "xml", "xsd", "xsl", "xslt", "yaml", "yml", "zip",
)

private fun preferredOsForSharedNativeFile(relPath: String, file: Path): OsFamily? {
  val fileName = relPath.substringAfterLast('/')
  val ext = fileName.substringAfterLast('.', missingDelimiterValue = "").lowercase(Locale.ROOT)
  return when (ext) {
    "dll", "exe" -> OsFamily.WINDOWS
    "dylib", "jnilib" -> OsFamily.MACOS
    "so" -> if (isMachOBinary(file)) OsFamily.MACOS else OsFamily.LINUX
    in NON_NATIVE_EXTENSIONS -> null
    else -> if (isMachOBinary(file)) OsFamily.MACOS else null
  }
}

private fun isMachOBinary(file: Path): Boolean {
  val header = ByteArray(8)
  val read = try {
    Files.newInputStream(file).use { input ->
      var total = 0
      while (total < header.size) {
        val count = input.read(header, total, header.size - total)
        if (count < 0) break
        total += count
      }
      total
    }
  }
  catch (_: Exception) {
    return false
  }
  if (read < 4) return false
  val magicBe = ((header[0].toInt() and 0xff) shl 24) or
                ((header[1].toInt() and 0xff) shl 16) or
                ((header[2].toInt() and 0xff) shl 8) or
                (header[3].toInt() and 0xff)
  return when (magicBe) {
    0xFEEDFACE.toInt(), 0xFEEDFACF.toInt(), 0xCEFAEDFE.toInt(), 0xCFFAEDFE.toInt() -> true
    0xCAFEBABE.toInt(), 0xCAFEBABF.toInt() -> {
      if (read < 8) return false
      val nfatArch = ((header[4].toInt() and 0xff) shl 24) or
                     ((header[5].toInt() and 0xff) shl 16) or
                     ((header[6].toInt() and 0xff) shl 8) or
                     (header[7].toInt() and 0xff)
      nfatArch in 1..20
    }
    else -> false
  }
}

private fun canonicalDistForSharedNativeFile(
  relPath: String,
  preferredOs: OsFamily,
  distResults: List<DistributionForOsTaskResult>,
): DistributionForOsTaskResult {
  val candidates = distResults.filter { Files.isRegularFile(it.outDir.resolve(relPath)) }
  val preferred = when (preferredOs) {
    OsFamily.WINDOWS -> candidates.firstOrNull { it.builder.targetOs == OsFamily.WINDOWS && it.arch == JvmArchitecture.x64 }
    OsFamily.MACOS -> candidates.firstOrNull { it.builder.targetOs == OsFamily.MACOS && it.arch == JvmArchitecture.aarch64 }
    OsFamily.LINUX -> candidates.firstOrNull { it.builder.targetOs == OsFamily.LINUX && it.arch == JvmArchitecture.x64 && it.libc == LinuxLibcImpl.GLIBC }
    OsFamily.OHOS -> null
  }
  return preferred
         ?: candidates.firstOrNull { it.builder.targetOs == preferredOs }
         ?: candidates.first()
}

internal fun lookForJunkFiles(context: BuildContext, paths: List<Path>) {
  val tool = NativeBinaryDownloader.getDistTool(context, "dist-installer")
  taskScope {
    for (path in paths) {
      fork("look for junk files in $path") {
        checkJunkFiles(tool = tool, root = path)
      }
    }
    join()
  }
}

// Captures information about all available inspections in a JSON format as part of an Inspectopedia project.
// This is later used by Qodana and other tools.
// Keymaps are extracted as an XML file and also used in authoring help.
internal fun buildAdditionalAuthoringArtifacts(productRunner: IntellijProductRunner, context: BuildContext) {
  context.executeStep(spanBuilder("build authoring assets"), BuildOptions.DOC_AUTHORING_ASSETS_STEP) {
    val commands = listOf(
      Pair("inspectopedia-generator", "inspections-${context.applicationInfo.productCode.lowercase()}"),
      Pair("keymap", "keymap-${context.applicationInfo.productCode.lowercase()}")
    )
    val temporaryBuildDirectory = context.paths.tempDir
    for (command in commands) {
      fork("build ${command.first}") {
        val targetPath = temporaryBuildDirectory.resolve(command.first).resolve(command.second)
        productRunner.runProduct(
          args = listOf(command.first, targetPath.toString()),
          additionalVmProperties = additionalProperties(),
          timeout = DEFAULT_TIMEOUT,
        )

        val targetFile = context.paths.artifactDir.resolve("${command.second}.zip")
        zipWithCompression(
          targetFile = targetFile,
          dirs = mapOf(targetPath to ""),
          compressionLevel = if (context.options.compressZipFiles) Deflater.DEFAULT_COMPRESSION else Deflater.NO_COMPRESSION,
        )
      }
    }
  }
}

internal fun setLastModifiedTime(directory: Path, context: BuildContext) {
  spanBuilder("update last modified time").setAttribute("dir", directory.toString()).use {
    val fileTime = FileTime.from(context.options.buildDateInSeconds, TimeUnit.SECONDS)
    Files.walkFileTree(directory, object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        Files.setLastModifiedTime(file, fileTime)
        return FileVisitResult.CONTINUE
      }
    })
  }
}

/**
 * Registers the dist files the platform layout declares with a [PlatformDistFilePlacement.RegisteredDistFiles]
 * placement, once per declaration and in declaration order. Production packaging and a complete dev build call it
 * before they copy dist files. A split fragment does not: its distribution gets the same files from the component
 * the distribution plan derives from the declarations.
 */
internal fun registerPlatformDistFiles(platformLayout: PlatformLayout, context: BuildContext) {
  for (declarations in platformLayout.distFileDeclarations.values) {
    for (declaration in declarations) {
      val placement = declaration.placement as? PlatformDistFilePlacement.RegisteredDistFiles ?: continue
      for (file in placement.distFiles(context)) {
        context.addDistFile(file)
      }
    }
  }
}

/**
 * Copies the files the platform layout declares with a [PlatformDistFilePlacement.OsSpecificFiles] placement for
 * [os] and [arch] into [distributionDir], and returns the files it wrote. The OS builders call it beside their `bin`
 * copy in production, through [OsSpecificDistributionBuilder.copyDeclaredOsSpecificFiles].
 *
 * A complete dev build calls it with [classicDev]. Then it skips a declaration that the classic dev build does not run,
 * see [org.jetbrains.intellij.build.dev.LayoutAssetSpec.runsInClassicDev].
 */
internal fun copyDeclaredOsSpecificFiles(
  platformLayout: PlatformLayout,
  distributionDir: Path,
  os: OsFamily,
  arch: JvmArchitecture,
  context: BuildContext,
  classicDev: Boolean,
): List<Path> {
  val declarations = platformLayout.distFileDeclarations[os to arch] ?: return emptyList()
  return declarations.flatMap { declaration ->
    if (classicDev && !declaration.layoutAssetSpec.runsInClassicDev()) {
      return@flatMap emptyList()
    }
    (declaration.placement as? PlatformDistFilePlacement.OsSpecificFiles)?.copy?.invoke(distributionDir, context) ?: emptyList()
  }
}

internal fun copyDistFiles(
  newDir: Path,
  os: OsFamily,
  arch: JvmArchitecture,
  libcImpl: LibcImpl,
  context: BuildContext,
) {
  for (item in context.getDistFiles(os, arch, libcImpl)) {
    val targetFile = newDir.resolve(item.relativePath)
    Files.createDirectories(targetFile.parent)
    if (item.content is LocalDistFileContent) {
      Files.copy(item.content.file, targetFile, StandardCopyOption.REPLACE_EXISTING)
      // Files.copy does not preserve attributes, so re-apply the executable bit requested by the DistFile.
      // The dev build runs binaries straight from this directory, and the Linux/macOS packagers derive the
      // archive's executable flag from the on-disk POSIX permissions of these files.
      if (item.content.isExecutable && os != OsFamily.WINDOWS) {
        NioFiles.setExecutable(targetFile)
      }
    }
    else {
      Files.newOutputStream(targetFile).use { (item.content as InMemoryDistFileContent).writeTo(it) }
    }
  }
}

internal fun generateBuildTxt(targetDirectory: Path, context: BuildContext) {
  Files.writeString(targetDirectory.resolve("build.txt"), context.fullBuildNumber)
}

internal fun copyInspectScript(context: BuildContext, distBinDir: Path) {
  val inspectScript = context.productProperties.inspectCommandName
  if (inspectScript != "inspect") {
    val targetPath = distBinDir.resolve("$inspectScript.sh")
    Files.move(distBinDir.resolve("inspect.sh"), targetPath, StandardCopyOption.REPLACE_EXISTING)
    context.patchInspectScript(targetPath)
  }
}
