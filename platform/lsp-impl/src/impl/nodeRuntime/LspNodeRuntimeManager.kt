// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lsp.impl.nodeRuntime

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.checkCanceled
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelPlatform
import com.intellij.platform.eel.LocalEelApi
import com.intellij.platform.eel.environmentVariables
import com.intellij.platform.eel.fs.EelFileUtils
import com.intellij.platform.eel.pathSeparator
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.osFamily
import com.intellij.platform.eel.provider.toEelApi
import com.intellij.platform.eel.provider.utils.EelPathUtils
import com.intellij.platform.eel.provider.utils.EelSystemFolderUtils
import com.intellij.platform.eel.provider.utils.readWholeText
import com.intellij.platform.eel.spawnProcess
import com.intellij.platform.eel.where
import com.intellij.platform.lsp.api.LspBundle
import com.intellij.platform.lsp.impl.nodeRuntime.LspNodeRuntimeManager.Companion.PLATFORM_TO_NODE_ARTIFACT
import com.intellij.platform.lsp.impl.nodeRuntime.LspNodeRuntimeManager.Companion.extractTarOnTarget
import com.intellij.platform.lsp.impl.nodeRuntime.LspNodeRuntimeManager.Companion.runtimesDir
import com.intellij.util.EnvironmentUtil
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread
import com.intellij.util.io.Decompressor
import com.intellij.util.io.HttpRequests
import com.intellij.util.io.sha256Hex
import com.intellij.util.text.VersionComparatorUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermission
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.exists
import kotlin.io.path.isExecutable
import kotlin.time.Duration.Companion.milliseconds

private val logger = logger<LspNodeRuntimeManager>()

/**
 * The `PATH` a process gets: [binDir] first, then [shellDirectories].
 *
 * The values are in the form of the environment of [binDir], and the separator is the one of that
 * environment. For a project on WSL, the result is `/home/user/...:/usr/bin:/bin`.
 *
 * The `PATH` of the environment stays out, so only the managed runtime counts and a `node` the user
 * installed can never win. [binDir] comes first for the same reason.
 *
 * The shell directories must stay in. `npm exec` runs the resolved binary through a shell, so npm
 * fails with `spawn sh ENOENT` when it cannot find `sh`. These directories hold the shell itself and
 * the other standard commands, and they hold no version manager, so they add no second `node`.
 *
 * The value is for the machine of [binDir], which can be remote.
 */
@VisibleForTesting
internal fun managedPathValue(binDir: Path, shellDirectories: List<String>): String =
  (listOf(binDir.asEelPath().toString()) + shellDirectories).joinToString(binDir.osFamily.pathSeparator)

/**
 * The directories that hold the operating system shell of an environment with [osFamily].
 *
 * @param systemRoot the `SystemRoot` variable of a Windows environment. The value is not used on POSIX.
 */
@VisibleForTesting
internal fun shellDirectories(osFamily: EelOsFamily, systemRoot: String?): List<String> =
  when (osFamily) {
    EelOsFamily.Windows -> {
      val root = systemRoot ?: "C:\\Windows"
      listOf("$root\\System32", root)
    }
    EelOsFamily.Posix -> listOf("/usr/bin", "/bin")
  }

/**
 * Downloads and manages one pinned Node.js runtime for LSP servers that ship as NPM package.
 *
 * The runtime is a copy of the Node.js distribution from `nodejs.org`. It is extracted into the
 * system directory of the environment of the project, see [runtimesDir]. For a local project this is
 * the IDE system directory. For a project on WSL, in Docker or on SSH, it is the system directory that
 * an IDE would use on that machine, and the runtime is for the platform of that machine. That directory
 * holds data the IDE can build again, so a user who deletes it pays one more download and nothing else.
 * A server descriptor gets `node`, `npm` and `npx` from the runtime, so the user does not have to
 * install Node.js.
 *
 * The IDE downloads and verifies the archive on the local machine. For a remote environment,
 * [EelPathUtils.transferLocalContentToRemote] then sends the archive into the staging directory on the
 * target, and the `tar` of the target extracts it. See [installRuntime].
 *
 * This code is a reduced copy of the ACP agent runtime manager in
 * `plugins/air/frontback/acp/runtime/src/com/intellij/air/acp/runtime/registry/AcpRuntimeManager.kt`.
 * Read `plugins/air/frontback/acp/runtime/AGENTS.md` for the decisions behind the staging directory, the pinned
 * checksum and the version sweep. Two things are cut on purpose:
 * - **No `npm install` stage.** The original installs the agent package into its own folder and runs
 *   it with `npx --no`. This copy provides the runtime only, so a caller still uses `npx --yes`, which
 *   downloads the server package on the first launch.
 * - **The managed runtime only.** A `node` on the `PATH` of the environment is never found and never
 *   used. A process gets the runtime and the operating system shell on its `PATH`, and nothing else.
 *   See [managedPathValue].
 *
 * @see LspNodeRuntime
 */
@Service(Service.Level.APP)
@ApiStatus.Experimental
class LspNodeRuntimeManager {

  companion object {
    /** The registry key of the base URL that the Node.js distributions download from. */
    private const val NODE_DOWNLOAD_BASE_KEY = "lsp.node.runtime.download.base.url"

    /**
     * Suffix of the sibling staging directory an installation is built in, before the atomic rename onto
     * the final version directory. See [stagingDirFor] and [promoteStagedInstall].
     */
    private const val INCOMPLETE_INSTALL_DIR_SUFFIX = ".incomplete"

    /**
     * Generous cap for the post-install `--version` smoke test. On Windows the first run can be slow,
     * because antivirus scans the freshly extracted `node_modules`. A false timeout discards a good
     * install and starts a new download, so this errs high.
     */
    private const val INSTALL_VALIDATION_TIMEOUT_MS = 30_000L

    /**
     * The pinned Node.js version. 24.19.0 is the LTS line (Krypton).
     *
     * Change this together with [PLATFORM_TO_NODE_ARTIFACT].
     */
    const val NODE_VERSION: String = "24.19.0"

    /**
     * The Node.js distribution archives for [NODE_VERSION]: the `<os>-<arch>` file name part, plus
     * the SHA-256 the download is verified against. This map also states which hosts Node.js is
     * available on.
     *
     * You MUST update this together with [NODE_VERSION]. Replace every hash with the one from
     * `https://nodejs.org/dist/v<version>/SHASUMS256.txt`.
     */
    private val PLATFORM_TO_NODE_ARTIFACT: Map<LspNodeHost, NodeArtifact> = mapOf(
      LspNodeHost.MACOS_ARM64 to NodeArtifact("darwin-arm64", "8294b7aa9b03997481c06babf1e8b270c859358f27da57a11509afe537ac381d"),
      LspNodeHost.MACOS_X86_64 to NodeArtifact("darwin-x64", "d1b5e999db158c62fe8f7267a4476b035d8bd93b1a605bac24a3f0dd166e3316"),
      LspNodeHost.LINUX_ARM64 to NodeArtifact("linux-arm64", "d28c8a5bf0a808f0ed434a1dce8c54ae98f0371c0bd86ac58abc613f73e6643f"),
      LspNodeHost.LINUX_X86_64 to NodeArtifact("linux-x64", "f625d97cd707df4ff96254916fbc5ff014f09c09effe5a1e0ca8f6d41a8789d4"),
      LspNodeHost.WINDOWS_X86_64 to NodeArtifact("win-x64", "57f71ab3652e797d84acddc79c81cc9ff1c6ddb2a1974cdb83f00fee9bff4c73"),
      LspNodeHost.WINDOWS_ARM64 to NodeArtifact("win-arm64", "8502f4a50b458d4cc38ed8f2001556c2cd239d464920f74017926ccb1e1c157f"),
    )

    fun getInstance(): LspNodeRuntimeManager = service()

    /**
     * The directory on the machine of [eel] that holds one version directory per downloaded runtime.
     *
     * For a remote [eel], the lookup of the system directory reads the login shell environment of the
     * target, which can take seconds.
     */
    private suspend fun runtimesDir(eel: EelApi): Path = withContext(Dispatchers.IO) {
      runtimesDirIn(EelSystemFolderUtils.getSystemFolder(eel))
    }

    /** The directory under [systemFolder] that holds one version directory per downloaded runtime. */
    private fun runtimesDirIn(systemFolder: Path): Path = systemFolder.resolve("lsp-client").resolve("node")

    /**
     * The archive name for [host], or `null` when Node.js has no distribution for it.
     */
    @VisibleForTesting
    internal fun archiveFileName(host: LspNodeHost): String? {
      val prefix = distributionPrefix(host) ?: return null
      return "$prefix.${if (host.isWindows) "zip" else "tar.gz"}"
    }

    /**
     * The single directory the archive wraps everything in. Extraction strips it.
     */
    private fun distributionPrefix(host: LspNodeHost): String? {
      val artifact = PLATFORM_TO_NODE_ARTIFACT[host] ?: return null
      return "node-v$NODE_VERSION-${artifact.platformSuffix}"
    }

    /**
     * Finds an executable in the Node.js distribution layout under [versionDir]:
     * `<name>.cmd` or `<name>.exe` at the root on Windows, next to `node_modules/`, and `bin/<name>`
     * on Unix, where npm reaches `node_modules/` through its own `../lib/node_modules` lookup.
     */
    @VisibleForTesting
    internal fun findNodeExecutable(versionDir: Path, name: String, host: LspNodeHost): Path? {
      val execHome = if (host.isWindows) versionDir else versionDir.resolve("bin")
      if (!execHome.exists()) return null

      for (ext in if (host.isWindows) listOf(".exe", ".cmd", ".bat") else listOf("")) {
        val exec = execHome.resolve("$name$ext")
        if (exec.exists() && Files.isRegularFile(exec)) return exec
      }
      return null
    }

    /**
     * The sibling staging directory an installation is built in, before the atomic rename onto
     * [installDir]. It sits next to [installDir], so the rename stays on one filesystem. Its name is
     * predictable, so that even a leftover from a hard crash is reclaimed by the next
     * [cleanRuntimeDir].
     */
    @VisibleForTesting
    internal fun stagingDirFor(installDir: Path): Path =
      installDir.resolveSibling(installDir.fileName.toString() + INCOMPLETE_INSTALL_DIR_SUFFIX)

    /**
     * Prepares the staging [dir] for a new installation. It deletes whatever an interrupted attempt left
     * there, which is about 100 MB for Node.js. The package cache next to it goes with it, and npm
     * builds the cache again on the first use.
     *
     * Extraction over leftovers is not an option. An overwrite of a file that antivirus or the Search
     * Indexer holds open fails the whole installation.
     *
     * @return false if the cleanup failed, for example because a file is still locked. The caller must
     * stop the installation and try again later, instead of extraction into a dirty directory.
     */
    @VisibleForTesting
    internal fun cleanRuntimeDir(dir: Path): Boolean {
      try {
        if (dir.exists()) {
          val leftovers = Files.list(dir).use { stream -> stream.map { it.fileName.toString() }.toList() }
          logger.info("Cleaning the staging dir before an install: $dir, leftovers: $leftovers")
        }
        EelFileUtils.deleteRecursively(dir)
        Files.createDirectories(dir)
        return true
      }
      catch (e: Exception) {
        logger.warn("Failed to clean the staging dir before an install: $dir", e)
        return false
      }
    }

    /**
     * Best-effort removal of a staging directory, called from the installation `finally`. It does nothing
     * after [promoteStagedInstall] renamed the directory away, because the path is gone. In every other
     * case it removes the partial tree a failed installation left. It never throws, because a cleanup failure
     * must not hide the original result.
     */
    private fun deleteStagingQuietly(stagingDir: Path) {
      try {
        EelFileUtils.deleteRecursively(stagingDir)
      }
      catch (e: Exception) {
        logger.error("Failed to clean up the staging dir $stagingDir", e)
      }
    }

    /**
     * Publishes a complete installation. It renames [stagingDir] onto [installDir] in one step, so
     * [findRuntimeInVersionDir] never sees a partial tree and no completion marker is necessary.
     *
     * It removes an existing [installDir] first, because [StandardCopyOption.ATOMIC_MOVE] refuses to
     * replace a directory. Such a directory is a leftover, never a usable runtime, because
     * [ensureRuntime] returns before the download in that case.
     *
     * @return false if the rename failed. The staged directory stays for the next install to clean.
     */
    @VisibleForTesting
    internal fun promoteStagedInstall(stagingDir: Path, installDir: Path): Boolean {
      return try {
        if (installDir.exists()) {
          logger.info("Removing the existing runtime dir before the staged install goes in: $installDir")
          EelFileUtils.deleteRecursively(installDir)
        }
        try {
          Files.move(stagingDir, installDir, StandardCopyOption.ATOMIC_MOVE)
        }
        catch (e: AtomicMoveNotSupportedException) {
          // Every filesystem we install on supports an atomic move, so this must not happen. It is
          // logged as an error to learn about the environment. The staged dir is complete, so a plain
          // rename on the same filesystem still publishes a complete installation.
          logger.error("An atomic move is unexpectedly unsupported for $stagingDir -> $installDir. Falling back to a plain move.", e)
          Files.move(stagingDir, installDir)
        }
        logger.debug { "Promoted the staged install $stagingDir -> $installDir" }
        true
      }
      catch (e: Exception) {
        logger.warn("Failed to promote the staged install $stagingDir -> $installDir", e)
        false
      }
    }

    /**
     * Removes every version directory that is not [NODE_VERSION]. It runs once, after a successful
     * installation of that pin.
     *
     * [ensureRuntime] only looks at the pinned version, so every other tree is dead weight, which is
     * about 100 MB per Node.js release.
     *
     * The ACP manager removes only *older* versions, because it shares its directory with a second
     * copy of that engine that pins its own version. This directory has one owner, so it removes every
     * other version.
     *
     * Best-effort: a locked file must not fail the installation that just succeeded.
     */
    @VisibleForTesting
    internal fun deleteOtherRuntimeVersions(runtimesDir: Path) {
      try {
        val stale = Files.list(runtimesDir).use { stream ->
          stream.filter { candidate -> isStaleRuntimeVersionDir(candidate) }.toList()
        }
        for (dir in stale) {
          logger.info("Removing a superseded Node.js runtime: $dir")
          EelFileUtils.deleteRecursively(dir)
        }
      }
      catch (e: Exception) {
        logger.warn("Failed to remove the superseded Node.js runtimes under $runtimesDir", e)
      }
    }

    /**
     * Whether [candidate] is a version directory that [NODE_VERSION] replaces.
     *
     * A staging directory belongs to an installation in flight, so it stays. [VersionComparatorUtil] keeps
     * a directory with a name this code cannot read, instead of a removal of something unknown.
     */
    private fun isStaleRuntimeVersionDir(candidate: Path): Boolean {
      val name = candidate.fileName.toString()
      return !name.endsWith(INCOMPLETE_INSTALL_DIR_SUFFIX) && VersionComparatorUtil.compare(name, NODE_VERSION) != 0
    }

    /** Makes [path] executable on Unix. [path] can be on a remote environment. */
    private fun makeExecutable(path: Path, host: LspNodeHost) {
      if (host.isWindows) return

      try {
        val permissions = Files.getPosixFilePermissions(path).toMutableSet()
        permissions.addAll(setOf(
          PosixFilePermission.OWNER_EXECUTE,
          PosixFilePermission.GROUP_EXECUTE,
          PosixFilePermission.OTHERS_EXECUTE,
        ))
        Files.setPosixFilePermissions(path, permissions)
      }
      catch (e: Exception) {
        logger.warn("Failed to set the executable permission on $path", e)
      }
    }

    /**
     * Verifies the SHA-256 of [archivePath] against [expectedChecksum], which is lowercase hex, as
     * [sha256Hex] returns. It returns false on a mismatch, so the caller can fail the installation.
     */
    private fun verifyChecksum(archivePath: Path, fileName: String, expectedChecksum: String): Boolean {
      val actualChecksum = sha256Hex(archivePath)
      if (actualChecksum != expectedChecksum) {
        logger.warn("Checksum mismatch for $fileName: expected $expectedChecksum, got $actualChecksum")
        return false
      }
      return true
    }

    /**
     * The shell directories of [eel], see [shellDirectories]. On Windows this reads `SystemRoot` from
     * the environment of [eel].
     */
    private suspend fun shellDirectoriesOf(eel: EelApi): List<String> {
      val osFamily = eel.platform.osFamily
      val systemRoot = when (osFamily) {
        EelOsFamily.Posix -> null
        EelOsFamily.Windows -> {
          val environment = try {
            eel.exec.environmentVariables().eelIt().await()
          }
          catch (e: EelExecApi.EnvironmentVariablesException) {
            logger.warn("Failed to get the environment variables of ${eel.descriptor.name}", e)
            emptyMap()
          }
          // The environment of Windows ignores the case of a key.
          environment.entries.firstOrNull { it.key.equals("SystemRoot", ignoreCase = true) }?.value
        }
      }
      return shellDirectories(osFamily, systemRoot)
    }

    /**
     * Runs `<executable> --version` on [eel] to prove that the installation is complete, and that it runs
     * through the same entry point a server uses. This catches what a file existence check cannot: a
     * partial extraction, a binary for the wrong architecture, an executable that antivirus blocks.
     *
     * @return the version the executable reports, or null if it failed to run
     */
    @Suppress("checkedExceptions")
    private suspend fun runVersionCheck(eel: EelApi, executable: Path, runtimeDir: Path, shellDirectories: List<String>): String? {
      val env = nodeEnvironmentVariables(runtimeDir) + ("PATH" to managedPathValue(executable.parent, shellDirectories))
      val executablePath = executable.asEelPath()
      val commandDescription = "$executablePath --version"

      return withContext(Dispatchers.IO) {
        try {
          val startedAt = System.currentTimeMillis()
          val process = eel.exec.spawnProcess(executablePath, "--version").env(env).eelIt()
          val exitCode = withTimeoutOrNull(INSTALL_VALIDATION_TIMEOUT_MS.milliseconds) { process.exitCode.await() }
          if (exitCode == null) {
            process.kill()
            logger.warn("The runtime check timed out after ${INSTALL_VALIDATION_TIMEOUT_MS}ms: $commandDescription")
            return@withContext null
          }
          val reportedVersion = process.stdout.readWholeText().trim()
          if (exitCode != 0) {
            logger.warn("The runtime check failed with exit code $exitCode: $commandDescription\n${process.stderr.readWholeText().trim()}")
            return@withContext null
          }
          logger.info("The runtime check passed in ${System.currentTimeMillis() - startedAt}ms: $commandDescription -> $reportedVersion")
          reportedVersion
        }
        catch (e: CancellationException) {
          // A canceled check is not a failed check. Without this the installation would report a broken
          // runtime and start a new download.
          throw e
        }
        catch (e: Exception) {
          logger.warn("The runtime check failed to run: $commandDescription", e)
          null
        }
      }
    }

    /**
     * Extracts the local tar.gz [localArchive] into the remote [stagingDir] with the `tar` of the
     * target.
     *
     * [EelPathUtils.transferLocalContentToRemote] sends the archive to the target in one transfer, and
     * `tar` writes the entries there. Per-entry writes through NIO take one round trip each and stall
     * the install for minutes. `--strip-components=1` removes the wrapper directory, as
     * `removePrefixPath` does for [Decompressor].
     *
     * The archive goes into [stagingDir] and not into a target of
     * [EelSystemFolderUtils.createTransferTarget]. The staging directory is cleaned before each
     * install and removed after it, so the archive never outlives a failed install.
     *
     * @return false if the target has no `tar` or the extraction failed. The caller then extracts
     * through NIO.
     */
    private suspend fun extractTarOnTarget(eel: EelApi, localArchive: Path, stagingDir: Path): Boolean = withContext(Dispatchers.IO) {
      val tar = eel.exec.where("tar")
      if (tar == null) {
        logger.warn("No tar on ${eel.descriptor.name}, extracting ${localArchive.fileName} through NIO")
        return@withContext false
      }
      val remoteArchive = stagingDir.resolve(localArchive.fileName.toString())
      try {
        EelPathUtils.transferLocalContentToRemote(localArchive, EelPathUtils.TransferTarget.Explicit(remoteArchive))
        val args = listOf("-xzf", remoteArchive.asEelPath().toString(), "-C", stagingDir.asEelPath().toString(), "--strip-components=1")
        val process = eel.exec.spawnProcess(tar, *args.toTypedArray()).eelIt()
        val exitCode = process.exitCode.await()
        if (exitCode != 0) {
          logger.warn("$tar ${args.joinToString(" ")} failed with exit code $exitCode:\n${process.stderr.readWholeText().trim()}")
          return@withContext false
        }
        true
      }
      catch (e: CancellationException) {
        throw e
      }
      catch (e: Exception) {
        logger.warn("Failed to extract ${localArchive.fileName} with $tar on ${eel.descriptor.name}", e)
        false
      }
      finally {
        Files.deleteIfExists(remoteArchive)
      }
    }

    /**
     * The environment a process needs to use [runtimeDir] as its Node.js installation. The paths are
     * in the form of the environment of [runtimeDir].
     *
     * `~/.npmrc` is left alone on purpose. A corporate registry mirror, its token and its certificate
     * live there. npm ranks an environment variable above every `.npmrc` file, so each key here is a
     * pin the user configuration cannot move.
     */
    fun nodeEnvironmentVariables(runtimeDir: Path): Map<String, String> = mapOf(
      "NPM_CONFIG_CACHE" to runtimeDir.resolve("npm-cache").asEelPath().toString(),
      "NPM_CONFIG_MIN_RELEASE_AGE" to "0",
      // A server package installations as published. A stricter user policy only fails it.
      "NPM_CONFIG_ENGINE_STRICT" to "false",
      "NPM_CONFIG_STRICT_PEER_DEPS" to "false",
      // Trust the OS certificate store too, so npm works behind a corporate TLS proxy.
      "NODE_USE_SYSTEM_CA" to "1",
    )
  }

  /**
   * Serializes the download for one environment, so one open file per editor tab cannot start several
   * downloads of the same archive. Two environments install independently.
   */
  private val downloadLocks = ConcurrentHashMap<EelDescriptor, ReentrantLock>()

  /**
   * The runtimes this session found or installed, one per environment. The pin does not move while the
   * IDE runs, so a hit here keeps [getRuntime] free of I/O for every later call.
   *
   * A tree that something removes from outside therefore stays cached. The server then fails to start,
   * instead of a new download. The ACP manager accepts the same result for its package directory.
   */
  private val cachedRuntimes = ConcurrentHashMap<EelDescriptor, LspNodeRuntime>()

  /** The runtime of the local machine. See [getRuntime]. */
  fun getRuntime(): LspNodeRuntime? = getRuntime(LocalEelDescriptor)

  /**
   * The runtime for the environment of [descriptor], if it is known to be ready. This function never
   * downloads, so it is safe to call from
   * [com.intellij.platform.lsp.api.LspIntegrationProvider.fileOpened], which holds the read lock.
   *
   * For the local machine, this function looks at the disk. For a remote environment, it returns only
   * a runtime that [ensureRuntime] found or installed in this session. The lookup on a remote
   * environment needs a connection and the login shell environment of the target, which can take
   * seconds. So the first call after the IDE start returns null, and [ensureRuntime] finds the runtime
   * on the target without a new download.
   *
   * @return null when the runtime needs [ensureRuntime], or when Node.js has no distribution for this
   * environment
   */
  fun getRuntime(descriptor: EelDescriptor): LspNodeRuntime? {
    cachedRuntimes[descriptor]?.let { return it }
    if (descriptor !== LocalEelDescriptor) return null

    val local: LocalEelApi = localEel
    val host = LspNodeHost.of(local.platform) ?: return null
    val versionDir = runtimesDirIn(EelSystemFolderUtils.getSystemFolder(local)).resolve(NODE_VERSION)
    val shellDirectories = shellDirectories(local.platform.osFamily, EnvironmentUtil.getValue("SystemRoot"))
    return findRuntimeInVersionDir(versionDir, host, shellDirectories)?.also { cachedRuntimes[descriptor] = it }
  }

  /** The runtime of the local machine. See [ensureRuntime]. */
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun ensureRuntime(indicator: ProgressIndicator? = null): LspNodeRuntime? = ensureRuntime(LocalEelDescriptor, indicator)

  /**
   * The runtime for the environment of [descriptor], downloaded if it is not on that machine yet.
   *
   * @param indicator reports the download progress, and cancels it
   * @return null if the download failed, or if Node.js has no distribution for this environment
   */
  @RequiresBackgroundThread(generateAssertion = false /* IJPL-115548 */)
  fun ensureRuntime(descriptor: EelDescriptor, indicator: ProgressIndicator?): LspNodeRuntime? {
    getRuntime(descriptor)?.let { return it }

    val lock = downloadLocks.computeIfAbsent(descriptor) { ReentrantLock() }
    return lock.withLock {
      // Another thread may have finished the download while this one waited for the lock.
      cachedRuntimes[descriptor]?.let { return@withLock it }

      @Suppress("checkedExceptions")
      runBlockingMaybeCancellable { findOrInstallRuntime(descriptor, indicator) }
        ?.also { cachedRuntimes[descriptor] = it }
    }
  }

  /**
   * Finds the runtime on the machine of [descriptor], or installs it there. The caller holds the lock
   * of [descriptor].
   */
  private suspend fun findOrInstallRuntime(descriptor: EelDescriptor, indicator: ProgressIndicator?): LspNodeRuntime? {
    val eel = descriptor.toEelApi()
    val host = LspNodeHost.of(eel.platform) ?: run {
      logger.warn("Node.js has no distribution for ${eel.platform} of ${descriptor.name}")
      return null
    }
    val runtimesDir = runtimesDir(eel)
    val installDir = runtimesDir.resolve(NODE_VERSION)
    val shellDirectories = shellDirectoriesOf(eel)

    withContext(Dispatchers.IO) { findRuntimeInVersionDir(installDir, host, shellDirectories) }?.let { return it }
    if (!installRuntime(eel, host, installDir, shellDirectories, indicator)) return null

    return withContext(Dispatchers.IO) {
      // The pin just moved, which is the one moment the trees it replaces are known to be unused. This
      // runs inside the lock, so no other install can look at them.
      deleteOtherRuntimeVersions(runtimesDir)
      findRuntimeInVersionDir(installDir, host, shellDirectories)
    }
  }

  /**
   * Finds a runtime in one version directory.
   *
   * The version directory only ever appears complete. An installation is built in a sibling
   * `<version>.incomplete` directory, and renamed into place as the last step. See
   * [promoteStagedInstall]. The directory together with its executable is therefore the whole
   * completeness signal.
   */
  private fun findRuntimeInVersionDir(versionDir: Path, host: LspNodeHost, shellDirectories: List<String>): LspNodeRuntime? {
    if (!versionDir.exists()) {
      logger.debug { "Node.js runtime lookup: the version dir does not exist: $versionDir" }
      return null
    }

    val node = findNodeExecutable(versionDir, "node", host)
    val npx = findNodeExecutable(versionDir, "npx", host)
    if (node == null || npx == null || !node.isExecutable()) {
      logger.debug { "Node.js runtime lookup: an executable is missing in $versionDir (node=$node, npx=$npx)" }
      return null
    }
    logger.debug { "Node.js runtime lookup: found a valid install, node=$node" }
    return LspNodeRuntime(NODE_VERSION, versionDir, node, npx, findNodeExecutable(versionDir, "npm", host), shellDirectories)
  }

  /**
   * Downloads the archive for [host], verifies it, extracts it, checks it, and publishes it at
   * [installDir] on the machine of [eel].
   *
   * The download and the checksum always happen on the local machine. For a local [eel], the archive
   * goes into the staging directory and [Decompressor] extracts it. For a remote [eel], the archive
   * goes into a local temporary directory. [extractTarOnTarget] then sends it to the target and
   * extracts it there. A target without `tar`, and a Windows target, get the entries through NIO.
   *
   * @return true if [installDir] now holds a complete runtime
   */
  @Suppress("DialogTitleCapitalization")
  private suspend fun installRuntime(
    eel: EelApi,
    host: LspNodeHost,
    installDir: Path,
    shellDirectories: List<String>,
    indicator: ProgressIndicator?,
  ): Boolean = withContext(Dispatchers.IO) {
    val artifact = PLATFORM_TO_NODE_ARTIFACT.getValue(host)
    val fileName = checkNotNull(archiveFileName(host))
    val distPrefix = checkNotNull(distributionPrefix(host))
    val downloadBase = RegistryManager.getInstance().stringValue(NODE_DOWNLOAD_BASE_KEY).orEmpty().trimEnd('/')
    val url = "$downloadBase/v$NODE_VERSION/$fileName"
    val remoteTarget = eel !is LocalEelApi

    // The installation is built in a sibling staging dir, and renamed onto installDir only after it is
    // complete and checked, so a concurrent lookup never sees a torn tree.
    val stagingDir = stagingDirFor(installDir)
    // A remote target sees every NIO write as one round trip. The archive therefore stays on the local
    // machine, so the download, the checksum and a fallback extraction read it locally.
    val localArchiveDir = if (remoteTarget) Files.createTempDirectory("lsp-node-") else null
    try {
      logger.info("Installing Node.js v$NODE_VERSION for $host from $url into $installDir")
      indicator?.isIndeterminate = false
      indicator?.text = LspBundle.message("lsp.runtime.node.progress.downloading", NODE_VERSION)

      if (!cleanRuntimeDir(stagingDir)) return@withContext false

      val archivePath = (localArchiveDir ?: stagingDir).resolve(fileName)
      HttpRequests.request(url)
        .userAgent("JetBrains-LSP-Node-Runtime/1.0")
        .saveToFile(archivePath, indicator)

      checkCanceled()
      indicator?.isIndeterminate = true
      indicator?.text = LspBundle.message("lsp.runtime.node.progress.verifying")
      if (!verifyChecksum(archivePath, fileName, artifact.sha256)) return@withContext false

      checkCanceled()
      indicator?.text = LspBundle.message("lsp.runtime.node.progress.extracting")
      // Strip the `node-v<ver>-<os>-<arch>/` wrapper per entry during extraction, so the distribution
      // lands directly in the staging dir. This needs no move after the extraction, which is fragile
      // on Windows while antivirus holds a handle, and no search for the wrapper at lookup time. A
      // relative symlink inside the archive, for example `bin/npm` -> `../lib/node_modules/...`,
      // moves with it and stays valid.
      if (host.isWindows) {
        Decompressor.Zip(archivePath).removePrefixPath(distPrefix).extract(stagingDir)
      }
      else if (!remoteTarget || !extractTarOnTarget(eel, archivePath, stagingDir)) {
        if (remoteTarget && !cleanRuntimeDir(stagingDir)) return@withContext false
        Decompressor.Tar(archivePath).removePrefixPath(distPrefix).extract(stagingDir)
      }

      Files.deleteIfExists(archivePath)
      Files.createDirectories(stagingDir.resolve("npm-cache"))

      val nodeBin = findNodeExecutable(stagingDir, "node", host)
      val npxBin = findNodeExecutable(stagingDir, "npx", host)
      if (nodeBin == null || npxBin == null) {
        logger.warn("No Node.js executable after the extraction, prefix '$distPrefix' stripped: node=$nodeBin, npx=$npxBin in $stagingDir")
        return@withContext false
      }
      makeExecutable(nodeBin, host)
      makeExecutable(npxBin, host)
      findNodeExecutable(stagingDir, "npm", host)?.let { makeExecutable(it, host) }

      if (runVersionCheck(eel, npxBin, stagingDir, shellDirectories) == null) return@withContext false
      if (!promoteStagedInstall(stagingDir, installDir)) return@withContext false

      logger.info("Installed Node.js v$NODE_VERSION to $installDir")
      true
    }
    catch (e: CancellationException) {
      // The user pressed Stop on the progress bar, or a caller's coroutine was canceled.
      // `ProcessCanceledException` is a `CancellationException`, so one catch covers both, and
      // cancellation must never become a logged failure. The `finally` below removes the partial tree.
      throw e
    }
    catch (e: Exception) {
      logger.warn("Failed to download Node.js v$NODE_VERSION", e)
      false
    }
    finally {
      // The rename takes the staging dir away on success. On a failure this removes the partial tree,
      // instead of a wait for the next install to clean it.
      deleteStagingQuietly(stagingDir)
      localArchiveDir?.let { deleteStagingQuietly(it) }
    }
  }

  private data class NodeArtifact(val platformSuffix: String, val sha256: String)
}

/**
 * One installed Node.js runtime.
 *
 * The paths are NIO paths of the environment that holds the runtime. For a project on WSL, they are
 * `\\wsl.localhost\...` paths. [environmentVariables] and [applyTo] give the values in the form of that
 * environment.
 *
 * @property version the Node.js version, which is always [LspNodeRuntimeManager.NODE_VERSION]
 * @property runtimeDir the root of the installation, next to its `npm-cache/`
 * @property node the `node` executable
 * @property npx the `npx` executable, which a server descriptor launches
 * @property npm the `npm` executable, absent in a distribution that ships without it
 * @property shellDirectories the directories of the operating system shell of the environment, see [managedPathValue]
 */
@ApiStatus.Experimental
class LspNodeRuntime(
  val version: String,
  val runtimeDir: Path,
  val node: Path,
  val npx: Path,
  val npm: Path?,
  val shellDirectories: List<String>,
) {
  /** The directory that holds [node], [npx] and [npm]. */
  val binDir: Path get() = node.parent

  /** @see LspNodeRuntimeManager.nodeEnvironmentVariables */
  fun environmentVariables(): Map<String, String> = LspNodeRuntimeManager.nodeEnvironmentVariables(runtimeDir)

  /** The `PATH` of a process that uses this runtime. See [managedPathValue]. */
  fun pathValue(): String = managedPathValue(binDir, shellDirectories)

  /**
   * Applies this runtime to [commandLine]: the npm configuration, and [pathValue] as `PATH`.
   *
   * For a remote project, [com.intellij.platform.lsp.api.LspClientDescriptor.startServerProcess]
   * starts [commandLine] through Eel, and these values are in the form that the target expects.
   */
  fun applyTo(commandLine: GeneralCommandLine): GeneralCommandLine {
    for ((key, value) in environmentVariables()) {
      commandLine.withEnvironment(key, value)
    }
    return commandLine.withEnvironment("PATH", pathValue())
  }
}

/**
 * A host Node.js publishes a distribution for.
 */
internal enum class LspNodeHost(val isWindows: Boolean) {
  MACOS_ARM64(false),
  MACOS_X86_64(false),
  LINUX_ARM64(false),
  LINUX_X86_64(false),
  WINDOWS_X86_64(true),
  WINDOWS_ARM64(true),
  ;

  companion object {
    /**
     * The host for [platform], or null when Node.js publishes no distribution for it.
     */
    @VisibleForTesting
    internal fun of(platform: EelPlatform): LspNodeHost? {
      val isArm64 = when (platform.arch) {
        EelPlatform.Arch.ARM_64 -> true
        EelPlatform.Arch.X86_64 -> false
        EelPlatform.Arch.ARM_32, EelPlatform.Arch.X86, EelPlatform.Arch.Unknown -> return null
      }
      return when (platform) {
        is EelPlatform.Darwin -> if (isArm64) MACOS_ARM64 else MACOS_X86_64
        is EelPlatform.Linux -> if (isArm64) LINUX_ARM64 else LINUX_X86_64
        is EelPlatform.Windows -> if (isArm64) WINDOWS_ARM64 else WINDOWS_X86_64
        is EelPlatform.FreeBSD, is EelPlatform.OHOS -> null
      }
    }
  }
}
