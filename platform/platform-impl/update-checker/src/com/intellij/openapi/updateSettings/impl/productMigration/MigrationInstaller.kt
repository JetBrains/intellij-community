// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:OptIn(LowLevelLocalMachineAccess::class)

package com.intellij.openapi.updateSettings.impl.productMigration

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import com.intellij.execution.process.ProcessOutput
import com.intellij.execution.util.ExecUtil
import com.intellij.ide.IdeBundle
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.productMigration.readInstalledProductInfo
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.updateSettings.impl.DistributionInfo
import com.intellij.openapi.util.io.NioFiles
import com.intellij.util.SystemProperties
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.io.sha256Hex
import com.intellij.util.system.LowLevelLocalMachineAccess
import com.intellij.util.system.OS
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.Nls
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name

private val LOG = logger<MigrationInstallException>()

private const val MAC_DOWNLOAD_FILE_NAME = "distribution.dmg"
private const val WINDOWS_DOWNLOAD_FILE_NAME = "distribution.exe"
private const val LINUX_DOWNLOAD_FILE_NAME = "distribution.tar.gz"
private const val PROCESS_TIMEOUT_MS = 30 * 60 * 1000
private const val DETACH_TIMEOUT_MS = 60 * 1000
private const val CODESIGN_DISPLAY_TIMEOUT_MS = 60 * 1000

private const val CODESIGN = "/usr/bin/codesign"
private const val CODESIGN_INVALID = 1
private const val CODESIGN_REQUIREMENT_FAILED = 3
internal const val ALLOW_UNSIGNED_PROPERTY: String = "ide.update.migration.allow.unsigned"
private const val TEAM_ID_PREFIX = "TeamIdentifier="
private val TEAM_ID = Regex("[A-Z0-9]{10}")

internal const val PARTIAL_DIR_PREFIX: String = ".migration-partial-"
private const val STALE_PARTIAL_DIR_MS = 24 * 60 * 60 * 1000L

private val SHA256_LINE = Regex("([0-9a-fA-F]{64})(?:\\s+\\*?\\S.*)?")

/** The step of the migration install that fails. */
@ApiStatus.Internal
enum class MigrationInstallFailure {
  /** A URL, or the final URL after the redirects, is not allowed. */
  URL_NOT_ALLOWED,
  /** The download of the checksum file or of the distribution fails. */
  DOWNLOAD,
  /** The checksum file is not valid, or the checksum does not match. */
  CHECKSUM,
  /** A downloaded file fails the signature check, or the check cannot run. */
  SIGNATURE,
  /** The install folder exists, and it is not a trusted install of the product. */
  ALREADY_EXISTS,
  /** Another step of the install fails. */
  INSTALL,
}

/**
 * A failure of the migration install. The notification shows [userMessage]. The log gets the exception message.
 */
@ApiStatus.Internal
class MigrationInstallException(
  val kind: MigrationInstallFailure,
  val userMessage: @Nls String,
  logMessage: String,
  cause: Throwable? = null,
) : Exception(logMessage, cause)

/**
 * Returns the lower-case SHA-256 hex from the first non-blank line of a checksum file, or `null` for a bad format.
 * The accepted forms are `<hex>`, `<hex>  <name>` and `<hex> *<name>`. The name is not checked.
 */
@ApiStatus.Internal
fun parseSha256File(text: String): String? {
  val line = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
  return SHA256_LINE.matchEntire(line)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
}

/** Returns the one `*.app` directory in [mountPoint], or `null`. A symbolic link does not count. */
@ApiStatus.Internal
fun findSingleApp(mountPoint: Path): Path? =
  mountPoint.listDirectoryEntries("*.app").singleOrNull { it.isDirectory(LinkOption.NOFOLLOW_LINKS) }

/**
 * Runs [action] in an empty [workDir]. The folder is deleted after a success, a failure and a cancel.
 */
@ApiStatus.Internal
fun <T> withMigrationWorkDir(workDir: Path, action: (Path) -> T): T {
  NioFiles.deleteRecursively(workDir)
  try {
    Files.createDirectories(workDir)
    return action(workDir)
  }
  finally {
    deleteLogged(workDir)
  }
}

/** The name of the downloaded file in the work folder. Windows starts the file, so the name has the file type of [os]. */
@ApiStatus.Internal
fun migrationDownloadFileName(os: OS = OS.CURRENT): String = when (os) {
  OS.Windows -> WINDOWS_DOWNLOAD_FILE_NAME
  OS.Linux -> LINUX_DOWNLOAD_FILE_NAME
  OS.macOS, OS.FreeBSD, OS.OHOS, OS.Other -> MAC_DOWNLOAD_FILE_NAME
}

/** Downloads [url] into [workDir] and returns the file. Its SHA-256 must match the checksum file `<url>.sha256`, which loads first. */
@ApiStatus.Internal
@RequiresBackgroundThread
fun downloadAndVerify(
  url: String,
  workDir: Path,
  indicator: ProgressIndicator,
  isAllowedUrl: (String) -> Boolean = { isAllowedContentUrl(it) },
  isAllowedFinalUrl: (String) -> Boolean = { isAllowedFinalContentUrl(it) },
): Path {
  if (!isAllowedUrl(url)) {
    throw MigrationInstallException(MigrationInstallFailure.URL_NOT_ALLOWED, IdeBundle.message("updates.migration.content.invalid"),
                                    "the distribution URL is not allowed: ${url}")
  }

  indicator.text = IdeBundle.message("updates.migration.progress.checksum")
  val checksumUrl = "${url}.sha256"
  val checksumText = try {
    download(checksumUrl, indicator, isAllowedUrl, isAllowedFinalUrl).toString(Charsets.UTF_8)
  }
  catch (e: MigrationUrlNotAllowedException) {
    throw checksumError(MigrationInstallFailure.URL_NOT_ALLOWED, "cannot load ${checksumUrl}: ${e.message}", e)
  }
  catch (e: IOException) {
    throw checksumError(MigrationInstallFailure.DOWNLOAD, "cannot load ${checksumUrl}: ${e.message}", e)
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    throw checksumError(MigrationInstallFailure.CHECKSUM, "cannot load ${checksumUrl}: ${e.message}", e)
  }
  val expected = parseSha256File(checksumText)
                 ?: throw checksumError(MigrationInstallFailure.CHECKSUM, "invalid checksum file ${checksumUrl}", cause = null)

  indicator.text = IdeBundle.message("updates.migration.progress.download")
  val target = workDir.resolve(migrationDownloadFileName())
  LOG.info("downloading ${url}")
  try {
    connectToAllowedUrl(url, isAllowedUrl, isAllowedFinalUrl) { it.saveToFile(target, indicator, true) }
  }
  catch (e: MigrationUrlNotAllowedException) {
    throw MigrationInstallException(MigrationInstallFailure.URL_NOT_ALLOWED, IdeBundle.message("updates.migration.content.invalid"),
                                    "cannot download ${url}: ${e.message}", e)
  }
  catch (e: IOException) {
    val reason = e.message ?: e.toString()
    throw MigrationInstallException(MigrationInstallFailure.DOWNLOAD, IdeBundle.message("updates.migration.error.download", reason),
                                    "cannot download ${url}: ${reason}", e)
  }

  indicator.checkCanceled()
  indicator.text = IdeBundle.message("updates.migration.progress.verify")
  indicator.text2 = ""
  indicator.isIndeterminate = true
  val actual = sha256Hex(target)
  if (actual != expected) {
    throw checksumError(MigrationInstallFailure.CHECKSUM, "the checksum of ${url} does not match: expected ${expected}, actual ${actual}",
                        cause = null)
  }
  return target
}

/**
 * Downloads and verifies the file of [distribution], installs it for the current user, and returns the installed application.
 * macOS gets the application in `~/Applications`. Windows gets it in the folder for the programs of the user.
 * Linux gets it in the common data folder of the IDEs, with an entry in the application menu.
 */
@RequiresBackgroundThread
internal fun installMigrationDistribution(distribution: DistributionInfo, indicator: ProgressIndicator): Path {
  return withMigrationWorkDir(PathManager.getTempDir().resolve("migration-update")) { workDir ->
    when (OS.CURRENT) {
      OS.macOS -> installMacDistribution(distribution, workDir, indicator)
      OS.Windows -> installWindowsDistribution(distribution, workDir, indicator)
      OS.Linux -> installLinuxDistribution(distribution, workDir, indicator)
      OS.FreeBSD, OS.OHOS, OS.Other -> throw installError("no install of the distribution for ${OS.CURRENT}")
    }
  }
}

private fun installMacDistribution(distribution: DistributionInfo, workDir: Path, indicator: ProgressIndicator): Path {
  val applications = Path.of(SystemProperties.getUserHome(), "Applications")
  val isTrusted = { app: Path -> isTrustedMacApp(app, indicator) }
  return installMacApp(
    applications = applications,
    product = distribution.product,
    indicator = indicator,
    isTrusted = isTrusted,
    download = { downloadAndVerify(distribution.fileUrl, workDir, indicator) },
    installImage = { dmg -> installDiskImage(dmg, applications, distribution.product, indicator, isTrusted) },
  )
}

/**
 * Returns the Unified IDE with the product code [product] in [applications], or `null`.
 * It looks at each `*.app` folder of [applications], one level deep.
 * A folder is a match when it is not a symbolic link, its `product-info.json` has [product], and [isTrusted] accepts it.
 * A folder that fails the check is not a match, and it does not change.
 * From more than one match, the result is the folder with the last name in the order of `String`.
 */
@ApiStatus.Internal
fun findInstalledMacApp(applications: Path, product: String, isTrusted: (Path) -> Boolean): Path? {
  val apps = try {
    applications.listDirectoryEntries("*.app")
  }
  catch (e: IOException) {
    LOG.info("cannot list ${applications}: ${e.message}")
    return null
  }
  return apps
    .filter { it.isDirectory(LinkOption.NOFOLLOW_LINKS) && readInstalledProductInfo(it, OS.macOS)?.productCode == product }
    .sortedByDescending { it.name }
    .firstOrNull { isTrusted(it) }
}

/**
 * Installs the distribution with the product code [product] into [applications], or uses an installed Unified IDE.
 * See [findInstalledMacApp]. [download] gives the disk image, and [installImage] installs the application from it.
 * Both run only when no installed Unified IDE matches.
 */
@ApiStatus.Internal
fun installMacApp(
  applications: Path,
  product: String,
  indicator: ProgressIndicator,
  isTrusted: (Path) -> Boolean,
  download: () -> Path,
  installImage: (dmg: Path) -> Path,
): Path {
  indicator.text = IdeBundle.message("updates.migration.progress.verify")
  findInstalledMacApp(applications, product, isTrusted)?.let {
    LOG.info("${it} is already installed, and the disk image is not downloaded")
    return it
  }
  return installImage(download())
}

private fun installDiskImage(dmg: Path, applications: Path, product: String, indicator: ProgressIndicator, isTrusted: (Path) -> Boolean): Path {
  indicator.text = IdeBundle.message("updates.migration.progress.install")
  indicator.text2 = ""
  indicator.isIndeterminate = true

  val mountPoint = Files.createTempDirectory(PathManager.getTempDir(), "migration-mount")
  try {
    runCommand(GeneralCommandLine("hdiutil", "attach", "-readonly", "-nobrowse", "-noautoopen", "-noautofsck", "-noverify",
                                  "-mountpoint", mountPoint.toString(), dmg.toString()), indicator)
    val app = findSingleApp(mountPoint) ?: throw installError("the disk image has no single application: ${mountPoint.listDirectoryEntries()}")
    val copy = { source: Path, target: Path -> runCommand(GeneralCommandLine("ditto", source.toString(), target.toString()), indicator) }
    return installMountedApp(app, applications, product, indicator, copy, isTrusted)
  }
  finally {
    detach(mountPoint)
  }
}

/**
 * Copies [app] into [applications], or reuses an installed application with the product code [product].
 * The IDE uses an application only when [isTrusted] accepts it. It never deletes or changes an application that exists before the call.
 *
 * [copy] copies an application to a path that does not exist. The copy goes into a partial folder of this call in [applications].
 * A rename then makes the install, and it never replaces an application.
 * When another IDE installs the application during the copy, the IDE uses it after the same check.
 * After a success, a failure and a cancel, the partial folder is deleted.
 * A partial folder of an IDE that did not end as usual stays. A later call deletes it when it is older than a day.
 */
@ApiStatus.Internal
fun installMountedApp(
  app: Path,
  applications: Path,
  product: String,
  indicator: ProgressIndicator,
  copy: (source: Path, target: Path) -> Unit,
  isTrusted: (Path) -> Boolean,
): Path {
  Files.createDirectories(applications)
  val target = applications.resolve(app.fileName.toString())
  if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
    return useInstalledApp(target, product, indicator, isTrusted)
  }
  return copyApp(app, target, product, indicator, copy, isTrusted)
}

private fun useInstalledApp(target: Path, product: String, indicator: ProgressIndicator, isTrusted: (Path) -> Boolean): Path {
  val productCode = readInstalledProductInfo(target)?.productCode
  if (productCode != product) {
    throw existsError(target, "${target} has the product code ${productCode}, expected ${product}")
  }
  indicator.text = IdeBundle.message("updates.migration.progress.verify")
  if (!isTrusted(target)) {
    throw existsError(target, "${target} fails the signature check")
  }
  LOG.info("${target} is already installed and is not copied")
  return target
}

private fun copyApp(
  app: Path,
  target: Path,
  product: String,
  indicator: ProgressIndicator,
  copy: (source: Path, target: Path) -> Unit,
  isTrusted: (Path) -> Boolean,
): Path {
  val applications = target.parent
  deleteStalePartialDirs(applications)
  val partial = try {
    Files.createTempDirectory(applications, PARTIAL_DIR_PREFIX)
  }
  catch (e: IOException) {
    throw installError("cannot make a folder in ${applications}: ${e.message}", e)
  }
  try {
    // the system takes a folder with the name `*.app` as an application, so the copy has another name until the check accepts it
    val copied = partial.resolve("${target.fileName}.partial")
    copy(app, copied)
    indicator.text = IdeBundle.message("updates.migration.progress.verify")
    if (!isTrusted(copied)) {
      throw signatureError("${copied} fails the signature check")
    }
    try {
      // the rename replaces an empty folder, and it fails for a folder with content
      Files.move(copied, target, StandardCopyOption.ATOMIC_MOVE)
    }
    catch (e: IOException) {
      if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
        throw installError("cannot move ${copied} to ${target}: ${e}", e)
      }
      // another IDE of the user installed the application during the copy
      return useInstalledApp(target, product, indicator, isTrusted)
    }
    return target
  }
  finally {
    deleteLogged(partial)
  }
}

/** Returns the value of the `TeamIdentifier=` line of the `codesign -dv` output, or `null` when the value is not a team ID. */
@ApiStatus.Internal
fun parseCodesignTeam(output: String): String? {
  val team = output.lineSequence().firstOrNull { it.startsWith(TEAM_ID_PREFIX) }?.removePrefix(TEAM_ID_PREFIX) ?: return null
  return team.takeIf { TEAM_ID.matches(it) }
}

/**
 * The two Developer ID fields reject an "Apple Development" certificate of the same team, which has the same OU.
 */
@ApiStatus.Internal
fun macCodeRequirement(team: String): String {
  require(TEAM_ID.matches(team)) { "not a team ID: ${team}" }
  return "anchor apple generic and certificate 1[field.1.2.840.113635.100.6.2.6] " +
         "and certificate leaf[field.1.2.840.113635.100.6.1.13] and certificate leaf[subject.OU] = \"${team}\""
}

/** Returns the team of the signature of [app], or `null` for no signature, an ad hoc signature, or a failure. */
private fun readMacAppTeam(app: Path): String? {
  val command = GeneralCommandLine(CODESIGN, "-dv", "--verbose=2", app.toString())
  val output = try {
    ExecUtil.execAndGetOutput(command, CODESIGN_DISPLAY_TIMEOUT_MS)
  }
  catch (e: ExecutionException) {
    LOG.warn("cannot run ${command.commandLineString}", e)
    return null
  }
  if (output.exitCode != 0) {
    LOG.info("${command.commandLineString}: exit code ${output.exitCode}, timeout ${output.isTimeout}, ${output.stderr.trim()}")
    return null
  }
  // codesign writes the information to stderr
  return parseCodesignTeam(output.stderr) ?: null.also { LOG.info("${app} has no team ID") }
}

/**
 * Returns `false` when the signature of [app] is not a valid signature of the team of the running IDE.
 * Throws the usual install error when the check cannot run.
 */
@ApiStatus.Internal
fun isTrustedMacApp(
  app: Path,
  indicator: ProgressIndicator,
  allowUnsigned: Boolean = System.getProperty(ALLOW_UNSIGNED_PROPERTY).toBoolean(),
  runningTeam: () -> String? = { runningAppBundle()?.let(::readMacAppTeam) },
): Boolean {
  if (allowUnsigned) {
    LOG.info("the signature check of ${app} is off: -D${ALLOW_UNSIGNED_PROPERTY}=true")
    return true
  }
  val team = runningTeam() ?: throw signatureError("the running IDE has no team ID, so the signature of ${app} cannot be checked")
  return macCodeSatisfies(app, macCodeRequirement(team), indicator)
}

/** Returns `false` when `codesign` rejects [app]. Throws the usual install error when `codesign` fails for another reason. */
private fun macCodeSatisfies(app: Path, requirement: String, indicator: ProgressIndicator): Boolean {
  val command = GeneralCommandLine(CODESIGN, "--verify", "--deep", "--strict", "-R=${requirement}", app.toString())
  val output = runProcess(command, indicator)
  return when (output.exitCode) {
    0 -> true
    CODESIGN_INVALID, CODESIGN_REQUIREMENT_FAILED -> {
      LOG.info("${app} fails the signature check: exit code ${output.exitCode}, ${output.stderr.trim()}")
      false
    }
    else -> throw commandError(command.commandLineString, output, MigrationInstallFailure.SIGNATURE)
  }
}

private fun runningAppBundle(): Path? {
  val home = PathManager.getHomeDir()
  val app = home.parent
  if (home.fileName?.toString() != "Contents" || app?.fileName?.toString()?.endsWith(".app") != true) {
    LOG.info("the running IDE is not in an application bundle: ${home}")
    return null
  }
  return app
}

private fun runCommand(command: GeneralCommandLine, indicator: ProgressIndicator) {
  val output = runProcess(command, indicator)
  if (output.exitCode != 0) {
    throw commandError(command.commandLineString, output, MigrationInstallFailure.INSTALL)
  }
}

/** It does not check the exit code. */
private fun runProcess(command: GeneralCommandLine, indicator: ProgressIndicator): ProcessOutput {
  val commandLine = command.commandLineString
  LOG.info("running ${commandLine}")
  val handler = try {
    CapturingProcessHandler(command)
  }
  catch (e: ExecutionException) {
    throw installError("cannot run ${commandLine}: ${e.message}", e)
  }
  return runProcess(handler, commandLine, indicator, PROCESS_TIMEOUT_MS)
}

/**
 * Waits for the process of [handler]. A cancel of [indicator] and the time limit end the process tree.
 * The time limit gives the usual install error. It does not check the exit code.
 */
internal fun runProcess(handler: CapturingProcessHandler, commandLine: String, indicator: ProgressIndicator, timeoutMs: Int): ProcessOutput {
  val output = handler.runProcessWithProgressIndicator(indicator, timeoutMs)
  if (output.isCancelled) {
    throw ProcessCanceledException()
  }
  if (output.isTimeout) {
    throw commandError(commandLine, output, MigrationInstallFailure.INSTALL)
  }
  return output
}

private fun commandError(commandLine: String, output: ProcessOutput, kind: MigrationInstallFailure): MigrationInstallException =
  MigrationInstallException(kind, IdeBundle.message("updates.migration.error.install"),
                            "${commandLine} failed: exit code ${output.exitCode}, timeout ${output.isTimeout}, ${output.stderr.trim()}")

private fun detach(mountPoint: Path) {
  try {
    val output = ExecUtil.execAndGetOutput(GeneralCommandLine("hdiutil", "detach", "-force", mountPoint.toString()), DETACH_TIMEOUT_MS)
    if (output.exitCode != 0) {
      LOG.info("hdiutil detach ${mountPoint}: exit code ${output.exitCode}, ${output.stderr.trim()}")
    }
    Files.deleteIfExists(mountPoint)
  }
  catch (e: Exception) {
    rethrowControlFlowException(e)
    LOG.warn("cannot detach or delete ${mountPoint}", e)
  }
}

internal fun deleteLogged(path: Path) {
  try {
    NioFiles.deleteRecursively(path)
  }
  catch (e: IOException) {
    LOG.warn("cannot delete ${path}", e)
  }
}

/**
 * A live install changes its partial folder only at the start, so the age limit is much longer than an unpack or a copy.
 * A failure is logged, because the install does not need the cleanup.
 */
internal fun deleteStalePartialDirs(parent: Path) {
  val limit = System.currentTimeMillis() - STALE_PARTIAL_DIR_MS
  val dirs = try {
    parent.listDirectoryEntries("${PARTIAL_DIR_PREFIX}*")
  }
  catch (e: IOException) {
    LOG.info("cannot list ${parent}: ${e.message}")
    return
  }
  for (dir in dirs) {
    try {
      if (dir.isDirectory(LinkOption.NOFOLLOW_LINKS) && Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).toMillis() < limit) {
        LOG.info("deleting the old partial folder ${dir}")
        deleteLogged(dir)
      }
    }
    catch (e: IOException) {
      LOG.info("cannot read ${dir}: ${e.message}")
    }
  }
}

private fun checksumError(kind: MigrationInstallFailure, logMessage: String, cause: Throwable?): MigrationInstallException =
  MigrationInstallException(kind, IdeBundle.message("updates.migration.error.checksum"), logMessage, cause)

internal fun installError(reason: String, cause: Throwable? = null): MigrationInstallException =
  MigrationInstallException(MigrationInstallFailure.INSTALL, IdeBundle.message("updates.migration.error.install"), reason, cause)

/** The user message is the one of [installError]. */
internal fun signatureError(reason: String): MigrationInstallException =
  MigrationInstallException(MigrationInstallFailure.SIGNATURE, IdeBundle.message("updates.migration.error.install"), reason)

internal fun existsError(target: Path, logMessage: String): MigrationInstallException =
  MigrationInstallException(MigrationInstallFailure.ALREADY_EXISTS, IdeBundle.message("updates.migration.error.exists", target.toString()),
                            logMessage)
