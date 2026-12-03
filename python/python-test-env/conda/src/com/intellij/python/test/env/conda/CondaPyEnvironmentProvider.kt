// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.conda

import com.intellij.execution.processTools.getResultStdout
import com.intellij.python.sdk.backend.addTestInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.openapi.project.Project
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.thisLogger
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.execGetStdout
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.test.env.core.CacheKey
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.python.test.env.core.PyEnvironmentProvider
import com.intellij.python.test.env.core.PyEnvironmentSpec
import com.intellij.python.test.env.core.defaultPyEnvDownloadCache
import com.intellij.python.test.env.core.executeProcess
import com.intellij.python.test.env.core.markExecutable
import com.intellij.python.test.env.core.useExtractionWithRetries
import com.intellij.util.io.awaitExit
import com.intellij.util.system.CpuArch
import com.intellij.util.system.OS
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.Result
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.conda.execution.CondaExecutor
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.pathString

/**
 * Specification for Conda Python environment with mandatory version pinning.
 *
 * @property condaVersion Specific Miniconda version (e.g., "py312_26.7.1-1")
 */
@ApiStatus.Internal
class CondaPyEnvironmentSpec(
  val condaVersion: String,
) : PyEnvironmentSpec<CondaPyEnvironmentSpec>() {

  override fun toCacheKey(): CacheKey {
    return buildCacheKey("conda", "conda:$condaVersion")
  }
}

/**
 * DSL entry point for creating Conda environment specifications.
 *
 * Version must be specified explicitly - no default or "latest" option.
 *
 * Example:
 * ```kotlin
 * val env = condaEnvironment("py312_26.7.1-1") {
 *   pythonVersion = "3.11"
 *   libraries {
 *     +"numpy==2.0.2"
 *   }
 * }
 * ```
 */
@ApiStatus.Internal
fun condaEnvironment(condaVersion: String, block: CondaPyEnvironmentSpec.() -> Unit): CondaPyEnvironmentSpec {
  val spec = CondaPyEnvironmentSpec(condaVersion)
  spec.block()
  return spec
}

/**
 * Environment provider for Conda-managed Python environments.
 *
 * This provider:
 * 1. Downloads Miniconda for the current OS and architecture
 * 2. Installs Miniconda to workingDir/conda/<version>/
 * 3. Creates a new Conda environment with the requested Python version
 * 4. Installs required libraries using conda/pip
 * 5. Returns a PyEnvironment abstraction for further operations
 *
 */
@ApiStatus.Internal
class CondaPyEnvironmentProvider : PyEnvironmentProvider<CondaPyEnvironmentSpec>("conda", CondaPyEnvironmentSpec::class.java) {

  private companion object {
    const val MINICONDA_BASE_URL = "https://cache-redirector.jetbrains.com/repo.anaconda.com/miniconda"

    /** The architecture names that the Miniconda installer file names use. */
    const val ARCH_ARM64 = "arm64"
    const val ARCH_X86_64 = "x86_64"

    /** The maximum number of attempts to create an environment. Each failed attempt installs conda again. */
    const val MAX_ATTEMPTS = 5
  }

  @OptIn(PyInternalExecApi::class)
  override suspend fun setupEnvironment(context: Context, spec: CondaPyEnvironmentSpec): PyEnvironment {
    val logger = thisLogger()
    val targetPath = nextEnvPath(context.workingDir)

    logger.info("Setting up Conda environment at: $targetPath")
    logger.info("Conda version: ${spec.condaVersion}")
    logger.info("Python version: ${spec.pythonVersion}")

    val condaDir = getCondaDir(spec.condaVersion)
    val condaExecutable = getCondaExecutablePath(condaDir)
    logger.info("Conda executable: $condaExecutable")

    // Sometimes the conda installation is broken. Then `conda create` fails, and useExtractionWithRetries installs
    // conda again and tries again.
    //
    // useExtractionWithRetries also runs the block with the lock of the conda installation. conda keeps one package
    // cache in its installation directory, and that cache is not safe for a concurrent writer. Two `conda create`
    // runs download the same package into the same `<package>.conda.partial` file and then rename it. The loser
    // stops with "No such file or directory". The lock gives one process at a time the right to write to this conda
    // installation. See PY-91298.
    val env = useExtractionWithRetries(
      target = condaDir,
      logger = logger,
      maxAttempts = MAX_ATTEMPTS,
      unpack = { installConda(spec.condaVersion, it) },
    ) {
      // conda 25+ refuses to create envs from the default Anaconda channels until their ToS is
      // accepted. The `conda tos` plugin doesn't exist on older conda releases, so we run the
      // accept commands best-effort and ignore non-zero exit codes.
      acceptAnacondaToSBestEffort(logger, condaExecutable)

      val fullPythonVersion = spec.pythonVersion.toString()

      logger.info("Creating Conda environment")
      val binaryToExec = BinOnEel(condaExecutable)
      CondaExecutor.createUnnamedEnv(binaryToExec, targetPath.pathString, fullPythonVersion).getOr { return@useExtractionWithRetries it }
      logger.info("Conda environment created")

      val pythonPath = findPythonInCondaEnv(targetPath)
      logger.info("Conda Python path: $pythonPath")

      if (spec.libraries.isNotEmpty()) {
        logger.info("Installing libraries: ${spec.libraries.joinToString(", ")}")
        installLibraries(targetPath, condaExecutable, spec.libraries)
        logger.info("Libraries installed successfully")
      }

      logger.info("Conda environment setup completed at: $targetPath")
      Result.success(CondaPyEnvironment(pythonPath, targetPath, condaExecutable))
    }
    return env.orThrow { AssertionError("Failed to set up the Conda environment after $MAX_ATTEMPTS attempts: ${it.message}") }
  }

  /**
   * The Miniconda installation directory in the cache directory.
   * The directory name includes the installer name, because each OS and architecture has a different installer.
   */
  private fun getCondaDir(condaVersion: String): Path {
    val installerBaseName = getMinicondaInstallerName(condaVersion).substringBeforeLast('.')
    return defaultPyEnvDownloadCache.cacheDirectory().resolve("conda").resolve(installerBaseName)
  }

  /**
   * Downloads the Miniconda installer and installs Miniconda to [condaDir].
   */
  private suspend fun installConda(condaVersion: String, condaDir: Path) {
    val logger = thisLogger()
    val installerName = getMinicondaInstallerName(condaVersion)
    val downloadUrl = "$MINICONDA_BASE_URL/$installerName"
    logger.info("Downloading Miniconda installer: $installerName")
    val cachedInstaller = defaultPyEnvDownloadCache.getOrDownload(downloadUrl, installerName)
    logger.info("Miniconda installer downloaded: $cachedInstaller")

    logger.info("Installing Miniconda to: $condaDir")
    installMiniconda(logger, cachedInstaller, condaDir)
    logger.info("Miniconda installation completed")

    val condaExecutable = getCondaExecutablePath(condaDir)
    if (!condaExecutable.exists()) {
      error("Conda executable not found after installation: $condaExecutable")
    }
    logger.info("Conda setup completed")
  }

  /**
   * Get the platform-specific Miniconda installer name.
   */
  private fun getMinicondaInstallerName(version: String): String {
    // The conda env tests support arm64 and x86_64 only. Miniconda has no modern 32-bit build.
    val arch = when (CpuArch.CURRENT) {
      CpuArch.ARM64 -> ARCH_ARM64
      CpuArch.X86_64 -> ARCH_X86_64
      CpuArch.X86, CpuArch.ARM32, CpuArch.OTHER, CpuArch.UNKNOWN ->
        throw UnsupportedOperationException("Unsupported CPU architecture: ${CpuArch.CURRENT}")
    }

    return when (OS.CURRENT) {
      OS.Windows -> "Miniconda3-$version-Windows-$arch.exe"
      OS.macOS -> {
        // Anaconda stopped the MacOSX-x86_64 builds after py313_25.7.0-2.
        // A modern pin has no macOS installer for an Intel Mac, so the download would fail with HTTP 404.
        if (arch != ARCH_ARM64) {
          throw UnsupportedOperationException(
            "Miniconda $version has no MacOSX-$arch installer. " +
            "Anaconda publishes a macOS build for arm64 only, since py313_25.7.0-2. " +
            "Run the conda env tests on an arm64 Mac, on Linux, or on Windows. " +
            "PredefinedPyEnvironments in the intellij.python.testFramework.common module holds the pinned versions."
          )
        }
        "Miniconda3-$version-MacOSX-$arch.sh"
      }
      OS.Linux -> {
        // Linux uses aarch64 instead of arm64
        val linuxArch = if (CpuArch.isArm64()) "aarch64" else arch
        "Miniconda3-$version-Linux-$linuxArch.sh"
      }
      OS.FreeBSD, OS.OHOS, OS.Other -> throw UnsupportedOperationException("Unsupported OS: ${OS.CURRENT}")
    }
  }

  /**
   * Install Miniconda from the downloaded installer.
   */
  private suspend fun installMiniconda(logger: Logger, installerPath: Path, targetDir: Path) = withContext(Dispatchers.IO) {
    val command = if (OS.CURRENT == OS.Windows) {
      // Windows: Run .exe installer in silent mode
      listOf(
        installerPath.pathString,
        "/S",  // Silent install
        "/D=${targetDir.pathString}"  // Install directory
      )
    }
    else {
      markExecutable(logger, installerPath)
      listOf(
        "sh",
        installerPath.pathString,
        "-b",  // Batch mode (no prompts)
        "-p", targetDir.pathString  // Install prefix
      )
    }

    executeProcess(command, thisLogger(), "miniconda installer")
  }

  /**
   * Get the path to conda executable based on installation directory.
   */
  private fun getCondaExecutablePath(condaDir: Path): Path {
    return if (OS.CURRENT == OS.Windows) {
      condaDir.resolve("Scripts").resolve("conda.exe")
    }
    else {
      condaDir.resolve("bin").resolve("conda")
    }
  }

  /**
   * Find Python executable in a Conda environment directory.
   */
  private fun findPythonInCondaEnv(envPath: Path): Path {
    val pythonPath = if (OS.CURRENT == OS.Windows) {
      envPath.resolve("python.exe")
    }
    else {
      envPath.resolve("bin/python")
    }

    return if (pythonPath.exists()) pythonPath else error("Failed to find Python executable in created Conda environment")
  }

  private suspend fun installLibraries(envPath: Path, condaExecutable: Path, libraries: List<String>) {
    val logger = thisLogger()

    if (libraries.isEmpty()) {
      logger.info("No libraries to install")
      return
    }

    val args = mutableListOf("install", "-p", envPath.pathString, "-y")
    args.addAll(libraries)

    val command = listOf(condaExecutable.pathString) + args
    executeProcess(command, logger, "conda")
  }

  /**
   * conda 25 introduced a Terms-of-Service gate on the default Anaconda channels.
   * `conda create -p ... python=...` fails with `CondaToSNonInteractiveError` until you accept
   * the ToS of every default channel.
   * Windows adds `pkgs/msys2` to that set, so the list must hold it too.
   *
   * The `conda tos accept` subcommand is provided by the conda-tos plugin shipped with conda 25;
   * earlier conda releases do not have it. We run the accept commands best-effort: a non-zero
   * exit is logged and ignored so that older conda versions (where the plugin is absent or
   * unnecessary) keep working. The same applies to a channel that the current platform does not
   * use.
   */
  private suspend fun acceptAnacondaToSBestEffort(logger: Logger, condaExecutable: Path) {
    val channels = listOf(
      "https://repo.anaconda.com/pkgs/main",
      "https://repo.anaconda.com/pkgs/r",
      "https://repo.anaconda.com/pkgs/msys2",
    )
    val execService = ExecService()
    for (channel in channels) {
      when (val result = execService.execGetStdout(condaExecutable, Args("tos", "accept", "--override-channels", "--channel", channel))) {
        is Result.Success ->
          logger.info("conda tos accept for $channel succeeded: ${result.result.trim()}")
        is Result.Failure ->
          logger.info("conda tos accept for $channel failed (likely conda < 25 without the tos plugin): ${result.error.message}")
      }
    }
  }
}

/**
 * Conda Python environment implementation
 */
@ApiStatus.Internal
class CondaPyEnvironment(
  override val pythonPath: PythonBinary,
  override val envPath: Path,
  val condaExecutable: Path,
) : PyEnvironment {
  override fun close() {
    runBlocking(Dispatchers.IO) {
      val args = arrayOf(condaExecutable.toString(), "remove", "-p", envPath.pathString, "--all", "-y")
      val exec = Runtime.getRuntime().exec(args)
      launch {
        try {
          exec.awaitExit()
        }
        catch (e: CancellationException) {
          exec.destroyForcibly()
          throw e
        }
      }
      exec.getResultStdout().getOrElse {
        thisLogger().warn(it)
      }
    }
  }

  /** The conda interpreter of this environment for [pyProject]. It is not registered yet: set it on [pyProject]. */
  override suspend fun prepareSdk(pyProject: PyProject): PythonInterpreter =
    condaEnv().createSdkFromThisEnv(ModuleOrProject.ModuleAndProject(pyProject), null, pyProject.baseDir).getOrThrow()

  /** The conda interpreter of this environment in [project], for a test without a `PyProject`. The env dir owns it. */
  override suspend fun prepareInterpreter(project: Project): PythonInterpreter =
    PythonInterpreterRegistry.getInstance(project)
      .addTestInterpreter(condaEnv().createSdkFromThisEnv(ModuleOrProject.ProjectOnly(project), null, envPath).getOrThrow())

  private suspend fun condaEnv(): PyCondaEnv {
    return PyCondaEnv(
      envIdentity = PyCondaEnvIdentity.UnnamedEnv(envPath, isBase = true),
      fullCondaPathOnTarget = condaExecutable.toString(),
    )
  }
}
