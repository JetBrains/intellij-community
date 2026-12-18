// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.trace.Span
import org.apache.commons.compress.archivers.zip.ZipFile
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.FileSet
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.WindowsLibcImpl
import org.jetbrains.intellij.build.add64IfNeeded
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.OsSpecificDistributionBuilder.Companion.suffix
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.decodeProductJson
import org.jetbrains.intellij.build.impl.productInfo.generateEmbeddedFrontendLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateIjLightLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateProductInfoJson
import org.jetbrains.intellij.build.impl.productInfo.resolveProductInfoJsonSibling
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.productInfo.writeProductInfoJson
import org.jetbrains.intellij.build.impl.qodana.generateQodanaLaunchData
import org.jetbrains.intellij.build.impl.stdioMcpRunner.generateStdioMcpRunnerLaunchData
import org.jetbrains.intellij.build.impl.support.canBuildRepairUtilityBinaries
import org.jetbrains.intellij.build.impl.support.generateInstallationIntegrityManifest
import org.jetbrains.intellij.build.io.AddDirEntriesMode
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.io.runJava
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.io.substituteTemplatePlaceholders
import org.jetbrains.intellij.build.io.transformFile
import org.jetbrains.intellij.build.io.zip
import org.jetbrains.intellij.build.io.zipWithCompression
import org.jetbrains.intellij.build.isLanguageServer
import org.jetbrains.intellij.build.mapConcurrent
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.intellij.build.withPermit
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import java.util.Arrays
import java.util.concurrent.Semaphore
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempFile
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.readText
import kotlin.io.path.writeLines

private val CompareDistributionsSemaphore = Semaphore(Integer.getInteger("intellij.build.win.compare.concurrency", 1))

internal class WindowsDistributionBuilder(
  private val customizer: WindowsDistributionCustomizer,
  private val ideaProperties: CharSequence?,
  private val context: BuildContext,
) : OsSpecificDistributionBuilder {
  override val targetOs: OsFamily
    get() = OsFamily.WINDOWS

  override val targetLibcImpl: LibcImpl
    get() = WindowsLibcImpl.DEFAULT

  override fun copyNativeBinFiles(binDir: Path, arch: JvmArchitecture): List<Path> {
    return nativeBinFiles(context.paths.communityHomeDir, OsFamily.WINDOWS, arch).map { copyNativeBinFileToDir(it, binDir) }
  }

  override fun copyFilesForOsDistribution(targetPath: Path, arch: JvmArchitecture) {
    val distBinDir = targetPath.resolve("bin").createDirectories()
    writeVmOptions(distBinDir)

    context.executeStep(spanBuilder("copy product bin files"), BuildOptions.PRODUCT_BIN_DIR_STEP) {
      copyNativeBinFiles(distBinDir, arch)

      context.getEmbeddedFrontendProductContext()?.let { clientContext ->
        writeWindowsVmOptions(distBinDir, clientContext)
        val clientCustomizer = clientContext.windowsDistributionCustomizer ?: customizer
        buildWinLauncher(targetPath, arch, copyLicense = false, clientCustomizer, clientContext)
      }

      if (customizer.includeBatchLaunchers) {
        generateScripts(distBinDir, arch, context)
      }
    }
    copyDeclaredOsSpecificFiles(targetPath, arch, context.distributionState().platformLayout, context)

    generateBuildTxt(targetPath, context)
    copyDistFiles(targetPath, OsFamily.WINDOWS, arch, WindowsLibcImpl.DEFAULT, context)

    Files.writeString(distBinDir.resolve(PROPERTIES_FILE_NAME), osIdeaProperties(OsFamily.WINDOWS, ideaProperties!!, context.isLanguageServer, emptyMap()))

    if (context.isLanguageServer) {
      // no icon
    }
    else {
      val icoFile = locateIcoFileForWindowsLauncher(customizer, context)
      Files.copy(icoFile, distBinDir.resolve("${context.productProperties.baseFileName}.ico"), StandardCopyOption.REPLACE_EXISTING)
    }

    buildWinLauncher(targetPath, arch, copyLicense = true, customizer, context)

    customizer.copyAdditionalFiles(targetPath, arch, context)

    signWindowsBinaries(targetPath)
  }

  /** Signs the `.exe`, `.dll` and `.ps1` files of `bin` in [distDir], and the binaries that the customizer names. */
  private fun signWindowsBinaries(distDir: Path) {
    context.executeStep(spanBuilder("sign windows"), BuildOptions.WIN_SIGN_STEP) {
      val distBinDir = distDir.resolve("bin")
      val binFiles = Files.walk(distBinDir, Int.MAX_VALUE).use { stream ->
        stream.filter { it.extension in setOf("exe", "dll", "ps1") && Files.isRegularFile(it) }.toList()
      }
      Span.current().setAttribute(AttributeKey.stringArrayKey("files"), binFiles.map(Path::toString))

      val additionalFiles = customizer.getBinariesToSign(context).map { distDir.resolve(it) }
      val unsignedFiles = collectUnsignedWindowsBinaries(distDir, excludedDir = distBinDir)
      Span.current().setAttribute(AttributeKey.stringArrayKey("unsignedFiles"), unsignedFiles.map(Path::toString))

      val files = (binFiles + additionalFiles + unsignedFiles).distinct()
      if (files.isNotEmpty()) {
        context.signFiles(files, BuildOptions.WIN_SIGN_OPTIONS)
      }
    }
  }

  override fun buildArtifacts(osAndArchSpecificDistPath: Path, arch: JvmArchitecture) {
    checkBuildNumber()
    copyFilesForOsDistribution(osAndArchSpecificDistPath, arch)
    val runtimeDir = stageRuntimeWithoutExcludedPaths(
      runtimeDir = context.bundledRuntime.extract(OsFamily.WINDOWS, arch, WindowsLibcImpl.DEFAULT),
      excludedRuntimePaths = context.productProperties.excludedRuntimePaths,
      tempDir = context.paths.tempDir,
    )
    buildWindowsArtifacts(
      arch = arch,
      distDir = osAndArchSpecificDistPath,
      zipContent = { includeRuntime, zipNameSuffix ->
        val productJsonDir = context.paths.tempDir.resolve("win.dist.product-info.json.zip${zipNameSuffix}")
        WinContent(
          directories = listOfNotNull(context.paths.distAllDir, osAndArchSpecificDistPath, runtimeDir.takeIf { includeRuntime }, productJsonDir),
          productJsonFile = writeProductJsonFile(productJsonDir, arch, withRuntime = includeRuntime, context),
        )
      },
      exeContent = {
        val productJsonDir = Files.createTempDirectory(context.paths.tempDir, "win-product-info")
        WinContent(
          directories = listOf(context.paths.distAllDir, osAndArchSpecificDistPath, productJsonDir, runtimeDir),
          productJsonFile = writeProductJsonFile(productJsonDir, arch, withRuntime = true, context),
        )
      },
    )
  }

  override fun buildArtifactsFromHome(home: Path, arch: JvmArchitecture, productInfoWithoutRuntime: Path) {
    buildArtifactsFromHome(
      home = home,
      arch = arch,
      productInfoWithoutRuntime = productInfoWithoutRuntime,
      bazelZip = null,
      bazelZipWithoutRuntime = null,
    )
  }

  internal fun buildArtifactsFromHome(
    home: Path,
    arch: JvmArchitecture,
    productInfoWithoutRuntime: Path,
    bazelZip: Path?,
    bazelZipWithoutRuntime: Path?,
  ) {
    checkBuildNumber()
    val homeContent = WinContent(directories = listOf(home), productJsonFile = home.resolve(PRODUCT_INFO_FILE_NAME))
    buildWindowsArtifacts(
      arch = arch,
      distDir = home,
      zipContent = { includeRuntime, zipNameSuffix ->
        if (includeRuntime) {
          homeContent
        }
        else {
          val stage = context.paths.tempDir.resolve("win.home-without-runtime${zipNameSuffix}")
          stageHomeWithoutRuntime(home, PRODUCT_INFO_FILE_NAME, productInfoWithoutRuntime, stage, context.options.buildDateInSeconds)
          WinContent(directories = listOf(stage), productJsonFile = stage.resolve(PRODUCT_INFO_FILE_NAME))
        }
      },
      exeContent = { homeContent },
      preBuiltZip = { includeRuntime -> if (includeRuntime) bazelZip else bazelZipWithoutRuntime },
    )
  }

  /**
   * Publishes pre-built Windows `.zip` and NSIS `.exe` (plus optional `Uninstall.exe`) artifacts produced by Bazel
   * directly from [export], without staging a writable home or re-running NSIS/7z in JVM.
   */
  internal fun publishBazelArtifacts(
    export: Path,
    stagedHome: Path? = null,
    arch: JvmArchitecture,
    productInfoWithoutRuntime: Path,
    bazelZip: Path,
    bazelZipWithoutRuntime: Path?,
    bazelExe: Path?,
    bazelUninstaller: Path?,
  ) {
    checkBuildNumber()
    val productInfoFile = export.resolve(PRODUCT_INFO_FILE_NAME)
    val exportBuildNumber = decodeProductJson(Files.readString(productInfoFile), context).buildNumber
    check(exportBuildNumber == context.buildNumber) {
      "The Windows export $export has the build number $exportBuildNumber, and the build has ${context.buildNumber}. " +
      "Pass the same build number to the build scripts and to Bazel (--ide_build_number)."
    }

    context.executeStep(spanBuilder("build Windows artifacts"), stepId = BuildOptions.WINDOWS_ARTIFACTS_STEP) {
      if (customizer.buildZipArchiveWithBundledJre && !context.isStepSkipped(BuildOptions.WINDOWS_ZIP_STEP)) {
        val zipNameSuffix = suffix(arch) + customizer.zipArchiveWithBundledJreSuffix
        fork("publish Windows ${zipNameSuffix}.zip distribution") {
          createChecksumAndGpgSignFiles(context) {
            publishPreBuiltWinZip(bazelZip, productInfoFile, zipNameSuffix, arch)
          }
        }
      }

      if (customizer.buildZipArchiveWithoutBundledJre && !context.isStepSkipped(BuildOptions.WINDOWS_ZIP_STEP)) {
        val zipNameSuffix = suffix(arch) + customizer.zipArchiveWithoutBundledJreSuffix
        fork("publish Windows ${zipNameSuffix}.zip distribution") {
          createChecksumAndGpgSignFiles(context) {
            if (bazelZipWithoutRuntime != null) {
              publishPreBuiltWinZip(bazelZipWithoutRuntime, productInfoWithoutRuntime, zipNameSuffix, arch)
            }
            else {
              val sourceHome = stagedHome ?: context.paths.tempDir.resolve("win.export-clean.${arch.name}").also { cleanExport ->
                NioFiles.deleteRecursively(cleanExport)
                copyExportWithoutDevMetadata(export, cleanExport)
              }
              val stage = context.paths.tempDir.resolve("win.home-without-runtime${zipNameSuffix}")
              stageHomeWithoutRuntime(sourceHome, PRODUCT_INFO_FILE_NAME, productInfoWithoutRuntime, stage, context.options.buildDateInSeconds)
              createBuildWinZipTask(
                WinContent(directories = listOf(stage), productJsonFile = stage.resolve(PRODUCT_INFO_FILE_NAME)),
                zipNameSuffix,
                arch,
              )
            }
          }
        }
      }

      context.executeStep(spanBuilder("build Windows installer").setAttribute("arch", arch.dirName), BuildOptions.WINDOWS_EXE_INSTALLER_STEP) {
        val preBuiltExe = checkNotNull(bazelExe) {
          "Windows export $export for ${arch.dirName} has no pre-built windowsExe"
        }
        fork("publish Windows ${arch.dirName} installer") {
          createChecksumAndGpgSignFiles(context) {
            publishPreBuiltWinExe(preBuiltExe, bazelUninstaller, productInfoFile, suffix(arch), arch)
          }
        }
      }
    }

    bundleRepairUtilityFromExport(export, arch)
  }

  private fun publishPreBuiltWinExe(
    sourceExe: Path,
    sourceUninstaller: Path?,
    productInfoFile: Path,
    archSuffix: String,
    arch: JvmArchitecture,
  ): Path {
    val baseName = context.productProperties.getBaseArtifactName(context)
    val installerFile = context.paths.artifactDir.resolve("${baseName}${archSuffix}.exe")
    val installerProductInfoJsonFile = installerFile.resolveProductInfoJsonSibling()
    return spanBuilder("publish Windows ${arch.dirName} .exe installer from Bazel")
      .setAttribute("sourceExe", sourceExe.toString())
      .setAttribute("installerFile", installerFile.toString())
      .setAttribute("arch", arch.dirName)
      .use {
        Files.createDirectories(installerFile.parent)
        Files.copy(sourceExe, installerFile, StandardCopyOption.REPLACE_EXISTING)
        context.notifyArtifactBuilt(installerFile)

        copyFile(productInfoFile, installerProductInfoJsonFile)
        context.notifyArtifactBuilt(installerProductInfoJsonFile)

        if (customizer.publishUninstaller) {
          val uninstallerSource = checkNotNull(sourceUninstaller) {
            "Windows uninstaller is required by customizer.publishUninstaller for ${arch.dirName}"
          }
          val uninstallerFileName = "Uninstall-${context.applicationInfo.productCode}-${arch.dirName}.exe"
          val uninstallerFile = context.paths.artifactDir.resolve(uninstallerFileName)
          Files.copy(uninstallerSource, uninstallerFile, StandardCopyOption.REPLACE_EXISTING)
          context.notifyArtifactBuilt(uninstallerFile)
        }
        installerFile
      }
  }

  private fun bundleRepairUtilityFromExport(export: Path, arch: JvmArchitecture) {
    context.executeStep(spanBuilder("bundle repair utility"), BuildOptions.REPAIR_UTILITY_BUNDLE_STEP) {
      if (!canBuildRepairUtilityBinaries(context)) {
        return@executeStep
      }
      val tempDir = Files.createTempDirectory(context.paths.tempDir, "win-export-manifest-")
      try {
        copyExportWithoutDevMetadata(export, tempDir)
        generateInstallationIntegrityManifest(unpackedDistribution = tempDir, os = OsFamily.WINDOWS, arch = arch, context = context)
      }
      finally {
        NioFiles.deleteRecursively(tempDir)
      }
    }
  }

  private fun checkBuildNumber() {
    Regex("\\d+").findAll(context.buildNumber).forEach {
      val number = it.value.toIntOrNull() ?: return@forEach
      require(number <= 65535) {
        "${context.buildNumber}: the build number component '$number' cannot exceed 65535"
      }
    }
  }

  /**
   * The content of a Windows `.zip` or `.exe`: the [directories] to pack, in order, and the [productJsonFile] that the
   * [directories] hold.
   */
  private class WinContent(@JvmField val directories: List<Path>, @JvmField val productJsonFile: Path)

  /**
   * Writes the `.zip` files and the `.exe` installer, then compares the `.exe` with the `.zip` that has the runtime.
   * [zipContent] gives the content of a `.zip` with or without the runtime, for its name suffix. [exeContent] gives the content
   * of the installer.
   */
  private fun buildWindowsArtifacts(
    arch: JvmArchitecture,
    distDir: Path,
    zipContent: (includeRuntime: Boolean, zipNameSuffix: String) -> WinContent,
    exeContent: () -> WinContent,
    preBuiltZip: (includeRuntime: Boolean) -> Path? = { null },
  ) {
    val (zipWithJbrPath, exePath) = context.executeStep(spanBuilder("build Windows artifacts"), stepId = BuildOptions.WINDOWS_ARTIFACTS_STEP) {
      setLastModifiedTime(distDir, context)

      val zipWithJbrJob = if (customizer.buildZipArchiveWithBundledJre && !context.isStepSkipped(BuildOptions.WINDOWS_ZIP_STEP)) {
        val zipNameSuffix = suffix(arch) + customizer.zipArchiveWithBundledJreSuffix
        fork("build Windows ${zipNameSuffix}.zip distribution") {
          val preBuilt = preBuiltZip(true)
          val zipWithJbrPath = if (preBuilt != null) {
            publishPreBuiltWinZip(preBuilt, zipContent(true, zipNameSuffix).productJsonFile, zipNameSuffix, arch)
          }
          else {
            createBuildWinZipTask(zipContent(true, zipNameSuffix), zipNameSuffix, arch)
          }
          createChecksumAndGpgSignFiles(context) {
            zipWithJbrPath
          }
          zipWithJbrPath
        }
      }
      else {
        null
      }

      if (customizer.buildZipArchiveWithoutBundledJre && !context.isStepSkipped(BuildOptions.WINDOWS_ZIP_STEP)) {
        val zipNameSuffix = suffix(arch) + customizer.zipArchiveWithoutBundledJreSuffix
        fork("build Windows ${zipNameSuffix}.zip distribution") {
          createChecksumAndGpgSignFiles(context) {
            val preBuilt = preBuiltZip(false)
            if (preBuilt != null) {
              publishPreBuiltWinZip(preBuilt, zipContent(false, zipNameSuffix).productJsonFile, zipNameSuffix, arch)
            }
            else {
              createBuildWinZipTask(zipContent(false, zipNameSuffix), zipNameSuffix, arch)
            }
          }
        }
      }

      val exeJob = context.executeStep(spanBuilder("build Windows installer").setAttribute("arch", arch.dirName), BuildOptions.WINDOWS_EXE_INSTALLER_STEP) {
        val content = exeContent()
        validateProductJson(jsonText = content.productJsonFile.readText(), content.directories, installationArchives = emptyList(), context)
        fork("build Windows ${arch.dirName} installer") {
          buildNsisInstaller(content.directories, content.productJsonFile, suffix(arch), customizer, context, arch)?.also {
            createChecksumAndGpgSignFiles(context) {
              it
            }
          }
        }
      }

      // the forks end inside the step, so both paths are known here
      zipWithJbrJob?.await() to exeJob?.await()
    } ?: (null to null)

    if (zipWithJbrPath != null && exePath != null) {
      if (context.options.isInDevelopmentMode) {
        Span.current().addEvent("comparing .zip and .exe skipped in development mode")
      }
      else if (!SystemInfoRt.isLinux) {
        Span.current().addEvent("comparing .zip and .exe is not supported on ${SystemInfoRt.OS_NAME}")
      }
      else {
        checkThatExeInstallerAndZipWithJbrAreTheSame(zipWithJbrPath, exePath, arch, context.paths.tempDir, context)
      }
    }
  }

  override fun writeProductInfoFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean): Path {
    return writeProductJsonFile(targetDir, arch, withRuntime, context)
  }

  override fun writeVmOptions(distBinDir: Path): Path = writeWindowsVmOptions(distBinDir, context)

  override fun writeEmbeddedFrontendVmOptions(distBinDir: Path): Path? {
    return context.getEmbeddedFrontendProductContext()?.let { writeWindowsVmOptions(distBinDir, it) }
  }

  override fun distributionFilesBuilt(arch: JvmArchitecture): List<Path> {
    val archSuffix = suffix(arch)
    return sequenceOf(
      "${archSuffix}.exe",
      "${archSuffix}${customizer.zipArchiveWithBundledJreSuffix}.zip",
      "${archSuffix}${customizer.zipArchiveWithoutBundledJreSuffix}.zip"
    )
      .map { suffix -> context.productProperties.getBaseArtifactName(context) + suffix }
      .map(context.paths.artifactDir::resolve)
      .filter { it.exists() }
      .toList()
  }

  override fun isRuntimeBundled(file: Path): Boolean = !file.name.contains(customizer.zipArchiveWithoutBundledJreSuffix)

  private fun generateScripts(distBinDir: Path, arch: JvmArchitecture, context: BuildContext) {
    val fullName = context.applicationInfo.fullProductName
    val baseName = context.productProperties.baseFileName
    val scriptName = "${baseName}.bat"
    val vmOptionsFileName = "${context.add64IfNeeded(baseName)}.exe"

    val classPathJars = context.bootClassPathJarNames
    var classPath = ""
    for (jar in classPathJars) {
      classPath += "\nECHO|SET /P=\"\"%IDE_HOME:\\=/%/lib/${jar}\";\" >> \"%ARG_FILE%\""
    }

    val additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.WINDOWS, arch, isScript = true)
    val winScripts = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/win/scripts")
    val actualScriptNames = Files.newDirectoryStream(winScripts).use { dirStream -> dirStream.map { it.fileName.toString() }.sorted() }

    val expectedScriptNames = listOf("executable-template.bat", "format.bat", "inspect.bat", "ltedit.bat")
    check(actualScriptNames == expectedScriptNames) {
      "Expected script names '${expectedScriptNames.joinToString(separator = " ")}', " +
      "but got '${actualScriptNames.joinToString(separator = " ")}' " +
      "in ${winScripts}. Please review ${WindowsDistributionBuilder::class.java.name} and update accordingly"
    }

    substituteTemplatePlaceholders(
      inputFile = winScripts.resolve("executable-template.bat"),
      outputFile = distBinDir.resolve(scriptName),
      placeholder = "@@",
      values = listOf(
        Pair("product_full", fullName),
        Pair("product_uc", context.productProperties.getEnvironmentVariableBaseName(context.applicationInfo)),
        Pair("product_vendor", context.applicationInfo.shortCompanyName),
        Pair("vm_options", vmOptionsFileName),
        Pair("system_selector", context.systemSelector),
        Pair("ide_jvm_args", additionalJvmArguments.joinToString(separator = " ")),
        Pair("class_path", classPath),
        Pair("base_name", baseName),
        Pair("main_class_name", context.ideMainClassName),
      )
    )

    val inspectScript = context.productProperties.inspectCommandName
    for (fileName in listOf("format.bat", "inspect.bat", "ltedit.bat")) {
      substituteTemplatePlaceholders(
        inputFile = winScripts.resolve(fileName),
        outputFile = distBinDir.resolve(fileName),
        placeholder = "@@",
        values = listOf(
          Pair("product_full", fullName),
          Pair("script_name", scriptName),
        )
      )
    }

    if (inspectScript != "inspect") {
      val targetPath = distBinDir.resolve("${inspectScript}.bat")
      Files.move(distBinDir.resolve("inspect.bat"), targetPath)
      context.patchInspectScript(targetPath)
    }

    FileSet(distBinDir)
      .include("*.bat")
      .enumerate()
      .forEach { file ->
        transformFile(file) { target ->
          Files.writeString(target, toDosLineEndings(Files.readString(file)))
        }
      }
  }

  private fun publishPreBuiltWinZip(sourceZip: Path, productJsonFile: Path, zipNameSuffix: String, arch: JvmArchitecture): Path {
    val baseName = context.productProperties.getBaseArtifactName(context)
    val targetFile = context.paths.artifactDir.resolve("${baseName}${zipNameSuffix}.zip")
    val targetFileProductInfoJson = targetFile.resolveProductInfoJsonSibling()
    return spanBuilder("publish Windows ${zipNameSuffix}.zip from Bazel")
      .setAttribute("sourceZip", sourceZip.toString())
      .setAttribute("targetFile", targetFile.toString())
      .setAttribute("arch", arch.dirName)
      .use {
        Files.createDirectories(targetFile.parent)
        Files.copy(sourceZip, targetFile, StandardCopyOption.REPLACE_EXISTING)
        copyFile(productJsonFile, targetFileProductInfoJson)
        val zipPrefix = customizer.getRootDirectoryName(context.applicationInfo, context.buildNumber)
        validateProductJson(targetFile, zipPrefix, context)
        context.notifyArtifactBuilt(targetFile)
        context.notifyArtifactBuilt(targetFileProductInfoJson)
        targetFile
      }
  }

  private fun createBuildWinZipTask(content: WinContent, zipNameSuffix: String, arch: JvmArchitecture): Path {
    val baseName = context.productProperties.getBaseArtifactName(context)
    val targetFile = context.paths.artifactDir.resolve("${baseName}${zipNameSuffix}.zip")
    val targetFileProductInfoJson = targetFile.resolveProductInfoJsonSibling()

    spanBuilder("build Windows ${zipNameSuffix}.zip distribution")
      .setAttribute("targetFile", targetFile.toString())
      .setAttribute("arch", arch.dirName)
      .use {
        val dirs = content.directories
        copyFile(content.productJsonFile, targetFileProductInfoJson)

        val zipPrefix = customizer.getRootDirectoryName(context.applicationInfo, context.buildNumber)

        zipDirWithDistInstaller(
          tool = NativeBinaryDownloader.getDistTool("dist-installer"),
          archive = targetFile,
          rootDir = zipPrefix,
          directories = dirs,
          compress = context.options.compressZipFiles,
          buildDateInSeconds = context.options.buildDateInSeconds,
        )
        validateProductJson(targetFile, zipPrefix, context)
        context.notifyArtifactBuilt(targetFile)
        context.notifyArtifactBuilt(targetFileProductInfoJson)
        targetFile
      }

    return targetFile
  }

  private fun buildWinLauncher(winDistPath: Path, arch: JvmArchitecture, copyLicense: Boolean, customizer: WindowsDistributionCustomizer, context: BuildContext) {
    spanBuilder("build Windows executable").use {
      val appInfo = context.applicationInfo
      val icoPath = if (context.isLanguageServer) "no-icon" else locateIcoFileForWindowsLauncher(customizer, context).absolutePathString()

      val productVersion = context.buildNumber
        .replace(".SNAPSHOT", ".0")
        .replace("-SNAPSHOT", ".0")
        .let { version ->
          version + ".0".repeat(3 - version.count { it == '.' })
        }
      val launcherProperties = mapOf(
        "CompanyName" to appInfo.companyName,
        "LegalCopyright" to "Copyright 2000-${LocalDate.now().year} ${appInfo.companyName}",
        "ProductName" to appInfo.productNameWithEdition,
        "ProductVersion" to "$productVersion-${appInfo.productCode}", // "242.1234.56.0-IU"
      )

      val (winExe, licensePath, conExe) = NativeBinaryDownloader.getLauncher(context, OsFamily.WINDOWS, arch)

      if (copyLicense) {
        copyFile(licensePath, winDistPath.resolve("license/launcher-third-party-libraries.html"))
      }

      if (customizer.includeGuiLauncher) {
        val properties = launcherProperties + ("FileDescription" to appInfo.productNameWithEdition + " (GUI launcher)")
        val targetExe = winDistPath.resolve("bin/${context.add64IfNeeded(context.productProperties.baseFileName)}.exe")
        patchLauncher(winExe, targetExe, properties, icoPath, context)
      }
      if (customizer.includeConsoleLauncher) {
        require(conExe != null) {
          "Console launcher is required but the binary is missing"
        }
        val properties = launcherProperties + ("FileDescription" to appInfo.productNameWithEdition + " (console launcher)")
        val targetExe = winDistPath.resolve("bin/${context.productProperties.baseFileName}.exe")
        patchLauncher(conExe, targetExe, properties, icoPath, context)
      }
    }
  }

  private fun patchLauncher(exeIn: Path, exeOut: Path, properties: Map<String, String>, icoPath: String, context: BuildContext) {
    val launcherPropertiesPath = createTempFile(context.paths.tempDir, "launcher-", ".properties")
      .writeLines(properties.map { [k, v] -> "${k}=${v}" })
    val resourcePath = "${context.paths.communityHomeDir}/native/XPlatLauncher/resources/windows/resource.h"
    val jvmArgs = listOf("-Djava.awt.headless=true")
    val generatorModule = context.outputProvider.findRequiredModule("intellij.tools.launcherGenerator")
    val classPath = context.getModuleRuntimeClasspath(generatorModule, forTests = false).map { it.toString() }
    runJava(
      mainClass = "com.pme.launcher.LauncherGeneratorMain",
      args = listOf(
        exeIn.absolutePathString(), resourcePath, launcherPropertiesPath.absolutePathString(), icoPath, exeOut.absolutePathString()
      ),
      jvmArgs, classPath, context.stableJavaExecutable
    )
  }

  private fun checkThatExeInstallerAndZipWithJbrAreTheSame(
    zipPath: Path,
    exePath: Path,
    arch: JvmArchitecture,
    tempDir: Path,
    context: BuildContext,
  ) = CompareDistributionsSemaphore.withPermit {
    fun compareStreams(stream1: InputStream, stream2: InputStream): Boolean {
      val b1 = ByteArray(DEFAULT_BUFFER_SIZE)
      val b2 = ByteArray(DEFAULT_BUFFER_SIZE)
      stream1.use { s1 ->
        stream2.use { s2 ->
          while (true) {
            val l1 = s1.readNBytes(b1, 0, b1.size)
            val l2 = s2.readNBytes(b2, 0, b2.size)
            if (l1 != l2) return false
            if (l1 <= 0) return true
            if (!Arrays.equals(b1, 0, l1, b2, 0, l2)) return false
          }
        }
      }
    }

    val tempExe = Files.createTempDirectory(tempDir, "exe-${arch.dirName}")
    try {
      spanBuilder("compare zip and exe contents")
        .setAttribute("zipPath", zipPath.toString())
        .setAttribute("exePath", exePath.toString())
        .use {
          runProcess(args = listOf("7z", "x", "-bd", exePath.toString()), workingDir = tempExe)
          // deleting NSIS-related files that appear after manual unpacking of .exe installer and do not belong to its contents
          @Suppress("SpellCheckingInspection")
          NioFiles.deleteRecursively(tempExe.resolve($$"$PLUGINSDIR"))
          Files.deleteIfExists(tempExe.resolve("bin/Uninstall.exe.nsis"))
          Files.deleteIfExists(tempExe.resolve("bin/Uninstall.exe"))

          val differences = ZipFile.Builder().setSeekableByteChannel(Files.newByteChannel(zipPath)).get().use { zipFile ->
            zipFile.entries.asSequence()
              .filter { !it.isDirectory }
              .toList()
              .mapConcurrent { entry ->
                val entryPath = Path.of(entry.name)
                val fileInExe = tempExe.resolve(entryPath)
                if (Files.notExists(fileInExe)) {
                  entryPath.toString() to true
                }
                else {
                  val isDifferent = if (fileInExe.fileSize() != entry.size) {
                    true
                  }
                  else if (entry.size < 2 * FileUtilRt.MEGABYTE) {
                    !fileInExe.readBytes().contentEquals(zipFile.getInputStream(entry).readAllBytes())
                  }
                  else {
                    !compareStreams(fileInExe.inputStream().buffered(FileUtilRt.MEGABYTE), zipFile.getInputStream(entry).buffered(FileUtilRt.MEGABYTE))
                  }
                  NioFiles.deleteRecursively(fileInExe)
                  if (isDifferent) entryPath.toString() to false else null
                }
              }
              .filterNotNull()
          }

          val extraInZip = ArrayList<String>()
          val differ = ArrayList<String>()
          for ((entryPath, isOnlyInZip) in differences) {
            if (isOnlyInZip) {
              extraInZip.add(entryPath)
            }
            else {
              differ.add(entryPath)
            }
          }

          val extraInExe = Files.walk(tempExe)
            .filter { Files.isRegularFile(it) }
            .map { tempExe.relativize(it).toString() }
            .toList()

          if (extraInExe.isNotEmpty() || extraInZip.isNotEmpty() || differ.isNotEmpty()) {
            error(buildString {
              if (extraInZip.isNotEmpty()) {
                append("Files present only in ZIP:\n")
                extraInZip.forEach { append("  ").append(it).append('\n') }
              }
              if (extraInExe.isNotEmpty()) {
                append("Files present only in EXE:\n")
                extraInExe.forEach { append("  ").append(it).append('\n') }
              }
              if (differ.isNotEmpty()) {
                append("Files with different content:\n")
                differ.forEach { append("  ").append(it).append('\n') }
              }
            })
          }
        }
      if (!context.options.buildStepsToSkip.contains(BuildOptions.REPAIR_UTILITY_BUNDLE_STEP)) {
        generateInstallationIntegrityManifest(unpackedDistribution = tempExe, os = OsFamily.WINDOWS, arch = arch, context = context)
      }
    }
    finally {
      NioFiles.deleteRecursively(tempExe)
    }
  }

  private fun writeWindowsVmOptions(distBinDir: Path, context: BuildContext): Path {
    val vmOptionsFile = distBinDir.resolve("${context.add64IfNeeded(context.productProperties.baseFileName)}.exe.vmoptions")
    val vmOptions = generateVmOptions(context, extra = osVmOptions(OsFamily.WINDOWS, context.productProperties.platformPrefix))
    writeVmOptions(vmOptionsFile, vmOptions, separator = "\r\n")
    return vmOptionsFile
  }

  private fun writeProductJsonFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean, context: BuildContext): Path {
    val baseName = context.add64IfNeeded(context.productProperties.baseFileName)
    val json = generateProductInfoJson(
      relativePathToBin = "bin",
      builtinModules = context.builtinModules(),
      launch = listOf(
        ProductInfoLaunchData.create(
          os = OsFamily.WINDOWS.osName,
          arch = arch.dirName,
          launcherPath = "bin/${baseName}.exe",
          javaExecutablePath = if (withRuntime) "jbr/bin/java.exe" else null,
          vmOptionsFilePath = "bin/${baseName}.exe.vmoptions",
          bootClassPathJarNames = context.bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.WINDOWS, arch),
          mainClass = context.ideMainClassName,
          stdioRedirectArg = context.productProperties.stdioRedirectArg,
          customCommands = run {
            if (context.productProperties.launcherCustomCommands) {
              val vmOptionsFilePath: (BuildContext) -> String = { clientCtx ->
                "bin/${clientCtx.add64IfNeeded(clientCtx.productProperties.baseFileName)}.exe.vmoptions"
              }
              listOfNotNull(
                generateEmbeddedFrontendLaunchData(arch, OsFamily.WINDOWS, context, vmOptionsFilePath),
                generateIjLightLaunchData(arch, OsFamily.WINDOWS, context, vmOptionsFilePath),
                generateQodanaLaunchData(context, arch, OsFamily.WINDOWS),
                generateStdioMcpRunnerLaunchData(context, OsFamily.WINDOWS)
              )
            }
            else emptyList()
          },
        )
      ),
      context
    )
    val file = targetDir.resolve(PRODUCT_INFO_FILE_NAME)
    writeProductInfoJson(file, json, context)
    return file
  }

  private fun toDosLineEndings(x: String): String = x.replace("\r", "").replace("\n", "\r\n")
}
