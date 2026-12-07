// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.dev.frontend.devBuild

import com.intellij.diagnostic.StartUpMeasurer
import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.util.ExecUtil
import com.intellij.ide.AppLifecycleListener
import com.intellij.idea.AppMode
import com.intellij.openapi.application.ex.ApplicationEx
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.getOrLogException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.NlsSafe
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.platform.ide.productInfo.IdeProductInfo
import com.intellij.util.text.DateFormatUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.jvm.optionals.getOrNull

private const val GIT_TIMEOUT_MILLIS = 2_000

/**
 * A SHA-1 or a SHA-256 commit hash.
 */
private val COMMIT_HASH = Regex("[0-9a-f]{40}([0-9a-f]{24})?")

/**
 * The `HEAD` file of a repository that keeps its refs in a reftable names this branch.
 */
private const val REFTABLE_HEAD_REF = "refs/heads/.invalid"

/**
 * Gives the [DevBuildInfo] of the running dev build.
 *
 * [DevBuildInfoAppLifecycleListener] creates the service before the first frame.
 * So the service reads the branch at the start, and a branch change after the start does not change it.
 * The build time is the start time of the IDE, because a dev build launch builds the IDE immediately before the start.
 */
@Service(Service.Level.APP)
internal class DevBuildInfoService(private val coroutineScope: CoroutineScope) {
  /**
   * The info of the dev build, or `null` if the IDE is not a dev build or its checkout has no git branch.
   */
  val info: DevBuildInfo? = runCatching { readDevBuildInfo() }.getOrLogException(logger<DevBuildInfoService>())

  /**
   * The first line of the message of [DevBuildInfo.commit], or `null` until git gives it.
   */
  @Volatile
  var commitSubject: @NlsSafe String? = null
    private set

  /**
   * The IDE that started the dev build, or `null` until the service finds it, or if no IDE started the dev build.
   */
  @Volatile
  var parentIde: ParentIde? = null
    private set

  init {
    if (info != null) {
      coroutineScope.launch(Dispatchers.IO) {
        parentIde = runCatching { findParentIde() }.getOrLogException(logger<DevBuildInfoService>())
        commitSubject = info.commit?.let { commit ->
          runCatching { readCommitSubject(info.checkout, commit) }.getOrLogException(logger<DevBuildInfoService>())
        }
      }
    }
  }

  /**
   * Opens the checkout in [parentIde]. If the IDE already shows the project, it brings the project window to the front.
   *
   * The launcher gives the path to the running IDE and exits.
   * The launcher gets no `<envVarBaseName>_VM_OPTIONS` and `<envVarBaseName>_PROPERTIES` variables.
   * The dev build can inherit them with its own files, and the launcher then gives the path to the dev build.
   */
  fun openInParentIde() {
    val ide = parentIde ?: return
    val checkout = info?.checkout ?: return
    coroutineScope.launch(Dispatchers.IO) {
      try {
        startLauncher(ide, checkout)
      }
      catch (e: IOException) {
        logger<DevBuildInfoService>().warn("Cannot open $checkout in ${ide.launcher}", e)
      }
    }
  }

  private fun startLauncher(ide: ParentIde, checkout: Path) {
    val processBuilder = ProcessBuilder(ide.launcher.toString(), checkout.toString())
      .redirectOutput(ProcessBuilder.Redirect.DISCARD)
      .redirectError(ProcessBuilder.Redirect.DISCARD)
    ide.envVarBaseName?.let { base ->
      processBuilder.environment().keys.removeAll(setOf("${base}_VM_OPTIONS", "${base}_PROPERTIES"))
    }
    processBuilder.start()
  }

  companion object {
    fun getInstance(): DevBuildInfoService = service()
  }
}

/**
 * Creates [DevBuildInfoService] in a dev build before the first frame.
 */
internal class DevBuildInfoAppLifecycleListener : AppLifecycleListener {
  override fun appFrameCreated(commandLineArgs: List<String>) {
    if (AppMode.isRunningFromDevBuild()) {
      DevBuildInfoService.getInstance()
    }
  }
}

private fun readDevBuildInfo(): DevBuildInfo? {
  if (!AppMode.isRunningFromDevBuild()) return null
  val checkout = AppMode.getDevIdeaProjectDir()?.toNioPathOrNull() ?: return null
  val head = try {
    readGitHead(checkout)
  } catch (e: IOException) {
   logger<DevBuildInfoService>().warn("Cannot read the git branch of $checkout", e)
   return null
 } ?: return null
  val startTimeMillis = (StartUpMeasurer.getStartTime() + StartUpMeasurer.getStartTimeUnixNanoDiff()) / 1_000_000
  return DevBuildInfo(
    branch = head.branch,
    commit = head.commit,
    checkout = checkout,
    buildTime = DateFormatUtil.formatTime(startTimeMillis),
    buildDateTime = DateFormatUtil.formatDateTime(startTimeMillis),
  )
}

/**
 * The branch and the commit of `HEAD` of a git repository. [commit] is `null` if the branch has no commit yet.
 */
internal data class GitHead(val branch: String, val commit: String?)

/**
 * Reads `HEAD` of the git repository of [checkout] from the files in its git directory, without a git process.
 * [checkout] can be a subdirectory of the repository. A detached `HEAD` gives the short commit hash as the branch.
 * Returns `null` if [checkout] is in no git repository, or if the repository keeps its refs in a reftable.
 */
@Throws(IOException::class)
internal fun readGitHead(checkout: Path): GitHead? {
  return try {
    readGitHeadFiles(checkout)
  }
  catch (e: InvalidPathException) {
    // a git file has a text that is no path, for example a damaged `.git` file
    throw IOException("A git file of $checkout has a wrong path", e)
  }
}

private fun readGitHeadFiles(checkout: Path): GitHead? {
  val gitDir = generateSequence(checkout) { it.parent }.firstNotNullOfOrNull { findGitDir(it) } ?: return null
  val head = Files.readString(gitDir / "HEAD").trim()
  if (!head.startsWith("ref:")) {
    return when {
      COMMIT_HASH.matches(head) -> GitHead(head.take(10), head)
      else -> null
    }
  }

  return when (val ref = head.removePrefix("ref:").trim()) {
    REFTABLE_HEAD_REF -> null
    else -> GitHead(ref.removePrefix("refs/heads/"), readRefCommit(gitDir, ref))
  }
}

/**
 * Returns the commit of [ref] from its loose ref file or from the `packed-refs` file.
 * Returns `null` if the ref has no commit, or if it is a symbolic ref.
 */
private fun readRefCommit(gitDir: Path, ref: String): String? {
  // a worktree keeps its branches in the common git directory, which the `commondir` file gives
  val commonDirFile = gitDir / "commondir"
  val commonDir = when {
    Files.isRegularFile(commonDirFile) -> gitDir / Files.readString(commonDirFile).trim()
    else -> gitDir
  }
  val looseRef = commonDir / ref
  val packedRefs = commonDir / "packed-refs"
  val commit = when {
    Files.isRegularFile(looseRef) -> Files.readString(looseRef).trim()
    Files.isRegularFile(packedRefs) -> Files.readAllLines(packedRefs).firstOrNull { it.substringAfter(' ', "") == ref }
      ?.substringBefore(' ')
    else -> null
  }
  return commit?.takeIf { COMMIT_HASH.matches(it) }
}

/**
 * Returns the git directory of [dir], or `null` if [dir] has no `.git`.
 */
private fun findGitDir(dir: Path): Path? {
  val dotGit = dir / ".git"
  return when {
    Files.isDirectory(dotGit) -> dotGit
    // a worktree or a submodule: the file is `gitdir: <path>`
    Files.isRegularFile(dotGit) -> dir / Files.readString(dotGit).trim().removePrefix("gitdir:").trim()
    else -> null
  }
}

/**
 * Returns the first line of the message of [commit] in the git checkout [checkout].
 * It runs `git log`, because git keeps most commits compressed in pack files. Do not call it on the EDT.
 * Returns `null` if git fails or does not end in [GIT_TIMEOUT_MILLIS].
 */
internal fun readCommitSubject(checkout: Path, commit: String): String? {
  // `log.showSignature` in the git config adds the signature check to the output
  val commandLine = GeneralCommandLine("git", "log", "-1", "--no-show-signature", "--format=%s", commit)
    .withWorkingDirectory(checkout)
    .withCharset(StandardCharsets.UTF_8)
  val output = try {
    ExecUtil.execAndGetOutput(commandLine, GIT_TIMEOUT_MILLIS)
  }
  catch (e: ExecutionException) {
    logger<DevBuildInfoService>().warn("Cannot read the message of the commit $commit in $checkout", e)
    return null
  }
  if (output.isTimeout || output.exitCode != 0) {
    logger<DevBuildInfoService>().warn("Cannot read the message of the commit $commit in $checkout: ${output.stderr}")
    return null
  }
  return output.stdout.trim().ifEmpty { null }
}

/**
 * Returns the nearest parent process that is an installed IDE.
 * Returns `null` if no parent process is an IDE, for example when an external terminal starts the dev build.
 */
private fun findParentIde(): ParentIde? {
  return generateSequence(ProcessHandle.current().parent().getOrNull()) { it.parent().getOrNull() }
    .mapNotNull { process -> process.info().command().getOrNull()?.toNioPathOrNull() }
    .firstNotNullOfOrNull { findIdeOfCommand(it) }
}

/**
 * Returns the installed IDE whose launcher or bundled java is [command], or `null` if [command] is not in an IDE.
 *
 * The command is `<home>/bin/<launcher>`, `<name>.app/Contents/MacOS/<launcher>`, or `<home>/jbr/bin/java` for a start script.
 * The launch entries of the `product-info.json` file give these paths relative to the directory of the file.
 */
internal fun findIdeOfCommand(command: Path): ParentIde? {
  for (home in listOfNotNull(command.parent?.parent, command.parent?.parent?.parent)) {
    val productInfoFile = listOf(ApplicationEx.PRODUCT_INFO_FILE_NAME_MAC, ApplicationEx.PRODUCT_INFO_FILE_NAME)
                            .map { home / it }
                            .firstOrNull { Files.isRegularFile(it) } ?: continue
    val productInfo = IdeProductInfo.getInstance().loadProductInfo(home) ?: continue
    val productInfoDir = productInfoFile.parent
    val launch = productInfo.launch.firstOrNull { launch ->
      listOfNotNull(launch.launcherPath, launch.javaExecutablePath).any { command.normalize() == productInfoDir.resolve(it).normalize() }
    } ?: continue
    return ParentIde(productInfoDir.resolve(launch.launcherPath).normalize(), productInfo.envVarBaseName)
  }
  return null
}
