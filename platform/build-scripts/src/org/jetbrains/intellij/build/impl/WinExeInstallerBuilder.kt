// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.io.Decompressor
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.downloadFileToCacheLocation
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.productInfo.resolveProductInfoJsonSibling
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * Writes the `.exe` installer with the files of [installationDirectories], in order. [productInfoJsonFile] is the
 * `product-info.json` file that the installer holds.
 */
internal fun buildNsisInstaller(
  installationDirectories: List<Path>,
  productInfoJsonFile: Path,
  suffix: String,
  customizer: WindowsDistributionCustomizer,
  context: BuildContext,
  arch: JvmArchitecture,
): Path? {
  if (OsFamily.currentOs == OsFamily.MACOS && !context.options.isInDevelopmentMode) {
    Span.current().addEvent("Windows installers shouldn't be built on macOS in production mode")
    return null
  }

  val communityHome = context.paths.communityHomeDir
  val installerFileName = context.productProperties.getBaseArtifactName(context) + suffix
  val uninstallerFileName = "Uninstall-${context.applicationInfo.productCode}-${arch.dirName}.exe"
  Span.current().setAttribute(installerFileName, installerFileName)

  val useBigNsis = context.options.useNsisBigInstaller ?: customizer.useBigNsisInstaller
  val box = context.paths.tempDir.resolve("winInstaller${suffix}")
  val nsisDir = prepareNsis(context, box, useBigNsis)

  val appInfo = context.applicationInfo
  val installerFile = context.paths.artifactDir.resolve("${installerFileName}.exe")
  val nsiLogDir = context.paths.buildOutputDir.resolve("log/nsi${suffix}")
  val imagesDir = customizer.installerImagesPath ?: context.productProperties.imagesDirectoryPath!!.resolve("win")
  val uninstallerOut = if (customizer.publishUninstaller) {
    context.paths.artifactDir.resolve(uninstallerFileName)
  }
  else {
    null
  }
  val uninstallerSignClient = if (uninstallerOut != null && !context.isStepSkipped(BuildOptions.WIN_SIGN_STEP)) {
    context.proprietaryBuildTools.signTool.commandLineClient(context, OsFamily.currentOs, JvmArchitecture.currentJvmArch)
      ?: error("No command line sign tool is configured")
  }
  else {
    null
  }

  spanBuilder("run NSIS tool to build .exe installer for Windows").use {
    buildNsisInstallerWithDistInstaller(
      tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
      request = NsisInstallerRequest(
        directories = installationDirectories,
        nsisDir = nsisDir,
        nsisConfDir = communityHome.resolve("build/conf/nsis"),
        communityDir = communityHome,
        images = listOf(imagesDir),
        customNsiFiles = customizer.customNsiConfigurationFiles,
        manufacturer = appInfo.shortCompanyName,
        fullName = customizer.getFullNameIncludingEdition(appInfo),
        majorVersion = appInfo.majorVersion,
        minorVersion = appInfo.minorVersion,
        isEap = appInfo.isEAP,
        buildNumber = context.buildNumber,
        buildDateInSeconds = context.options.buildDateInSeconds,
        arch = arch.name,
        baseFileName = context.productProperties.baseFileName,
        productCode = appInfo.productCode,
        associateIpr = customizer.associateIpr,
        fileAssociations = customizer.fileAssociations,
        alternativeFullName = customizer.getAlternativeFullNameIncludingEdition(appInfo),
        uninstallFeedbackUrl = if (appInfo.isEAP) null else customizer.getUninstallFeedbackPageUrl(appInfo),
        installDirName = customizer.getNameForInstallDirAndDesktopShortcut(context),
        systemSelector = context.systemSelector,
        logDir = nsiLogDir,
        out = installerFile,
        uninstallerOut = uninstallerOut,
        uninstallerSignClient = uninstallerSignClient,
        uninstallerSignContentType = if (uninstallerSignClient != null) "application/x-exe" else null,
        uninstallerSignExtensions = if (uninstallerSignClient != null) BuildOptions.WIN_SIGN_OPTIONS else emptyMap(),
      ),
    )
  }

  check(Files.exists(installerFile)) { "Windows installer wasn't created." }
  context.executeStep(spanBuilder("sign").setAttribute("file", installerFile.toString()), BuildOptions.WIN_SIGN_STEP) {
    context.signFiles(listOf(installerFile), options = BuildOptions.WIN_SIGN_OPTIONS)
  }
  context.notifyArtifactBuilt(installerFile)

  val installerProductInfoJsonFile = installerFile.resolveProductInfoJsonSibling()
  copyFile(productInfoJsonFile, installerProductInfoJsonFile)
  context.notifyArtifactBuilt(installerProductInfoJsonFile)

  if (uninstallerOut != null) {
    check(Files.exists(uninstallerOut)) { "Windows uninstaller is missing: $uninstallerOut" }
    context.notifyArtifactBuilt(uninstallerOut)
  }

  return installerFile
}

private fun prepareNsis(context: BuildContext, tempDir: Path, useBig: Boolean): Path {
  val nsisDir = context.options.useLocalNSIS?.let { Path.of(it) } ?: run {
    // NSISBI ships the same layout as stock NSIS, so only the name and version differ.
    val artifact = if (useBig) "NSISBI" else "NSIS"
    val nsisVersion = context.dependenciesProperties.property(if (useBig) "nsisbiBuild" else "nsisBuild")
    val nsisUrl = "https://cache-redirector.jetbrains.com/files/ij/intellij-build-dependencies/org/jetbrains/intellij/deps/${artifact.lowercase()}/${artifact}-${nsisVersion}.zip"
    val nsisZip = downloadFileToCacheLocation(nsisUrl, context.paths.communityHomeDirRoot, context.httpSession)
    Decompressor.Zip(nsisZip).withZipExtensions().extract(tempDir)
    val nsisDir = tempDir.resolve("NSIS")
    require(nsisDir.isDirectory()) { "'${nsisDir.fileName}' is missing from ${nsisUrl}" }
    nsisDir
  }
  val ext = if (OsFamily.currentOs == OsFamily.WINDOWS) ".exe" else "-${OsFamily.currentOs.dirName}-${JvmArchitecture.currentJvmArch.dirName}"
  val nsisBin = nsisDir.resolve("Bin/makensis${ext}")
  require(nsisBin.isRegularFile()) { "'${nsisDir.fileName}' is missing" }
  NioFiles.setExecutable(nsisBin)
  return nsisDir
}
