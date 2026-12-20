// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import com.intellij.platform.buildScripts.concurrency.taskScope
import com.intellij.util.io.Decompressor
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.DistFile
import org.jetbrains.intellij.build.InMemoryDistFileContent
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LocalDistFileContent
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.MacLibcImpl
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.OsSpecificDistributionBuilder.Companion.suffix
import org.jetbrains.intellij.build.impl.macOS.MachOUuid
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.generateEmbeddedFrontendLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateIjLightLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateProductInfoJson
import org.jetbrains.intellij.build.impl.productInfo.resolveProductInfoJsonSibling
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.productInfo.writeProductInfoJson
import org.jetbrains.intellij.build.impl.qodana.generateQodanaLaunchData
import org.jetbrains.intellij.build.impl.stdioMcpRunner.generateStdioMcpRunnerLaunchData
import org.jetbrains.intellij.build.impl.support.generateInstallationIntegrityManifest
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.io.substituteTemplatePlaceholders
import org.jetbrains.intellij.build.isLanguageServer
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.LocalDate
import java.util.ArrayDeque
import java.util.zip.Deflater
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.extension
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension
import kotlin.io.path.writeText

private const val NO_RUNTIME_SUFFIX = "-no-jdk"

/** The path of the Java home in the macOS runtime bundle, relative to [HOME_RUNTIME_DIR_NAME]. */
private const val MAC_RUNTIME_HOME_PATH = "Contents/Home"

// keep in sync with the DMG_FORMAT case in makedmg.sh
private val SUPPORTED_DMG_FORMATS = setOf("ULFO", "ULMO", "UDZO", "UDBZ")

class MacDistributionBuilder(
  private val customizer: MacDistributionCustomizer,
  private val ideaProperties: CharSequence?,
  private val context: BuildContext,
) : OsSpecificDistributionBuilder {
  override val targetOs: OsFamily
    get() = OsFamily.MACOS

  override val targetLibcImpl: LibcImpl
    get() = MacLibcImpl.DEFAULT

  private val targetIcnsFileName: String
    get() = macAppIcnsFileName(context.productProperties.baseFileName)

  private val productInfoPathPrefix: String
    get() = if (context.isLanguageServer) "" else "Resources/"

  override fun copyFilesForOsDistribution(targetPath: Path, arch: JvmArchitecture) {
    doCopyFilesForOsDistribution(targetPath = targetPath, arch = arch, copyDistFiles = true)
  }

  override fun copyNativeBinFiles(binDir: Path, arch: JvmArchitecture): List<Path> {
    return nativeBinFiles(context.paths.communityHomeDir, OsFamily.MACOS, arch, customizer.binFilesFilter).map { copyNativeBinFileToDir(it, binDir) }
  }

  private fun doCopyFilesForOsDistribution(targetPath: Path, arch: JvmArchitecture, copyDistFiles: Boolean) {
    val macBinDir = targetPath.resolve("bin").createDirectories()
    writeVmOptions(macBinDir)

    context.executeStep(spanBuilder("copy product bin files"), BuildOptions.PRODUCT_BIN_DIR_STEP) {
      copyNativeBinFiles(macBinDir, arch)

      context.getEmbeddedFrontendProductContext()?.let { clientContext ->
        writeMacOsVmOptions(macBinDir, clientContext)
      }
      val executable = context.productProperties.baseFileName
      generateScripts(macBinDir, executable, context)
    }
    copyDeclaredOsSpecificFiles(targetPath, arch, context.distributionState().platformLayout, context)

    Files.writeString(
      macBinDir.resolve(PROPERTIES_FILE_NAME),
      osIdeaProperties(OsFamily.MACOS, ideaProperties!!, context.isLanguageServer, customizer.getCustomIdeaProperties(context.applicationInfo)),
    )

    if (context.isLanguageServer) {
      layoutMacCli(targetPath, arch)
    }
    else {
      layoutMacApp(targetPath, arch)
    }
    generateBuildTxt(targetPath.resolve(productInfoPathPrefix), context)

    // if copyDistFiles false, it means that we will copy dist files directly without a stage dir
    if (copyDistFiles) {
      copyDistFiles(targetPath, OsFamily.MACOS, arch, MacLibcImpl.DEFAULT, context)
    }

    customizer.copyAdditionalFiles(context, targetPath, arch)
  }

  override fun buildArtifacts(osAndArchSpecificDistPath: Path, arch: JvmArchitecture) {
    doCopyFilesForOsDistribution(osAndArchSpecificDistPath, arch, copyDistFiles = false)

    context.executeStep(spanBuilder("build macOS artifacts").setAttribute("arch", arch.name), BuildOptions.MAC_ARTIFACTS_STEP) {
      setLastModifiedTime(osAndArchSpecificDistPath, context)

      val executableFileMatchers = generateExecutableFilesMatchers(includeRuntime = true, arch).keys
      updateExecutablePermissions(osAndArchSpecificDistPath, executableFileMatchers)

      val runtimeDir = context.bundledRuntime.extract(OsFamily.MACOS, arch, MacLibcImpl.DEFAULT)
      updateExecutablePermissions(runtimeDir, executableFileMatchers)

      if (context.isMacCodeSignEnabled) {
        /**
         * [BuildPaths.distAllDir] content is expected to be already signed in [buildOsSpecificDistributions]
         * preventing concurrent modifications by different [OsSpecificDistributionBuilder]s,
         * otherwise zip/tar build may fail due to FS change (changed attributes) while reading a file.
         */
        signMacBinaries(osAndArchSpecificDistPath, listOf(osAndArchSpecificDistPath, runtimeDir), arch)
      }

      val directories = listOf(context.paths.distAllDir, osAndArchSpecificDistPath, runtimeDir)
      buildMacArchives(
        arch = arch,
        productJson = generateProductJson(arch, true, context),
        productJsonWithoutRuntime = generateProductJson(arch, withRuntime = false, context),
        directories = directories,
        directoriesWithoutRuntime = { directories.filterNot { it == runtimeDir } },
        extraFiles = context.getDistFiles(OsFamily.MACOS, arch, MacLibcImpl.DEFAULT),
        fromHome = false,
      )
    }
  }

  override fun buildArtifactsFromHome(home: Path, arch: JvmArchitecture, productInfoWithoutRuntime: Path) {
    context.executeStep(spanBuilder("build macOS artifacts").setAttribute("arch", arch.name), BuildOptions.MAC_ARTIFACTS_STEP) {
      setLastModifiedTime(home, context)

      val productInfoPath = "${productInfoPathPrefix}${PRODUCT_INFO_FILE_NAME}"
      val productJson = Files.readString(home.resolve(productInfoPath))
      buildMacArchives(
        arch = arch,
        productJson = productJson,
        productJsonWithoutRuntime = Files.readString(productInfoWithoutRuntime),
        directories = listOf(home),
        directoriesWithoutRuntime = {
          val stage = context.paths.tempDir.resolve("mac.home-without-runtime.${arch.name}")
          listOf(stageHomeWithoutRuntime(home, productInfoPath, productInfoWithoutRuntime, stage, context.options.buildDateInSeconds))
        },
        extraFiles = emptyList(),
        fromHome = true,
      )
    }
  }

  /**
   * Publishes macOS `.sit`/`.dmg`/`.zip` artifacts from a Bazel-built [bazelMacZip] without staging the macOS home or
   * running JVM zip compression.
   */
  internal fun publishBazelZip(
    bazelMacZip: Path,
    bazelMacZipWithoutRuntime: Path?,
    export: Path,
    stagedHome: Path? = null,
    arch: JvmArchitecture,
    productInfoWithoutRuntime: Path,
  ) {
    context.executeStep(spanBuilder("build macOS artifacts").setAttribute("arch", arch.name), BuildOptions.MAC_ARTIFACTS_STEP) {
      val baseName = context.productProperties.getBaseArtifactName(context.applicationInfo, context.buildNumber)
      val publishZipOnly = !publishSitArchive && context.isStepSkipped(BuildOptions.MAC_DMG_STEP)
      val macZip = (if (publishZipOnly) context.paths.artifactDir else context.paths.tempDir).resolve("$baseName.mac.${arch.name}.zip")
      val macZipProductInfoJson = macZip.resolveProductInfoJsonSibling()
      val macZipWithoutRuntime = macZip.resolveSibling(macZip.nameWithoutExtension + NO_RUNTIME_SUFFIX + ".zip")
      val macZipWithoutRuntimeProductInfoJson = macZipWithoutRuntime.resolveProductInfoJsonSibling()
      val zipRoot = getMacZipRoot(customizer, context)
      val productInfoPath = "${productInfoPathPrefix}${PRODUCT_INFO_FILE_NAME}"
      val productJson = Files.readString(export.resolve(productInfoPath))
      val productJsonWithoutRuntime = Files.readString(productInfoWithoutRuntime)

      Files.createDirectories(macZip.parent)
      macZipProductInfoJson.writeText(productJson)
      macZipWithoutRuntimeProductInfoJson.writeText(productJsonWithoutRuntime)

      spanBuilder("copy macOS zip from Bazel").setAttribute("source", bazelMacZip.toString()).setAttribute("target", macZip.toString()).use {
        Files.copy(bazelMacZip, macZip, StandardCopyOption.REPLACE_EXISTING)
        validateProductJson(macZip, pathInArchive = "${zipRoot}/${productInfoPathPrefix}", context)
      }

      if (customizer.buildArtifactWithoutRuntime) {
        if (bazelMacZipWithoutRuntime != null) {
          Files.copy(bazelMacZipWithoutRuntime, macZipWithoutRuntime, StandardCopyOption.REPLACE_EXISTING)
          validateProductJson(macZipWithoutRuntime, pathInArchive = "${zipRoot}/${productInfoPathPrefix}", context)
        }
        else {
          // Never feed the raw Bazel export into stageHomeWithoutRuntime: it contains dev-only root metadata files
          // (core-classpath.txt, fingerprint.txt) that fail buildMacZip's Contents root check.
          val sourceHome = stagedHome ?: context.paths.tempDir.resolve("mac.export-clean.${arch.name}").also { cleanExport ->
            NioFiles.deleteRecursively(cleanExport)
            copyExportWithoutDevMetadata(export, cleanExport)
          }
          val stage = context.paths.tempDir.resolve("mac.home-without-runtime.${arch.name}")
          val stagedWithoutRuntime = stageHomeWithoutRuntime(sourceHome, productInfoPath, productInfoWithoutRuntime, stage, context.options.buildDateInSeconds)
          val compressionLevel = if (publishSitArchive || publishZipOnly) Deflater.DEFAULT_COMPRESSION else Deflater.BEST_SPEED
          buildMacZip(
            this@MacDistributionBuilder, macZipWithoutRuntime, zipRoot, arch, productJsonWithoutRuntime,
            listOf(stagedWithoutRuntime), emptyList(), includeRuntime = false, compressionLevel, fromHome = true,
          )
        }
      }

      if (publishZipOnly) {
        Span.current().addEvent("skip .dmg and .sit artifacts producing")
        context.notifyArtifactBuilt(macZip)
        context.notifyArtifactBuilt(macZipProductInfoJson)
        if (customizer.buildArtifactWithoutRuntime) {
          context.notifyArtifactBuilt(macZipWithoutRuntime)
          context.notifyArtifactBuilt(macZipWithoutRuntimeProductInfoJson)
        }
      }
      else {
        buildForArch(arch, macZip, macZipProductInfoJson, macZipWithoutRuntime, macZipWithoutRuntimeProductInfoJson)
      }
    }
  }

  /**
   * Writes the `.zip` files from [directories], then the `.sit` and `.dmg` files, unless the build skips them.
   *
   * [directoriesWithoutRuntime] gives the content of the `.zip` without a runtime. [productJson] and [productJsonWithoutRuntime]
   * are the `product-info.json` files of the two archives. When [fromHome] is true, the directories hold `product-info.json`,
   * so the archive gets no extra copy of it.
   */
  private fun buildMacArchives(
    arch: JvmArchitecture,
    productJson: String,
    productJsonWithoutRuntime: String,
    directories: List<Path>,
    directoriesWithoutRuntime: () -> List<Path>,
    extraFiles: Collection<DistFile>,
    fromHome: Boolean,
  ) {
    val baseName = context.productProperties.getBaseArtifactName(context.applicationInfo, context.buildNumber)
    val publishZipOnly = !publishSitArchive && context.isStepSkipped(BuildOptions.MAC_DMG_STEP)
    val macZip = (if (publishZipOnly) context.paths.artifactDir else context.paths.tempDir).resolve("$baseName.mac.${arch.name}.zip")
    val macZipProductInfoJson = macZip.resolveProductInfoJsonSibling()
    val macZipWithoutRuntime = macZip.resolveSibling(macZip.nameWithoutExtension + NO_RUNTIME_SUFFIX + ".zip")
    val macZipWithoutRuntimeProductInfoJson = macZipWithoutRuntime.resolveProductInfoJsonSibling()
    val zipRoot = getMacZipRoot(customizer, context)
    val compressionLevel = if (publishSitArchive || publishZipOnly) Deflater.DEFAULT_COMPRESSION else Deflater.BEST_SPEED
    val builder = this@MacDistributionBuilder

    macZipProductInfoJson.writeText(productJson)
    macZipWithoutRuntimeProductInfoJson.writeText(productJsonWithoutRuntime)

    buildMacZip(builder, macZip, zipRoot, arch, productJson, directories, extraFiles, includeRuntime = true, compressionLevel, fromHome)

    if (customizer.buildArtifactWithoutRuntime) {
      buildMacZip(
        builder, macZipWithoutRuntime, zipRoot, arch, productJsonWithoutRuntime, directoriesWithoutRuntime(), extraFiles,
        includeRuntime = false, compressionLevel, fromHome,
      )
    }

    if (publishZipOnly) {
      Span.current().addEvent("skip .dmg and .sit artifacts producing")
      context.notifyArtifactBuilt(macZip)
      context.notifyArtifactBuilt(macZipWithoutRuntimeProductInfoJson)
      if (customizer.buildArtifactWithoutRuntime) {
        context.notifyArtifactBuilt(macZipWithoutRuntime)
        context.notifyArtifactBuilt(macZipWithoutRuntimeProductInfoJson)
      }
    }
    else {
      buildForArch(arch, macZip, macZipProductInfoJson, macZipWithoutRuntime, macZipWithoutRuntimeProductInfoJson)
    }
  }

  override fun writeProductInfoFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean): Path {
    val json = generateProductJson(arch, withRuntime, context)
    val file = targetDir.resolve("${productInfoPathPrefix}${PRODUCT_INFO_FILE_NAME}")
    writeProductInfoJson(file, json, context)
    return file
  }

  /** Signs the binaries that the customizer names relative to [contentDir], then each binary and archive under [directories]. */
  private fun signMacBinaries(contentDir: Path, directories: List<Path>, arch: JvmArchitecture) {
    val binariesToSign = customizer.getBinariesToSign(context, arch).map(contentDir::resolve)
    signMacBinaries(binariesToSign, context)
    taskScope {
      for (dir in directories) {
        fork("recursively signing macOS binaries in $dir") {
          recursivelySignMacBinaries(dir, context)
        }
      }
      join()
    }
  }

  override fun writeVmOptions(distBinDir: Path): Path = writeMacOsVmOptions(distBinDir, context)

  override fun writeEmbeddedFrontendVmOptions(distBinDir: Path): Path? {
    return context.getEmbeddedFrontendProductContext()?.let { writeMacOsVmOptions(distBinDir, it) }
  }

  private fun layoutMacCli(macDistDir: Path, arch: JvmArchitecture) {
    val executable = context.productProperties.baseFileName
    val (execPath, licensePath) = NativeBinaryDownloader.getLauncher(context, OsFamily.MACOS, arch)
    val copy = macDistDir.resolve("bin/${executable}")
    copyFile(execPath, copy)
    MachOUuid(copy, customizer, context).patch()
    copyFile(licensePath, macDistDir.resolve("license/launcher-third-party-libraries.html"))
    macDistDir.resolve("Resources").createDirectories()
  }

  private fun layoutMacApp(macDistDir: Path, arch: JvmArchitecture) {
    copyDir(context.paths.communityHomeDir.resolve(MAC_APP_TEMPLATE_PATH), macDistDir)

    val (execPath, licensePath) = NativeBinaryDownloader.getLauncher(context, OsFamily.MACOS, arch)
    val copy = macDistDir.resolve("MacOS/${context.productProperties.baseFileName}")
    copyFile(execPath, copy)
    MachOUuid(copy, customizer, context).patch()
    copyFile(licensePath, macDistDir.resolve("license/launcher-third-party-libraries.html"))

    val resourcesDistDir = macDistDir.resolve("Resources")
    val icons = macAppIcons(
      customizer = customizer,
      properties = context.productProperties,
      isEap = context.applicationInfo.isEAP,
      embeddedFrontendEnabled = context.isEmbeddedFrontendEnabled,
    )
    for ([name, source] in icons) {
      val dest = resourcesDistDir.resolve(name)
      Files.deleteIfExists(dest)
      copyFile(source, dest)
    }

    substituteMacAppPlaceholders(
      macAppDir = macDistDir,
      customizer = customizer,
      applicationInfo = context.applicationInfo,
      fullBuildNumber = context.fullBuildNumber,
      baseFileName = context.productProperties.baseFileName,
      docTypes = macDocTypes(customizer, context.applicationInfo.fullProductName, targetIcnsFileName),
      arch = arch,
      year = LocalDate.now().year.toString(),
    )
  }

  override fun generateExecutableFilesPatterns(includeRuntime: Boolean, arch: JvmArchitecture, libc: LibcImpl): Sequence<String> {
    val base = customizer.generateExecutableFilesPatterns(includeRuntime, arch, context)
    val pluginPatterns = collectPluginExecutablePatterns(context, OsFamily.MACOS, arch, libc)
    return base + pluginPatterns
  }

  private fun buildForArch(
    arch: JvmArchitecture,
    macZip: Path, macZipProductInfoJson: Path,
    macZipWithoutRuntime: Path, macZipWithoutRuntimeProductInfoJson: Path,
  ) {
    spanBuilder("build macOS artifacts for the specific arch").setAttribute("arch", arch.name).use {
      val notarize =
        (System.getProperty("intellij.build.mac.notarize")?.toBoolean() ?: !context.isStepSkipped(BuildOptions.MAC_NOTARIZE_STEP)) &&
        !context.isStepSkipped(BuildOptions.MAC_SIGN_STEP)
      buildForArch(arch, macZip, macZipProductInfoJson, macZipWithoutRuntime, macZipWithoutRuntimeProductInfoJson, notarize)
      Files.deleteIfExists(macZip)
    }
  }

  private fun buildForArch(
    arch: JvmArchitecture,
    macZip: Path, macZipProductInfoJson: Path,
    macZipWithoutRuntime: Path, macZipWithoutRuntimeProductInfoJson: Path,
    notarize: Boolean,
  ) {
    val archStr = arch.name
    taskScope {
      val taskId = "${BuildOptions.MAC_ARTIFACTS_STEP}_jre_${archStr}"
      createSkippableJob(spanBuilder("build DMG with Runtime").setAttribute("arch", archStr), taskId, context) {
        signAndBuildDmg(macZip, macZipProductInfoJson, isRuntimeBundled = true, suffix(arch), arch, notarize)
      }

      if (customizer.buildArtifactWithoutRuntime) {
        createSkippableJob(
          spanBuilder("build DMG without Runtime").setAttribute("arch", archStr),
          stepId = "${BuildOptions.MAC_ARTIFACTS_STEP}_no_jre_${archStr}",
          context
        ) {
          val suffix = "${NO_RUNTIME_SUFFIX}${suffix(arch)}"
          signAndBuildDmg(macZipWithoutRuntime, macZipWithoutRuntimeProductInfoJson, isRuntimeBundled = false, suffix, arch, notarize)
        }
      }
      join()
    }
  }

  override fun distributionFilesBuilt(arch: JvmArchitecture): List<Path> {
    val archSuffix = suffix(arch)
    return sequenceOf(
      "${archSuffix}.dmg",
      "${archSuffix}.sit",
      ".mac.${arch.name}.zip",
      "${NO_RUNTIME_SUFFIX}${archSuffix}.dmg",
      "${NO_RUNTIME_SUFFIX}${archSuffix}.sit",
      ".mac.${arch.name}${NO_RUNTIME_SUFFIX}.zip"
    )
      .map { suffix -> context.productProperties.getBaseArtifactName(context) + suffix }
      .map(context.paths.artifactDir::resolve)
      .filter { Files.exists(it) }
      .toList()
  }

  override fun isRuntimeBundled(file: Path): Boolean = !file.name.contains(NO_RUNTIME_SUFFIX)

  private fun generateProductJson(arch: JvmArchitecture, withRuntime: Boolean, context: BuildContext): String {
    val toRoot = if (context.isLanguageServer) "" else "../"
    return generateProductInfoJson(
      relativePathToBin = "${toRoot}bin",
      builtinModules = context.builtinModules(),
      launch = listOf(
        ProductInfoLaunchData.create(
          os = OsFamily.MACOS.osName,
          arch = arch.dirName,
          launcherPath = "${if (context.isLanguageServer) "bin" else "../MacOS"}/${context.productProperties.baseFileName}",
          javaExecutablePath = if (withRuntime) "${toRoot}jbr/Contents/Home/bin/java" else null,
          vmOptionsFilePath = "${toRoot}bin/${context.productProperties.baseFileName}.vmoptions",
          bootClassPathJarNames = context.bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.MACOS, arch),
          mainClass = context.ideMainClassName,
          stdioRedirectArg = context.productProperties.stdioRedirectArg,
          customCommands = run {
            if (context.productProperties.launcherCustomCommands) {
              val vmOptionsFilePath: (BuildContext) -> String = {
                "${toRoot}bin/${it.productProperties.baseFileName}.vmoptions"
              }
              listOfNotNull(
                generateEmbeddedFrontendLaunchData(arch, OsFamily.MACOS, context, vmOptionsFilePath),
                generateIjLightLaunchData(arch, OsFamily.MACOS, context, vmOptionsFilePath),
                generateQodanaLaunchData(context, arch, OsFamily.MACOS),
                generateStdioMcpRunnerLaunchData(context, OsFamily.MACOS)
              )
            }
            else emptyList()
          }
        )
      ),
      context
    )
  }

  private fun buildMacZip(
    macDistributionBuilder: MacDistributionBuilder,
    targetFile: Path,
    zipRoot: String,
    arch: JvmArchitecture,
    productJson: String,
    directories: List<Path>,
    extraFiles: Collection<DistFile>,
    includeRuntime: Boolean,
    compressionLevel: Int,
    fromHome: Boolean,
  ) {
    val executableFileMatchers = macDistributionBuilder.generateExecutableFilesMatchers(includeRuntime, arch)
    spanBuilder("build zip archive for macOS")
      .setAttribute("file", targetFile.toString())
      .setAttribute("zipRoot", zipRoot)
      .setAttribute(AttributeKey.stringArrayKey("directories"), directories.map { it.toString() })
      .setAttribute(AttributeKey.stringArrayKey("executableFilePatterns"), executableFileMatchers.values.toList())
      .use {
        val entries = ArrayList<ZipSpecEntry>()
        val existingNames = HashSet<String>()
        fun addEntry(entry: ZipSpecEntry) {
          assertRelativePathIsCorrectForPackaging(entry.archiveName)
          if (!existingNames.add(entry.archiveName)) {
            throw IllegalStateException("File ${entry.archiveName} already exists")
          }
          entries.add(entry)
        }

        val excludedRuntimePaths = context.productProperties.excludedRuntimePaths.mapTo(HashSet()) {
          "$HOME_RUNTIME_DIR_NAME/$MAC_RUNTIME_HOME_PATH/$it"
        }
        val fileFilter: (Path, String) -> Boolean = { sourceFile, relativePath ->
          val isContentDir = !relativePath.contains('/')
          when {
            // a language server home holds `product-info.json` and `build.txt` at the root
            isContentDir && fromHome && productInfoPathPrefix.isEmpty() &&
            (relativePath == PRODUCT_INFO_FILE_NAME || relativePath.endsWith(".txt")) -> true
            isContentDir && !fromHome && relativePath.endsWith(".txt") -> {
              addEntry(ZipSpecEntry(archiveName = "${zipRoot}/${productInfoPathPrefix}${relativePath}", sourceFile = sourceFile.toString()))
              false
            }
            sourceFile.fileName.toString() == ".DS_Store" -> false
            relativePath in excludedRuntimePaths -> false
            isContentDir && context.isLanguageServer && sourceFile.extension == "sh" -> true
            isContentDir && sourceFile.fileName.toString() != "Info.plist" -> {
              error("Only the Info.plist file is allowed in ${zipRoot} directory but found ${zipRoot}/${relativePath}")
            }
            !isContentDir && relativePath.startsWith("bin/") && sourceFile.extension == "jnilib" -> {
              val dylib = "${sourceFile.nameWithoutExtension}.dylib"
              check(Files.exists(sourceFile.resolveSibling(dylib))) {
                "$dylib->${sourceFile.fileName} symlink is expected in ${zipRoot}/bin"
              }
              true
            }
            else -> true
          }
        }

        withDistInstallerTempDirectory { stagingDir ->
          if (!fromHome) {
            val productInfoTemp = stagingDir.resolve(PRODUCT_INFO_FILE_NAME)
            Files.write(productInfoTemp, productJson.encodeToByteArray())
            addEntry(
              ZipSpecEntry(
                archiveName = "${zipRoot}/${productInfoPathPrefix}${PRODUCT_INFO_FILE_NAME}",
                sourceFile = productInfoTemp.toString(),
              ),
            )
          }

          val prefix = "${zipRoot}/"
          for ((index, dir) in directories.withIndex()) {
            try {
              collectMacZipEntries(
                startDir = dir,
                prefix = prefix,
                fileFilter = fileFilter,
                executableFileMatchers = executableFileMatchers,
                addEntry = ::addEntry,
              )
            }
            catch (e: Exception) {
              // provide more context to error - dir
              throw RuntimeException("Cannot pack $dir to $targetFile (already packed: ${directories.subList(0, index)})", e)
            }
          }

          for ((extraIndex, distFile) in extraFiles.withIndex()) {
            val archiveName = "${zipRoot}/${distFile.relativePath}"
            when (val content = distFile.content) {
              is LocalDistFileContent -> {
                addEntry(
                  ZipSpecEntry(
                    archiveName = archiveName,
                    sourceFile = content.file.toString(),
                    unixMode = if (content.isExecutable) executableFileUnixMode else null,
                  ),
                )
              }
              is InMemoryDistFileContent -> {
                val extraTemp = stagingDir.resolve("extra-${extraIndex}")
                Files.write(extraTemp, content.readAllBytes())
                addEntry(ZipSpecEntry(archiveName = archiveName, sourceFile = extraTemp.toString()))
              }
            }
          }

          val zipCompressionLevel = when {
            !macDistributionBuilder.context.options.compressZipFiles -> 0
            compressionLevel == Deflater.DEFAULT_COMPRESSION -> null
            else -> compressionLevel
          }
          Files.createDirectories(targetFile.parent)
          zipSpecWithDistInstaller(
            tool = NativeBinaryDownloader.getDistTool(macDistributionBuilder.context, "dist-installer"),
            archive = targetFile,
            entries = entries,
            compressionLevel = zipCompressionLevel,
            buildDateInSeconds = macDistributionBuilder.context.options.buildDateInSeconds,
          )
        }

        validateProductJson(targetFile, pathInArchive = "${zipRoot}/${productInfoPathPrefix}", macDistributionBuilder.context)
      }
  }

  private fun collectMacZipEntries(
    startDir: Path,
    prefix: String,
    fileFilter: (sourceFile: Path, relativePath: String) -> Boolean,
    executableFileMatchers: Map<PathMatcher, String>,
    addEntry: (ZipSpecEntry) -> Unit,
  ) {
    val dirCandidates = ArrayDeque<Path>()
    dirCandidates.add(startDir)
    val tempList = ArrayList<Path>()
    while (true) {
      val dir = dirCandidates.pollFirst() ?: break
      tempList.clear()

      val dirStream = try {
        Files.newDirectoryStream(dir)
      }
      catch (_: NoSuchFileException) {
        continue
      }

      dirStream.use {
        tempList.addAll(it)
      }

      tempList.sort()
      for (file in tempList) {
        val attributes = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        if (attributes.isDirectory) {
          dirCandidates.add(file)
        }
        else {
          val relativePathString = startDir.relativize(file).toString().replace('\\', '/')
          if (!fileFilter(file, relativePathString)) {
            continue
          }

          val archiveName = prefix + relativePathString
          if (attributes.isSymbolicLink) {
            val unixMode = if (SystemInfoRt.isUnix) {
              Files.readAttributes(file, "unix:mode", LinkOption.NOFOLLOW_LINKS).get("mode") as Int
            }
            else {
              null
            }
            val linkTarget = Files.readSymbolicLink(file).let {
              if (it.isAbsolute) prefix + startDir.relativize(it).toString().replace('\\', '/') else it.toString()
            }
            addEntry(ZipSpecEntry(archiveName = archiveName, symlinkTarget = linkTarget, unixMode = unixMode))
          }
          else {
            assert(attributes.isRegularFile)
            val relativePath = Path.of(relativePathString)
            val isExecutable = executableFileMatchers.any { it.key.matches(relativePath) } ||
                               (SystemInfoRt.isUnix && Files.isExecutable(file))
            addEntry(
              ZipSpecEntry(
                archiveName = archiveName,
                sourceFile = file.toString(),
                unixMode = if (isExecutable) executableFileUnixMode else null,
              ),
            )
          }
        }
      }
    }
  }

  private fun writeMacOsVmOptions(distBinDir: Path, context: BuildContext): Path {
    val executable = context.productProperties.baseFileName
    val vmOptions = generateVmOptions(context, extra = osVmOptions(OsFamily.MACOS, context.productProperties.platformPrefix))
    val vmOptionsPath = distBinDir.resolve("${executable}.vmoptions")
    writeVmOptions(vmOptionsPath, vmOptions, separator = "\n")
    return vmOptionsPath
  }

  private fun getMacZipRoot(customizer: MacDistributionCustomizer, context: BuildContext): String {
    return if (context.isLanguageServer) {
      customizer.getRootDirectoryName(context.applicationInfo, context.buildNumber)
    }
    else {
      "${customizer.getRootDirectoryName(context.applicationInfo, context.buildNumber)}/Contents"
    }
  }

  private val publishSitArchive: Boolean
    get() = !context.isStepSkipped(BuildOptions.MAC_SIT_PUBLICATION_STEP)

  private fun signAndBuildDmg(macZip: Path, productInfoJson: Path, isRuntimeBundled: Boolean, suffix: String, arch: JvmArchitecture, notarize: Boolean) {
    require(Files.isRegularFile(macZip))

    val baseName = context.productProperties.getBaseArtifactName(context) + suffix
    val sitFile = (if (publishSitArchive) context.paths.artifactDir else context.paths.tempDir).resolve("$baseName.sit")
    val sitProductInfoFile = sitFile.resolveProductInfoJsonSibling()
    copyFile(productInfoJson, sitProductInfoFile)
    Files.move(macZip, sitFile, StandardCopyOption.REPLACE_EXISTING)

    if (context.isMacCodeSignEnabled && !context.isLanguageServer) {
      context.proprietaryBuildTools.signTool.signFiles(listOf(sitFile), context, macSigningOptions("application/x-mac-app-zip", context))
    }

    if (notarize) {
      notarize(sitFile, context)
    }

    buildDmg(sitFile, productInfoJson, dmgName = "${baseName}.dmg", staple = notarize)

    if (publishSitArchive) {
      context.notifyArtifactBuilt(sitFile)
      context.notifyArtifactBuilt(sitProductInfoFile)
    }

    val zipRoot = getMacZipRoot(customizer, context)
    checkExecutablePermissions(sitFile, zipRoot, isRuntimeBundled, arch, targetLibcImpl, context)

    createChecksumAndGpgSignFiles(context) {
      sitFile
    }

    if (isRuntimeBundled) {
      generateIntegrityManifest(sitFile, zipRoot, arch, context)
    }
  }

  private fun buildDmg(sitFile: Path, productInfoJson: Path, dmgName: String, staple: Boolean) {
    val tempDir = context.paths.tempDir.resolve(sitFile.name.replace(".sit", ""))
    try {
      context.executeStep(spanBuilder("build .dmg locally"), BuildOptions.MAC_DMG_STEP) {
        NioFiles.deleteRecursively(tempDir)
        NioFiles.createDirectories(tempDir)
        NioFiles.createDirectories(context.paths.artifactDir)
        val entrypoint = prepareDmgBuildScripts(tempDir, staple, customizer, context)
        if (!SystemInfoRt.isMac) {
          it.addEvent(".dmg can be built only on macOS")
          if (publishSitArchive) {
            publishDmgBuildScripts(entrypoint, tempDir, context)
          }
          return@executeStep
        }
        val tmpSit = Files.move(sitFile, tempDir.resolve(sitFile.fileName))
        runProcess(args = listOf("./${entrypoint.name}"), workingDir = tempDir, inheritOut = true)
        val dmgFile = tempDir.resolve(dmgName)
        val dmgProductInfoJson = dmgFile.resolveProductInfoJsonSibling()
        copyFile(productInfoJson, dmgProductInfoJson)
        check(Files.exists(dmgFile)) { "$dmgFile wasn't created" }
        Files.move(dmgFile, context.paths.artifactDir.resolve(dmgFile.name), StandardCopyOption.REPLACE_EXISTING)
        context.notifyArtifactBuilt(dmgFile)
        context.notifyArtifactBuilt(dmgProductInfoJson)
        Files.move(tmpSit, sitFile)
      }
    }
    finally {
      NioFiles.deleteRecursively(tempDir)
    }
  }

  private fun generateScripts(macBinDir: Path, executable: String, context: BuildContext) {
    val sourceScriptDir = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/mac/scripts")
    Files.newDirectoryStream(sourceScriptDir).use { stream ->
      val inspectCommandName = context.productProperties.inspectCommandName
      for (file in stream) {
        if (file.toString().endsWith(".sh")) {
          var fileName = file.fileName.toString()
          if (fileName == "inspect.sh" && inspectCommandName != "inspect") {
            fileName = "${inspectCommandName}.sh"
          }

          val sourceFileLf = Files.createTempFile(context.paths.tempDir, file.fileName.toString(), "")
          try {
            // Until CR (\r) will be removed from the repository checkout, we need to filter it out from Unix-style scripts
            // https://youtrack.jetbrains.com/issue/IJI-526/Force-git-to-use-LF-line-endings-in-working-copy-of-via-gitattri
            Files.writeString(sourceFileLf, Files.readString(file).replace("\r", ""))

            val target = macBinDir.resolve(fileName)
            substituteTemplatePlaceholders(
              sourceFileLf,
              target,
              "@@",
              listOf(
                Pair("product_full", context.applicationInfo.fullProductName),
                Pair("script_name", executable),
                Pair("inspectCommandName", inspectCommandName),
              ),
              false,
            )
          }
          finally {
            Files.delete(sourceFileLf)
          }
        }
      }
    }
  }

  private fun prepareDmgBuildScripts(tempDir: Path, staple: Boolean, customizer: MacDistributionCustomizer, context: BuildContext): Path {
    check(customizer.dmgImageFormat in SUPPORTED_DMG_FORMATS) {
      "Unsupported dmgImageFormat '${customizer.dmgImageFormat}'. Supported formats: $SUPPORTED_DMG_FORMATS"
    }
    NioFiles.deleteRecursively(tempDir)
    Files.createDirectories(tempDir)
    val dmgImageCopy = tempDir.resolve("${context.fullBuildNumber}.png")
    Files.copy(locateDmgImageForMacApp(customizer, context), dmgImageCopy)
    val scriptsDir = context.paths.communityHomeDir.resolve("platform/build-scripts/tools/mac/scripts")
    Files.copy(scriptsDir.resolve("makedmg.sh"), tempDir.resolve("makedmg.sh"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
    NioFiles.setExecutable(tempDir.resolve("makedmg.sh"))
    Files.copy(scriptsDir.resolve("makedmg.py"), tempDir.resolve("makedmg.py"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
    Files.copy(scriptsDir.resolve("staple.sh"), tempDir.resolve("staple.sh"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
    Files.copy(scriptsDir.resolve("retry.sh"), tempDir.resolve("retry.sh"), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
    val entrypoint = tempDir.resolve("build.sh")
    Files.writeString(
      entrypoint,
      Files.readString(scriptsDir.resolve("build-template.sh"))
        .resolveTemplateVar("staple", "$staple")
        .resolveTemplateVar("appName", context.fullBuildNumber)
        .resolveTemplateVar("contentSigned", "${context.isMacCodeSignEnabled}")
        .resolveTemplateVar("buildDateInSeconds", "${context.options.buildDateInSeconds}")
        .resolveTemplateVar("dmgFormat", customizer.dmgImageFormat)
    )
    NioFiles.setExecutable(entrypoint)
    return entrypoint
  }

  private fun String.resolveTemplateVar(variable: String, value: String): String {
    val reference = "%$variable%"
    check(contains(reference)) { "No $reference is found in:\n'$this'" }
    return replace(reference, value)
  }

  private fun publishDmgBuildScripts(entrypoint: Path, tempDir: Path, context: BuildContext) {
    val artifactDir = context.paths.artifactDir.resolve("macos-dmg-build")
    artifactDir.createDirectories()
    synchronized("$artifactDir".intern()) {
      tempDir.listDirectoryEntries().forEach {
        Files.copy(it, artifactDir.resolve(it.name), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES)
      }
      val message = """
  To build .dmg(s):
  1. transfer .sit(s) to macOS host;
  2. transfer ${artifactDir.name}/ content to the same folder;
  3. execute ${entrypoint.name} from Terminal. 
  .dmg(s) will be built in the same folder.
""".trimIndent()
      artifactDir.resolve("README.txt").writeText(message)
      context.messages.info(message)
      context.notifyArtifactBuilt(artifactDir)
    }
  }

  private fun generateIntegrityManifest(sitFile: Path, sitRoot: String, arch: JvmArchitecture, context: BuildContext) {
    if (context.options.buildStepsToSkip.contains(BuildOptions.REPAIR_UTILITY_BUNDLE_STEP)) {
      return
    }

    val tempSit = Files.createTempDirectory(context.paths.tempDir, "sit-")
    try {
      spanBuilder("extracting ${sitFile.name}").use {
        Decompressor.Zip(sitFile)
          .withZipExtensions()
          .extract(tempSit)
      }
      generateInstallationIntegrityManifest(tempSit.resolve(sitRoot), OsFamily.MACOS, arch, context)
    }
    finally {
      @OptIn(ExperimentalPathApi::class)
      tempSit.deleteRecursively()
    }
  }
}
