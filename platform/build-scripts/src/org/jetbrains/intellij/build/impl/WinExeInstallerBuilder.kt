// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.io.Decompressor
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.downloadFileToCacheLocation
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.productInfo.resolveProductInfoJsonSibling
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.setLastModifiedTime
import kotlin.time.Duration.Companion.hours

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

  val (nsisDir, nsisBin) = prepareNsis(context, box, useBigNsis)

  val nsiConfDir = box.resolve("nsi-conf")
  Files.createDirectories(nsiConfDir)
  NioFiles.copyRecursively(context.paths.communityHomeDir.resolve("build/conf/nsis"), nsiConfDir)

  if (OsFamily.currentOs != OsFamily.WINDOWS) {
    val ideaNsiPath = nsiConfDir.resolve("idea.nsi")
    Files.writeString(ideaNsiPath, BuildUtils.replaceAll(
      text = Files.readString(ideaNsiPath),
      replacements = mapOf($$"${IMAGES_LOCATION}\\" to $$"${IMAGES_LOCATION}/"),
      marker = "")
    )
  }

  val generator = NsisFileListGenerator()
  for (directory in installationDirectories) {
    generator.addDirectory(directory)
  }
  generator.generateInstallerFile(nsiConfDir.resolve("idea_win.nsh"))
  generator.generateUninstallerFile(nsiConfDir.resolve("un_idea_win.nsh"))

  prepareConfigurationFiles(nsiConfDir, uninstallerFileName, customizer, context, arch)
  for (file in customizer.customNsiConfigurationFiles) {
    val copy = nsiConfDir.resolve(file.fileName)
    Files.copy(file, copy, StandardCopyOption.REPLACE_EXISTING)
    copy.setLastModifiedTime(FileTime.from(context.options.buildDateInSeconds, TimeUnit.SECONDS))
  }

  val nsiLogDir = context.paths.buildOutputDir.resolve("log/nsi${suffix}")
  NioFiles.deleteRecursively(nsiLogDir)
  NioFiles.copyRecursively(nsiConfDir, nsiLogDir)

  spanBuilder("run NSIS tool to build .exe installer for Windows").use {
    val timeout = 2.hours
    if (OsFamily.currentOs == OsFamily.WINDOWS) {
      runProcess(
        args = listOf(
          nsisBin.toString(),
          "/V2",
          "/DCOMMUNITY_DIR=${communityHome}",
          "/DIPR=${customizer.associateIpr}",
          "/DOUT_DIR=${context.paths.artifactDir}",
          "/DOUT_FILE=${installerFileName}",
          "${nsiConfDir}/idea.nsi",
        ),
        workingDir = box,
        timeout = timeout,
        attachStdOutToException = true,
      )
    }
    else {
      @Suppress("SpellCheckingInspection")
      runProcess(
        args = listOf(
          nsisBin.toString(),
          "-V2",
          "-DCOMMUNITY_DIR=${communityHome}",
          "-DIPR=${customizer.associateIpr}",
          "-DOUT_DIR=${context.paths.artifactDir}",
          "-DOUT_FILE=${installerFileName}",
          "${nsiConfDir}/idea.nsi",
        ),
        workingDir = box,
        timeout = timeout,
        additionalEnvVariables = mapOf("NSISDIR" to nsisDir.toString(), "LC_CTYPE" to "C.UTF-8"),
        attachStdOutToException = true,
      )
    }
  }

  val installerFile = context.paths.artifactDir.resolve("${installerFileName}.exe")
  check(Files.exists(installerFile)) { "Windows installer wasn't created." }
  context.executeStep(spanBuilder("sign").setAttribute("file", installerFile.toString()), BuildOptions.WIN_SIGN_STEP) {
    context.signFiles(listOf(installerFile), options = BuildOptions.WIN_SIGN_OPTIONS)
  }
  context.notifyArtifactBuilt(installerFile)

  val installerProductInfoJsonFile = installerFile.resolveProductInfoJsonSibling()
  copyFile(productInfoJsonFile, installerProductInfoJsonFile)
  context.notifyArtifactBuilt(installerProductInfoJsonFile)

  if (customizer.publishUninstaller) {
    val uninstallerFile = context.paths.artifactDir.resolve(uninstallerFileName)
    check(Files.exists(uninstallerFile)) { "Windows uninstaller is missing: $uninstallerFile" }
    context.notifyArtifactBuilt(uninstallerFile)
  }

  return installerFile
}

private fun prepareNsis(context: BuildContext, tempDir: Path, useBig: Boolean): Pair<Path, Path> {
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
  return nsisDir to nsisBin
}

private fun prepareConfigurationFiles(nsiConfDir: Path, uninstallerFileName: String, customizer: WindowsDistributionCustomizer, context: BuildContext, arch: JvmArchitecture) {
  val expectedArch = when (arch) {  // https://learn.microsoft.com/en-us/windows/win32/sysinfo/image-file-machine-constants
    JvmArchitecture.x64 -> 0x8664  // IMAGE_FILE_MACHINE_AMD64
    JvmArchitecture.aarch64 -> 0xAA64  // IMAGE_FILE_MACHINE_ARM64
  }
  val fileAssociations =
    if (customizer.fileAssociations.isEmpty()) "NoAssociation"
    else customizer.fileAssociations.joinToString(separator = ",") { if (it.startsWith(".")) it else ".${it}" }
  val appInfo = context.applicationInfo
  val uninstallFeedbackPage = if (appInfo.isEAP) null else customizer.getUninstallFeedbackPageUrl(appInfo)
  val installDirAndShortcutName = customizer.getNameForInstallDirAndDesktopShortcut(context)
  val fileVersionNum = amendVersionNumber(context.buildNumber.replace(".SNAPSHOT", ".0"))
  val productVersionNum = amendVersionNumber(appInfo.majorVersion + '.' + appInfo.minorVersion)
  val versionString = if (appInfo.isEAP) context.buildNumber else "${appInfo.majorVersion}.${appInfo.minorVersion}"

  val uninstallerCopy = context.paths.artifactDir.resolve(uninstallerFileName)
  val uninstallerSignCmd = when {
    !customizer.publishUninstaller -> {
      "echo uninstaller not published"
    }
    !context.isStepSkipped(BuildOptions.WIN_SIGN_STEP) -> {
      val signTool = prepareSignTool(nsiConfDir, context, uninstallerCopy)
      "'${signTool}' '%1'"
    }
    OsFamily.currentOs == OsFamily.WINDOWS -> {
      $$"COPY /B /Y $\\\"%1$\\\" $\\\"$${uninstallerCopy}$\\\""
    }
    else -> {
      "cp -f '%1' '${uninstallerCopy}'"
    }
  }

  Files.writeString(nsiConfDir.resolve("config.nsi"), $$"""
    !define INSTALLER_ARCH $${expectedArch}
    !define IMAGES_LOCATION "$${customizer.installerImagesPath ?: context.productProperties.imagesDirectoryPath!!.resolve("win")}"

    !define MANUFACTURER "$${appInfo.shortCompanyName}"
    !define MUI_PRODUCT "$${customizer.getFullNameIncludingEdition(appInfo)}"
    !define MUI_PRODUCT_ALT "$${customizer.getAlternativeFullNameIncludingEdition(appInfo) ?: ""}"
    !define PRODUCT_EXE_FILE "$${context.productProperties.baseFileName}64.exe"
    !define PRODUCT_ICON_FILE "install.ico"
    !define PRODUCT_UNINSTALL_ICON_FILE "uninstall.ico"
    !define PRODUCT_LOGO_FILE "logo.bmp"
    !define PRODUCT_HEADER_FILE "headerlogo.bmp"
    !define ASSOCIATION "$${fileAssociations}"
    !define UNINSTALL_WEB_PAGE "$${uninstallFeedbackPage ?: ""}"

    !define MUI_VERSION_MAJOR "$${appInfo.majorVersion}"
    !define MUI_VERSION_MINOR "$${appInfo.minorVersion}"
    !define VER_BUILD $${context.buildNumber}
    !define FILE_VERSION_NUM $${fileVersionNum}
    !define PRODUCT_VERSION_NUM $${productVersionNum}
    !define INSTALL_DIR_AND_SHORTCUT_NAME "$${installDirAndShortcutName}"
    !define PRODUCT_WITH_VER "${MUI_PRODUCT} $${versionString}"
    !define PRODUCT_PATHS_SELECTOR "$${context.systemSelector}"

    !uninstfinalize "$${uninstallerSignCmd}"
    """.trimIndent())
}

private fun amendVersionNumber(base: String): String = base + ".0".repeat(3 - base.count { it == '.' })

private val UNINSTALLER_SIGN_RETRY_DELAYS_SECS = intArrayOf(2, 5, 10)

internal const val UNIX_TRANSIENT_CODESIGN_ERE: String =
  "internal server error|bad gateway|service unavailable|gateway time-?out|too many requests" +
  "|connection reset|connection refused|unexpected eof|timed out|tls handshake timeout|i/o timeout|client\\.timeout" +
  "|deadline exceeded|broken pipe|temporary failure in name resolution|no such host|server misbehaving|eai_again" +
  "|client connection lost|server sent goaway|use of closed network connection" +
  "|network is unreachable|host is unreachable|no route to host|forcibly closed" +
  "|((^|[^[:alnum:]_/.])(http/[0-9.]+|http|status|status_code|statuscode|code|returned|got|received|response|error)[[:space:]:=(\"']+|<title>)(429|500|502|503|504)([^[:alnum:]]|$)" +
  "|(^|[^[:alnum:]/\\_.-])timeout([^[:alnum:]_.-]|$)" +
  "|: eof([^[:alnum:]_]|$)"

private fun prepareSignTool(nsiConfDir: Path, context: BuildContext, uninstallerCopy: Path): Path {
  val toolFile =
    context.proprietaryBuildTools.signTool.commandLineClient(context, OsFamily.currentOs, JvmArchitecture.currentJvmArch)
    ?: error("No command line sign tool is configured")
  val scriptContent = renderUninstallerSignScript(
    os = OsFamily.currentOs,
    nsiConfDir = nsiConfDir,
    toolFile = toolFile,
    uninstallerCopy = uninstallerCopy,
    signOptions = BuildOptions.WIN_SIGN_OPTIONS,
  )
  val scriptFile = Files.writeString(nsiConfDir.resolve("sign-tool.cmd"), scriptContent)
  NioFiles.setExecutable(scriptFile)
  return scriptFile
}

internal fun renderUninstallerSignScript(
  os: OsFamily,
  nsiConfDir: Path,
  toolFile: Path,
  uninstallerCopy: Path,
  signOptions: Map<String, String> = BuildOptions.WIN_SIGN_OPTIONS,
  retryDelaysSecs: IntArray = UNINSTALLER_SIGN_RETRY_DELAYS_SECS,
): String {
  // Moving the file back and forth is required for NSIS to fail if signing did not happen.
  return when (os) {
    OsFamily.WINDOWS -> renderWindowsUninstallerSignScript(
      nsiConfDir = nsiConfDir,
      toolFile = toolFile,
      uninstallerCopy = uninstallerCopy,
      signOptions = signOptions,
      retryDelaysSecs = retryDelaysSecs,
    )
    OsFamily.LINUX, OsFamily.MACOS, OsFamily.OHOS -> renderUnixUninstallerSignScript(
      nsiConfDir = nsiConfDir,
      toolFile = toolFile,
      uninstallerCopy = uninstallerCopy,
      signOptions = signOptions,
      retryDelaysSecs = retryDelaysSecs,
    )
  }
}

private fun renderWindowsUninstallerSignScript(
  nsiConfDir: Path,
  toolFile: Path,
  uninstallerCopy: Path,
  signOptions: Map<String, String>,
  retryDelaysSecs: IntArray,
): String {
  val extensions = signOptions.takeIf { it.isNotEmpty() }
    ?.entries
    ?.joinToString(prefix = " -extensions ", separator = ",") { "${it.key}=${it.value}" }
    ?: ""
  val signedDir = "${nsiConfDir}\\_signed"
  val uninstaller = "${nsiConfDir}\\Uninstall.exe"
  val signedUninstaller = "${signedDir}\\Uninstall.exe"
  val maxAttempts = retryDelaysSecs.size + 1
  return buildString {
    append("@ECHO OFF\r\n")
    append("SETLOCAL\r\n")
    append("MOVE /Y \"%~1\" \"").append(uninstaller).append("\"\r\n")
    append("IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n")
    append("SET ATTEMPT=0\r\n")
    append(":RETRY_SIGN\r\n")
    append("SET /A ATTEMPT+=1\r\n")
    append("IF EXIST \"").append(signedDir).append("\" RD /S /Q \"").append(signedDir).append("\"\r\n")
    append("MKDIR \"").append(signedDir).append("\"\r\n")
    append("IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n")
    append("\"").append(toolFile).append('"').append(extensions)
      .append(" -denoted-content-type application/x-exe -signed-files-dir \"")
      .append(signedDir).append("\" \"").append(uninstaller).append("\"\r\n")
    append("SET SIGN_EXIT=%ERRORLEVEL%\r\n")
    append("IF %SIGN_EXIT% EQU 0 GOTO SIGN_OK\r\n")
    append("IF %ATTEMPT% GEQ ").append(maxAttempts).append(" EXIT /B %SIGN_EXIT%\r\n")
    append("SET WAIT_PINGS=0\r\n")
    for ((index, delaySecs) in retryDelaysSecs.withIndex()) {
      if (delaySecs > 0) {
        append("IF %ATTEMPT% EQU ").append(index + 1).append(" SET WAIT_PINGS=").append(delaySecs + 1).append("\r\n")
      }
    }
    append("IF %WAIT_PINGS% GTR 0 ping -n %WAIT_PINGS% 127.0.0.1 >nul\r\n")
    append("GOTO RETRY_SIGN\r\n")
    append(":SIGN_OK\r\n")
    append("COPY /B /Y \"").append(signedUninstaller).append("\" \"").append(uninstallerCopy).append("\"\r\n")
    append("IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n")
    append("MOVE /Y \"").append(signedUninstaller).append("\" \"%~1\"\r\n")
    append("IF NOT %ERRORLEVEL% EQU 0 EXIT /B %ERRORLEVEL%\r\n")
  }
}

private fun renderUnixUninstallerSignScript(
  nsiConfDir: Path,
  toolFile: Path,
  uninstallerCopy: Path,
  signOptions: Map<String, String>,
  retryDelaysSecs: IntArray,
): String {
  val confUninst = posixSingleQuote(nsiConfDir.resolve("Uninstall.exe").toString())
  val signedDirPath = nsiConfDir.resolve("_signed")
  val signedDir = posixSingleQuote(signedDirPath.toString())
  val signedUninst = posixSingleQuote(signedDirPath.resolve("Uninstall.exe").toString())
  val copyPath = posixSingleQuote(uninstallerCopy.toString())
  val logPrefix = posixSingleQuote(nsiConfDir.resolve("sign-uninstaller").toString())
  val transientPattern = posixSingleQuote(UNIX_TRANSIENT_CODESIGN_ERE)
  val command = buildList {
    add(posixSingleQuote(toolFile.toString()))
    if (signOptions.isNotEmpty()) {
      add("'-extensions'")
      add(posixSingleQuote(signOptions.entries.joinToString(",") { "${it.key}=${it.value}" }))
    }
    add("'-denoted-content-type'")
    add("'application/x-exe'")
    add("'-signed-files-dir'")
    add(signedDir)
    add(confUninst)
  }.joinToString(" ")
  val delayItems = buildString {
    for (delay in retryDelaysSecs) {
      append(delay).append(' ')
    }
    append("''")
  }
  return buildString {
    append("#!/bin/sh\n")
    append("set -eu\n")
    append("mv -f \"\$1\" ").append(confUninst).append('\n')
    append("log_file=").append(logPrefix).append("\".\$\$.log\"\n")
    append("trap 'rm -f \"\$log_file\"' EXIT\n")
    append("for delay in ").append(delayItems).append("; do\n")
    append("  rm -rf ").append(signedDir).append('\n')
    append("  mkdir -p ").append(signedDir).append('\n')
    append("  status=0\n")
    append("  ").append(command).append(" >\"\$log_file\" 2>&1 || status=\$?\n")
    append("  if [ \"\$status\" -eq 0 ]; then\n")
    append("    break\n")
    append("  fi\n")
    append("  if [ -z \"\$delay\" ] || ! grep -Eiq -e ").append(transientPattern).append(" -- \"\$log_file\"; then\n")
    append("    cat \"\$log_file\" >&2\n")
    append("    exit \"\$status\"\n")
    append("  fi\n")
    append("  if [ \"\$delay\" -gt 0 ]; then\n")
    append("    sleep \"\$delay\"\n")
    append("  fi\n")
    append("done\n")
    append("cp -f ").append(signedUninst).append(' ').append(copyPath).append('\n')
    append("mv -f ").append(signedUninst).append(" \"\$1\"\n")
  }
}

private fun posixSingleQuote(value: String): String = "'${value.replace("'", "'\"'\"'")}'"
