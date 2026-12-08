// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.poetry

import com.intellij.openapi.diagnostic.debug
import com.intellij.openapi.diagnostic.fileLogger
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.community.execService.EnvVar
import com.intellij.python.community.execService.EnvVarVal
import com.intellij.python.community.execService.python.validatePythonAndGetInfo
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.PythonHomePath
import com.jetbrains.python.errorProcessing.ErrorSink
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.errorProcessing.emit
import com.jetbrains.python.getOrNull
import com.jetbrains.python.isSuccess
import com.jetbrains.python.onFailure
import com.jetbrains.python.packaging.PyPackage
import com.jetbrains.python.packaging.PyPackageName
import com.jetbrains.python.packaging.PyRequirement
import com.intellij.python.requirements.parser.PyRequirementParser
import com.jetbrains.python.packaging.common.PythonOutdatedPackage
import com.jetbrains.python.packaging.common.PythonPackage
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.add.v2.EelOrJustPath.Companion.toFileSystem
import com.jetbrains.python.sdk.add.v2.EelOrTarget
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.toFileSystem
import com.jetbrains.python.sdk.add.v2.EelOrJustPath
import com.jetbrains.python.sdk.add.v2.toFileSystem
import io.github.z4kn4fein.semver.Version
import io.github.z4kn4fein.semver.toVersion
import org.apache.tuweni.toml.Toml
import org.jetbrains.annotations.ApiStatus.Internal
import java.nio.file.Path
import java.util.regex.Pattern
import kotlin.io.path.name

private val LOG = fileLogger()

/**
 *  This source code is edited by @koxudaxi Koudai Aono <koxudaxi@gmail.com>
 */
private val VERSION_2 = "2.0.0".toVersion()

private val POETRY_EXCLUDE_NON_DIGITS_REGEX = Regex("""\D+$""")
private val POETRY_PROJECT_MUTATING_COMMANDS = setOf("add", "config", "init", "install", "lock", "new", "remove", "update")
private val POETRY_INSTALL_OPERATION = Regex(
  """\s*[-\u2022]\s+(Installing|Updating|Downgrading|Skipping)\s+([A-Za-z0-9][A-Za-z0-9._-]*)\s+\((.+?)\)(?::\s*(.*))?\s*"""
)
private val POETRY_UPDATE_ARROW = Regex("""\s+->(?:\s+|$)""")

@Internal
suspend fun runPoetry(
  projectPath: EelOrJustPath,
  vararg args: String,
  inProjectEnv: Boolean? = null,
  baseEnv: List<EnvVar> = emptyList(),
): PyResult<String> {
  return runPoetry(
    fileSystem = projectPath.toFileSystem(),
    projectPath = projectPath.path,
    args = args,
    inProjectEnv = inProjectEnv,
    baseEnv = baseEnv,
  )
}


/**
 * Runs `poetry [args]` in the environment of [interpreter], in the directory of the PyProject that owns it. The
 * environment is the active one, see `VIRTUAL_ENV`.
 */
@Internal
suspend fun runPoetryWithInterpreter(interpreter: PythonInterpreter, vararg args: String): PyResult<String> =
  runPoetryInEnv(
    fileSystem = interpreter.toFileSystem(),
    projectPath = interpreter.ownerDir,
    pythonBinary = interpreter.binaryPathString,
    args = args,
  )

private suspend fun <P : PathHolder> runPoetryInEnv(
  fileSystem: FileSystem<P>,
  projectPath: Path,
  pythonBinary: String,
  vararg args: String,
): PyResult<String> {
  val pythonPath = fileSystem.parsePath(pythonBinary).getOr { return it }
  val pythonHomePath = fileSystem.resolvePythonHome(pythonPath)
  val env = buildList {
    add(EnvVar("POETRY_VIRTUALENVS_IN_PROJECT", "false"))
    add(EnvVar("POETRY_VIRTUALENVS_PREFER_ACTIVE_PYTHON", "true"))
    add(EnvVar("VIRTUAL_ENV", EnvVarVal.RemotePath( pythonHomePath.toStringOnRemoteMachine())))
  }
  return runPoetry(
    fileSystem = fileSystem,
    projectPath = projectPath,
    args = args,
    baseEnv = env,
    downloadConfig = POETRY_PROJECT_DOWNLOAD_CONFIG.takeIf { args.firstOrNull() in POETRY_PROJECT_MUTATING_COMMANDS },
  )
}


/**
 * Sets up the poetry environment for the specified project path.
 *
 * @return the path to the poetry environment.
 */
@Internal
suspend fun <P : PathHolder> setupPoetry(
  projectPath: Path,
  fileSystem: FileSystem<P>,
  poetryExecutable: P?,
  basePythonBinaryPath: P,
  installPackages: Boolean,
  init: Boolean,
  errorSink: ErrorSink,
  inProjectEnv: Boolean = false,
): PyResult<P> {
  if (init) {
    // Build poetry init command with Python version constraint if available
    val initArgs = mutableListOf("init", "-n")

    val projectName = PyPackageName.normalizeProjectName(projectPath.name)
    if (projectName.isNotBlank()) {
      initArgs.add("--name")
      initArgs.add(projectName)
    }

    val pythonInfo = fileSystem.getBinaryToExec(basePythonBinaryPath).validatePythonAndGetInfo().getOr { return it }
    initArgs.add("--python")
    initArgs.add(pythonInfo.languageLevel.toPoetryPythonConstraint())

    runPoetry(
      fileSystem = fileSystem,
      projectPath = projectPath,
      args = initArgs.toTypedArray(),
      poetryExecutable = poetryExecutable,
      inProjectEnv = inProjectEnv,
      downloadConfig = POETRY_PROJECT_DOWNLOAD_CONFIG,
    ).getOr { return it }
  }

  // In-project only: drop the environment poetry has activated for this project, or the next command does nothing.
  //
  // With `virtualenvs.in-project` on and a cache environment activated, `poetry env use <python>` keeps that
  // environment and reports "Using virtualenv: <the old one>", whatever Python it was given, and builds no `.venv`
  // (checked against poetry 2.4.1). So a project moved to an environment from poetry's caches could never move back to
  // an in-project one. Without in-project the same command switches correctly, which is why this is not run there.
  //
  // `env use system` is poetry's own way to deactivate. It removes the activation record and nothing else: it deletes
  // no environment, it succeeds when nothing is activated, and the environment it deactivated is reused as it stands
  // if the Python below asks for that same one again.
  if (inProjectEnv) {
    runPoetry(
      fileSystem = fileSystem,
      projectPath = projectPath,
      "env", "use", "system",
      poetryExecutable = poetryExecutable,
      inProjectEnv = true,
    ).getOr { return it }
  }

  runPoetry(
    fileSystem = fileSystem,
    projectPath = projectPath,
    "env", "use", basePythonBinaryPath.toStringOnRemoteMachine(),
    poetryExecutable = poetryExecutable,
    inProjectEnv = inProjectEnv,
  ).getOr { return it }

  if (installPackages) {
    runPoetry(
      fileSystem = fileSystem,
      projectPath = projectPath,
      "install", "--no-root",
      poetryExecutable = poetryExecutable,
      inProjectEnv = inProjectEnv,
      downloadConfig = POETRY_PROJECT_DOWNLOAD_CONFIG,
    ).onFailure { errorSink.emit(it) }
  }

  val pythonHomePath = runPoetry(
    fileSystem = fileSystem,
    projectPath = projectPath,
    "env", "info", "-p",
    poetryExecutable = poetryExecutable,
    inProjectEnv = inProjectEnv,
  ).getOr { return it }
  return fileSystem.parsePath(pythonHomePath.trim())
}

/**
 * The `--python` value of `poetry init` and `poetry new` for this language level, such as `>=3.12`.
 *
 * Poetry 2 writes the value into `requires-python` as it is, so the value must be a PEP 440 specifier.
 * A Poetry caret constraint such as `^3.12` is not one, and uv then cannot read the `pyproject.toml`.
 */
@Internal
fun LanguageLevel.toPoetryPythonConstraint(): String = ">=$majorVersion.$minorVersion"

@Internal
suspend fun setupPoetry(
  projectPath: Path,
  basePythonBinaryPath: PythonBinary,
  installPackages: Boolean,
  init: Boolean,
  errorSink: ErrorSink,
  inProjectEnv: Boolean = false,
): PyResult<PythonHomePath> {
  val fileSystem = projectPath.toFileSystem()
  return setupPoetry(
    projectPath = projectPath,
    fileSystem = fileSystem,
    poetryExecutable = null,
    basePythonBinaryPath = PathHolder.Eel(basePythonBinaryPath),
    installPackages = installPackages,
    init = init,
    errorSink = errorSink,
    inProjectEnv = inProjectEnv,
  ).mapSuccess { it.path }
}

/**
 * The Python binaries of the poetry environments for the project in [projectPath], on the machine of [fileSystem].
 *
 * Poetry runs `env list` in [projectPath]. On a target, poetry also runs `env list` without a working directory, so it
 * starts in the default folder of the target. That is the `WORKDIR` of a Docker image, or the home folder on SSH.
 * The result is a failure only when every `env list` call fails. Without [poetryExecutable], the poetry of [fileSystem] runs.
 */
@Internal
suspend fun <P : PathHolder> detectPoetryEnvironments(
  projectPath: Path,
  fileSystem: FileSystem<P>,
  poetryExecutable: P?,
): PyResult<List<P>> {
  val projectEnvRoots = getPoetryEnvs(projectPath, fileSystem, poetryExecutable)
  val defaultFolderEnvRoots = when (fileSystem.eelOrTarget) {
    is EelOrTarget.IsEel -> null
    is EelOrTarget.IsTarget -> getPoetryEnvs(projectPath = null, fileSystem = fileSystem, poetryExecutable = poetryExecutable, inProjectEnv = false)
      .onFailure { LOG.debug { "poetry env list failed in the default folder of the target: $it" } }
      .successOrNull
  }
  projectEnvRoots.errorOrNull?.let { error ->
    if (defaultFolderEnvRoots == null) return PyResult.failure(error)
    LOG.info("poetry env list failed in $projectPath: $error")
  }
  val envRoots = (projectEnvRoots.successOrNull.orEmpty() + defaultFolderEnvRoots.orEmpty()).distinct()
  return PyResult.success(envRoots.mapNotNull { envRoot ->
    fileSystem.parsePath(envRoot).successOrNull?.let { fileSystem.resolvePythonBinary(it) }
  })
}

private suspend fun getPoetryVersion(interpreter: PythonInterpreter): String? =
  runPoetryWithInterpreter(interpreter, "--version").getOrNull()?.parsePoetryVersion()

private fun String.parsePoetryVersion(): String? =
  split(' ').lastOrNull()?.replace(POETRY_EXCLUDE_NON_DIGITS_REGEX, "")

/**
 * Installs a Python package using Poetry.
 * Runs `poetry add [packages] [extraArgs]`
 *
 * @param [packages] The name of the package to be installed.
 * @param [extraArgs] Additional arguments to pass to the Poetry add command.
 */
@Internal
suspend fun poetryInstallPackage(interpreter: PythonInterpreter, packages: List<String>, extraArgs: List<String>): PyResult<String> {
  val args = listOf("add") + packages + extraArgs
  return runPoetryWithInterpreter(interpreter, *args.toTypedArray())
}

internal suspend fun poetryInstallPackageDetached(interpreter: PythonInterpreter, packages: List<String>, extraArgs: List<String>): PyResult<String> {
  val args = listOf("run", "pip", "install") + packages + extraArgs
  return runPoetryWithInterpreter(interpreter, *args.toTypedArray())
}

/**
 * Uninstalls a Python package using Poetry.
 * Runs `poetry remove [packages]`
 *
 * @param [packages] The name of the package to be uninstalled.
 */
internal suspend fun poetryRemovePackage(interpreter: PythonInterpreter, vararg packages: String): PyResult<String> = runPoetryWithInterpreter(interpreter, "remove", *packages)

@Internal
suspend fun poetryUninstallPackage(interpreter: PythonInterpreter, vararg packages: String): PyResult<String> {
  val args = listOf("run", "pip", "uninstall", "-y", *packages)
  return runPoetryWithInterpreter(interpreter, *args.toTypedArray())
}

@Internal
fun parsePoetryShow(input: String): List<PythonPackage> {
  val result = mutableListOf<PythonPackage>()
  input.split("\n").forEach { line ->
    if (line.isNotBlank()) {
      val packageInfo = line.trim().split(" ").map { it.trim() }.filter { it.isNotBlank() && it != "(!)" }
      result.add(PythonPackage(packageInfo[0], packageInfo[1], false))
    }
  }

  return result
}

internal suspend fun poetryShowOutdated(interpreter: PythonInterpreter): PyResult<Map<String, PythonOutdatedPackage>> {
  val output = runPoetryWithInterpreter(interpreter, "show", "--all", "--outdated").getOr { return it }

  return parsePoetryShowOutdated(output).let { PyResult.success(it) }
}

@Internal
suspend fun poetryListPackages(interpreter: PythonInterpreter): PyResult<Pair<List<PyPackage>, List<PyRequirement>>> {
  val version = getPoetryVersion(interpreter)?.toVersion()

  // Ensure that the lock file is up to date.
  if (!Registry.get("python.poetry.list.packages.without.lock").asBoolean() && !checkLock(interpreter, version)) {
    fixLock(interpreter, version).getOr { return it }
  }

  val output = runPoetryWithInterpreter(interpreter, "install", "--dry-run", "--no-root").getOr { return it }

  return parsePoetryInstallDryRun(output).let {
    PyResult.success(it)
  }
}

internal suspend fun checkLock(interpreter: PythonInterpreter, version: Version?): Boolean {
  // From Poetry 1.6.0 and forward, `poetry check --lock` should be used to figure out the validity of the lock file.
  // However, this command fails whenever a README file (as described in pyproject.toml) is absent, without even checking the lock file.
  // The old command, albeit deprecated, doesn't check for the README; instead, it only checks for the validity of the lock file.
  // After Poetry 2.0.0 and forward, `poetry check --lock` also only checks for the lock file, ignoring the existence of a README.
  if (version == null || version >= VERSION_2) {
    return runPoetryWithInterpreter(interpreter, "check", "--lock").isSuccess
  }

  return runPoetryWithInterpreter(interpreter, "lock", "--check").isSuccess
}

internal suspend fun fixLock(interpreter: PythonInterpreter, version: Version?): PyResult<String> {
  if (version == null || version >= VERSION_2) {
    return runPoetryWithInterpreter(interpreter, "lock")
  }

  return runPoetryWithInterpreter(interpreter, "lock", "--no-update")
}

internal fun parsePoetryInstallDryRun(input: String): Pair<List<PyPackage>, List<PyRequirement>> {
  val pyPackages = mutableListOf<PyPackage>()
  val pyRequirements = mutableListOf<PyRequirement>()
  input
    .lineSequence()
    .mapNotNull { POETRY_INSTALL_OPERATION.matchEntire(it) }
    .forEach { match ->
      val (operation, name, versionDetails, status) = match.destructured
      val alreadyInstalled = status.trimEnd().endsWith("Already installed")
      if (status.isNotBlank() && !alreadyInstalled) return@forEach

      val versions = versionDetails.split(POETRY_UPDATE_ARROW, limit = 2)
      val installedVersion = versions.first().takeWhile { !it.isWhitespace() }
      val requiredVersion = when (operation) {
        "Updating", "Downgrading" -> versions.getOrNull(1)?.takeWhile { !it.isWhitespace() } ?: installedVersion
        else -> installedVersion
      }
      if (installedVersion.isEmpty() || requiredVersion.isEmpty()) return@forEach

      if (operation != "Installing" || alreadyInstalled) {
        pyPackages.add(PyPackage(name, installedVersion, null, emptyList()))
      }
      val versionSpec = if (requiredVersion.first() in '0'..'9') "==$requiredVersion" else requiredVersion
      PyRequirementParser.fromLine(name + versionSpec)?.let { pyRequirements.add(it) }
    }

  return Pair(pyPackages.distinct(), pyRequirements.distinct())
}

/**
 * Parses `poetry.lock` and returns a map of editable package names to their source URLs.
 * A package is editable when `develop = true` in its `[[package]]` entry.
 */
internal fun parsePoetryLockEditablePackages(lockContent: String): Map<String, String?> {
  val packages = Toml.parse(lockContent).getArray("package") ?: return emptyMap()
  return buildMap {
    for (i in 0 until packages.size()) {
      val pkg = packages.getTable(i)
      if (pkg.getBoolean("develop") == true) {
        val name = pkg.getString("name") ?: continue
        put(name, pkg.getTable("source")?.getString("url"))
      }
    }
  }
}

/**
 * Configures the Poetry environment for the specified module path with the given arguments.
 * Runs command: GeneralCommandLine("poetry config [args]").withWorkingDirectory([modulePath])
 *
 * @param [modulePath] The path to the module where the Poetry environment is to be configured.
 * Can be null, in which case the global Poetry environment will be configured.
 * @param [args] A vararg array of String arguments to pass to the Poetry configuration command.
 */
@Internal
suspend fun <P : PathHolder> configurePoetryEnvironment(
  modulePath: Path?,
  fileSystem: FileSystem<P>,
  poetryExecutable: P? = null,
  vararg args: String,
) {
  runPoetry(
    fileSystem = fileSystem,
    projectPath = modulePath,
    "config", *args,
    poetryExecutable = poetryExecutable,
    downloadConfig = POETRY_PROJECT_DOWNLOAD_CONFIG,
  )
}

@Internal
suspend fun configurePoetryEnvironment(modulePath: Path, vararg args: String) {
  configurePoetryEnvironment(modulePath, modulePath.toFileSystem(), args = args)
}

/**
 * The environment roots that `poetry env list` gives in [projectPath]. With a null [projectPath], poetry runs without
 * a working directory.
 */
private suspend fun <P : PathHolder> getPoetryEnvs(
  projectPath: Path?,
  fileSystem: FileSystem<P>,
  poetryExecutable: P?,
  inProjectEnv: Boolean? = null,
): PyResult<List<String>> {
  val output = runPoetry(
    fileSystem = fileSystem,
    projectPath = projectPath,
    "env", "list", "--full-path",
    poetryExecutable = poetryExecutable,
    inProjectEnv = inProjectEnv,
    uploadConfig = projectPath?.let { poetryMetadataUploadConfig(it, fileSystem) },
  ).getOr { return it }
  return PyResult.success(output.lineSequence().map { it.split(" ")[0] }.filterNot { it.isEmpty() }.toList())
}

@Internal
fun parsePoetryShowOutdated(input: String): Map<String, PythonOutdatedPackage> {
  return input
    .lines()
    .map { it.trim() }
    .filter { it.isNotBlank() }
    .mapNotNull { line ->
      line.split(Pattern.compile(" +"))
        .takeIf { it.size > 3 }?.let { it[0] to PythonOutdatedPackage(it[0], it[1], it[2]) }
    }.toMap()
}
