package com.intellij.ide.starter.ide.installer

import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.isScramblingEnabled
import com.intellij.ide.starter.config.useDockerContainer
import com.intellij.ide.starter.ide.IDEStartConfig
import com.intellij.ide.starter.ide.IdeInstaller
import com.intellij.ide.starter.ide.InstalledIde
import com.intellij.ide.starter.ide.JBRResolver
import com.intellij.ide.starter.ide.LinuxIdeDistribution
import com.intellij.ide.starter.models.IdeInfo
import com.intellij.ide.starter.models.VMOptions
import com.intellij.ide.starter.models.VMOptionsDiff
import com.intellij.ide.starter.path.GlobalPaths
import com.intellij.ide.starter.process.findAndKillProcessesBySubPathInArguments
import com.intellij.ide.starter.runner.AdditionalModulesForDevBuildServer
import com.intellij.ide.starter.runner.DevBuildServerRunner
import com.intellij.ide.starter.runner.FINGERPRINT_DEBUG_FILE_NAME
import com.intellij.ide.starter.runner.FINGERPRINT_DEBUG_PROPERTY
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.findOrCreateFile
import com.intellij.platform.runtime.repository.RuntimeModuleId
import com.intellij.platform.runtime.repository.RuntimeModuleRepository
import com.intellij.tools.ide.util.common.logOutput
import com.intellij.util.JavaModuleOptions
import com.intellij.util.PlatformUtils
import com.intellij.util.io.createParentDirectories
import com.intellij.util.system.OS
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.appendLines
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.pathString

/**
 * Calls [delete] for each directory of [directories], and removes from [directories] each directory that [delete] removed.
 *
 * An [IOException] of [delete] keeps the directory in [directories]. The other directories still get [delete], and then
 * the function throws the first error with the next ones suppressed.
 */
internal inline fun deleteEachOrThrowFirstError(directories: MutableSet<Path>, delete: (Path) -> Unit) {
  var firstError: IOException? = null
  for (directory in directories.toList()) {
    try {
      delete(directory)
      directories.remove(directory)
    }
    catch (e: IOException) {
      logOutput("Failed to delete the directory $directory: $e")
      val error = firstError
      if (error == null) firstError = e else error.addSuppressed(e)
    }
  }
  firstError?.let { throw it }
}

class IdeFromCodeInstaller(private val useInstallationCache: Boolean = true) : IdeInstaller {
  private val projectRoot by lazy { Path.of(PathManager.getHomePath(false)) }

  // community is a subdirectory only in an Ultimate checkout; in a standalone community checkout the project
  // root already is the community root. Mirrors IdeaProjectLoaderUtil.guessCommunityHome.
  private val communityRoot by lazy {
    projectRoot.resolve("community").takeIf { Files.isDirectory(it) } ?: projectRoot
  }

  private data class InstallationCacheKey(
    val ideInfo: IdeInfo,
    val useDockerContainer: Boolean,
  )

  private fun getClassPath(ideInfo: IdeInfo, installationDirectory: Path): List<String> {
    val coreClassPathFile = installationDirectory.resolve("core-classpath.txt")

    return if (ideInfo.platformPrefix == PlatformUtils.JETBRAINS_CLIENT_PREFIX) {
      val moduleRepository = RuntimeModuleRepository.create(installationDirectory.resolve("modules").resolve("module-descriptors.jar"))
      moduleRepository.computeModuleClasspath(RuntimeModuleId.legacyJpsModule("intellij.platform.runtime.loader")).map { it.pathString }
    }
    else {
      // entries are relative to the IDE home dir, unless they point outside of it
      Files.readAllLines(coreClassPathFile).map { line ->
        val path = Path.of(line)
        (if (path.isAbsolute) path else installationDirectory.resolve(path)).pathString
      }
    }
  }

  private fun getTestVmOptions(runDir: Path): List<String> {
    return listOf(
      "-Didea.use.dev.build.server=true",
      "-Didea.ui.icons.svg.disk.cache=false",
      "-Didea.is.internal=false",
      "-Ddev.build.dir=${runDir.last()}",
      "-Didea.dev.project.root=${projectRoot}",
      // the following options are required because `PathManager#getHomePath` cannot detect the dev build installation root
      // (due to a misplaced product info file -- but correct placing breaks about all Rider tests)
      "-D${PathManager.PROPERTY_HOME_PATH}=${runDir}",
      "-D${PathManager.PROPERTIES_FILE}=${runDir}/bin/${PathManager.PROPERTIES_FILE_NAME}",
    )
  }

  private fun getEntryPoint(ideInfo: IdeInfo): String =
    if (ideInfo.platformPrefix == PlatformUtils.JETBRAINS_CLIENT_PREFIX) "com.intellij.platform.runtime.loader.IntellijLoader"
    else "com.intellij.idea.Main"

  /**
   * Resolve all the things necessary to run tests on a locally built IDE instance.
   */
  private fun resolveLocallyBuiltIDE(ideInfo: IdeInfo, installationDirectory: Path): InstalledIde {
    val runTimeVersion = JBRResolver.getRuntimeBuildVersion()
    logOutput("Found following JBR version: $runTimeVersion ")
    val javaHome = JBRResolver.downloadAndUnpackJbrFromSourcesIfNeeded(runTimeVersion)

    require(Files.isDirectory(javaHome)) { "Failed to resolve Java Home at: $javaHome" }

    val javaBin = javaHome.resolve("bin/java${if (SystemInfoRt.isWindows) ".exe" else ""}")
    require(Files.isRegularFile(javaBin)) { "Failed to resolve Java executable at: $javaBin" }

    printWarning(ideInfo)

    val defaultVmOptions = DevBuildServerRunner.instance.readVmOptions(installationDirectory) + getTestVmOptions(installationDirectory)

    @Suppress("IO_FILE_USAGE")
    val classpathArg = getClassPath(ideInfo, installationDirectory).joinToString(File.pathSeparator)

    return object : InstalledIde {
      override val vmOptions: VMOptions = VMOptions(ide = this, data = defaultVmOptions, env = emptyMap())

      override val build: String
        get() = Files.readString(communityRoot.resolve("build.txt")).trim()

      override val os = OS.CURRENT
      override val productCode: String = ideInfo.productCode
      override val isFromSources = true
      override val installationPath: Path = installationDirectory

      override suspend fun resolveAndDownloadTheSameJDK(): Path = javaHome

      override fun toString(): String = "LocalIDE($ideInfo)"

      override fun startConfig(vmOptions: VMOptions, logsDir: Path): IDEStartConfig {
        val seed = System.currentTimeMillis()

        val argsFile = GlobalPaths.instance.testHomePath.resolve("tmp").resolve("perf-vmOps-$seed-").also {
          it.createParentDirectories().findOrCreateFile()
        }
        val finalVMOptions = if (ConfigurationStorage.useDockerContainer()) {
          // Replace $IDE_HOME macro with actual path - the build system already produces
          // Linux native libraries when useDockerContainer() is true
          vmOptions.copy(data = vmOptions.data()
            .map { value -> value.replace("\$IDE_HOME", installationDirectory.toString()) })
        }
        else {
          vmOptions
        }
        finalVMOptions.writeJavaArgsFile(argsFile)

        val openedPackagesRoot = GlobalPaths.instance.checkoutDir
          .let { it.resolve("community").takeIf { c -> Files.isDirectory(c) } ?: it }
        val openedPackages = openedPackagesRoot
          .resolve("platform/platform-impl/resources/META-INF/OpenedPackages.txt")
          .let { JavaModuleOptions.readOptions(it, if (ConfigurationStorage.useDockerContainer()) OS.Linux else OS.CURRENT) }

        val otherArgs = buildList {
          addAll(openedPackages)
          add("-classpath")
          add(classpathArg)
          add(getEntryPoint(ideInfo))
        }.filter { it.isNotBlank() }
        argsFile.appendLines(otherArgs)

        logOutput("IDE run with: $finalVMOptions")

        return object : IDEStartConfig, Closeable {
          override fun close() {
            Files.deleteIfExists(argsFile)
          }

          override val workDir = projectRoot

          val commandArgs = mutableListOf(
            javaBin.toString(),
            "@$argsFile"
          )

          val xvfbRunLog = LinuxIdeDistribution.createXvfbRunLog(logsDir)

          override val commandLine: List<String> = when {
            SystemInfoRt.isLinux || ConfigurationStorage.useDockerContainer() -> LinuxIdeDistribution.linuxCommandLine(xvfbRunLog, vmOptions = finalVMOptions) + commandArgs
            else -> commandArgs
          }

          override fun vmOptionsDiff(): VMOptionsDiff? = null
        }
      }
    }
  }

  private fun printWarning(ideInfo: IdeInfo) {
    val red = "\u001b[31m"
    val reset = "\u001b[0m"

    logOutput("\n\n\n\n\n")
    logOutput("======================================================================")
    logOutput("****                                                              ****")
    logOutput("****   $red   WARNING         WARNING         WARNING      $reset           ****")
    logOutput("****                                                              ****")
    logOutput("****      Running IDE ${ideInfo.productCode} built from local sources (Dev Server)    ****")
    logOutput("****                                                              ****")
    logOutput("****      Please note,                                            ****")
    logOutput("****         this is NOT A PRODUCTION ENVIRONMENT                 ****")
    logOutput("****         (where you run tests from a real installer),         ****")
    logOutput("****         instead, in this DEV mode we just run your           ****")
    logOutput("****         IntelliJ-based IDE from your locally built           ****")
    logOutput("****         sources (jar files under 'out/dev-run' dir)          ****")
    logOutput("****                                                              ****")
    logOutput("****      In short:                                               ****")
    logOutput("****       - call 'make' in IDE to prepare classes                ****")
    logOutput("****       - it may not work, because of different classloading   ****")
    logOutput("****                                                              ****")
    logOutput("****      You can use it to test your local changes faster        ****")
    logOutput("****                                                              ****")
    logOutput("****      In order to use Installer in test                       ****")
    logOutput("****      Please, use annotation                                  ****")
    logOutput("****      @ExtendWith(UseInstaller::class)                   ****")
    logOutput("****                                                              ****")
    logOutput("****      Running IDE ${ideInfo.productCode} built from local sources (Dev Server)    ****")
    logOutput("****                                                              ****")
    logOutput("****    $red  WARNING         WARNING         WARNING     $reset            ****")
    logOutput("****                                                              ****")
    logOutput("======================================================================")
    logOutput("\n\n\n\n\n")
  }

  companion object {
    private val cachedInstallationDirectories = mutableMapOf<InstallationCacheKey, Path>()

    /** The directories that left [cachedInstallationDirectories] and that a delete has not removed fully yet. */
    private val pendingDeletes = mutableSetOf<Path>()

    /**
     * Deletes the cached installation directories that match [filter], when the runner owns them.
     *
     * It saves the disk space of a CI agent. On CI, `DevBuildServerListener` deletes all of them at the end of each test
     * plan, because a new test process builds each IDE again.
     *
     * Each call also tries again each directory whose delete failed before, whatever [filter] says. When a delete fails,
     * the call tries the other directories and then throws the first error, so a retry of the caller can repeat it.
     */
    @OptIn(ExperimentalPathApi::class)
    suspend fun cleanUpCachedInstallationDirectories(filter: (IdeInfo) -> Boolean = { true }) {
      if (!DevBuildServerRunner.instance.ownsInstallationDirectory) {
        // The cached directory is a build artifact this test only borrowed - see `DevBuildServerRunner.ownsInstallationDirectory`.
        logOutput("Keeping ${cachedInstallationDirectories.size} installation directories: they are not this test run's to delete")
        return
      }
      // `install` takes an existing directory as a complete installation, and a failed delete leaves a partial one.
      val matchingEntries = cachedInstallationDirectories.filter { filter(it.key.ideInfo) }
      cachedInstallationDirectories.keys.removeAll(matchingEntries.keys)
      pendingDeletes.addAll(matchingEntries.values)

      deleteEachOrThrowFirstError(pendingDeletes) { directory ->
        logOutput("Cleaning up cached installation directory: $directory")
        // A child process of the IDE can outlive it and lock files of the directory, as the .NET backend of CLion does on Windows.
        findAndKillProcessesBySubPathInArguments(directory.name)
        directory.deleteRecursively()
      }
    }

    /**
     * Deletes all cached installation directories, as [cleanUpCachedInstallationDirectories] does, and blocks the caller.
     *
     * Use it from code outside coroutines, such as a JUnit listener at the end of the test plan.
     */
    fun cleanUpAllCachedInstallationDirectoriesBlocking() {
      @Suppress("SSBasedInspection")
      runBlocking { cleanUpCachedInstallationDirectories() }
    }
  }

  override fun install(ideInfo: IdeInfo): Pair<String, InstalledIde> {
    if (DevBuildServerRunner.instance.isDevBuildSupported().not()) {
      error("Dev build is not supported. Add dependency on intellij.tools.ide.starter.build.server module.")
    }

    val ideWithProvidedAdditionalModules = AdditionalModulesForDevBuildServer.withRequestedModules(ideInfo)
    val installationCacheKey = InstallationCacheKey(ideWithProvidedAdditionalModules, ConfigurationStorage.useDockerContainer())

    val existingInstallationPath = cachedInstallationDirectories[installationCacheKey]
    val hasCachedInstallation =
      useInstallationCache && existingInstallationPath != null && existingInstallationPath.exists() && !ConfigurationStorage.isScramblingEnabled()
    val isFingerprintDebugRequested = System.getProperty(FINGERPRINT_DEBUG_PROPERTY).toBoolean()
    val canReuseCachedInstallation =
      hasCachedInstallation &&
      (!isFingerprintDebugRequested || existingInstallationPath.resolve(FINGERPRINT_DEBUG_FILE_NAME).exists())

    val installationDirectory =
      if (canReuseCachedInstallation) {
        logOutput("Using cached installation directory: $existingInstallationPath for $ideWithProvidedAdditionalModules")
        existingInstallationPath
      }
      else {
        if (hasCachedInstallation) {
          logOutput(
            "Cached installation directory $existingInstallationPath doesn't contain ${FINGERPRINT_DEBUG_FILE_NAME}. Rebuilding $ideWithProvidedAdditionalModules."
          )
        }
        logOutput("startDevBuild IDE: $ideWithProvidedAdditionalModules")
        DevBuildServerRunner.instance.startDevBuild(ideWithProvidedAdditionalModules).also {
          cachedInstallationDirectories[installationCacheKey] = it
        }
      }
    val suffix = if (ConfigurationStorage.useDockerContainer()) "-DOCKER" else ""
    return "LOCAL${suffix}" to resolveLocallyBuiltIDE(ideInfo = ideWithProvidedAdditionalModules, installationDirectory)
  }
}
