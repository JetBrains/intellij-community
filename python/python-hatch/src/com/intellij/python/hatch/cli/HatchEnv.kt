// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.hatch.cli

import com.intellij.execution.target.FullPathOnTarget
import com.intellij.openapi.util.NlsSafe
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.python.community.execService.ZeroCodeStdoutParserTransformer
import com.intellij.python.community.execService.asFailure
import com.intellij.python.hatch.PyHatchBundle
import com.intellij.python.pytools.backend.runtime.PyToolRuntime
import com.intellij.python.pytools.backend.runtime.cliArg
import com.intellij.python.pytools.backend.runtime.cliArgs
import com.jetbrains.python.Result
import com.jetbrains.python.errorProcessing.ExecError
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.add.v2.PathHolder
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

@Suppress("unused")
@Serializable
class HatchEnvironmentDetails(
  /**
   * An environment's type determines which environment plugin will be used for management.
   * The only built-in environment type is virtual, which uses virtual Python environments.
   */
  val type: @NlsSafe String,

  /**
   * The python option specifies which version of Python to use, or an absolute path to a Python interpreter:
   */
  val python: @NlsSafe String? = null,

  /**
   * The description option is purely informational and is displayed in the output of the env show command:
   */
  val description: @NlsSafe String? = null,

  /**
   * A common use case is standalone environments that do not require inheritance nor the installation of the project,
   * such as for linting or sometimes building documentation.
   * Enabling the detached option will make the environment self-referential and will skip project installation:
   */
  val detached: Boolean? = null,

  /**
   * All environments inherit from the environment defined by its template option, which defaults to default.
   */
  val template: @NlsSafe String? = null,

  /**
   * The directory of the environment when the project sets it, relative to the project or absolute. Hatch keeps an
   * environment without it in its own data directory.
   */
  val path: @NlsSafe String? = null,

  val installer: String? = null,

  /**
   * By default, environments will install your project during creation. To ignore this step, set skip-install to true
   */
  @SerialName("skip-install")
  val skipInstall: Boolean? = null,

  /**
   * If you define environments with dependencies that only slightly differ from their inherited environments,
   * you can use the extra-dependencies option to avoid redeclaring the dependencies option:
   */
  val dependencies: List<String>? = null,
  @SerialName("extra-dependencies")
  val extraDependencies: List<String>? = null,

  /**
   * If your project defines optional dependencies, you can select which groups to install using the features option:
   */
  val features: List<String>? = null,

  /**
   * By default, environments will always reflect the current state of your project on disk,
   * for example, by installing it in editable mode in a Python environment.
   * Set dev-mode to false to disable this behavior and have your project installed only upon creation of a new environment.
   * From then on, you need to manage your project installation manually.
   */
  @SerialName("dev-mode")
  val devMode: Boolean? = null,

  /**
   * You can define named scripts that may be executed or referenced at the beginning of other scripts. Context formatting is supported.
   */
  val scripts: Map<String, List<String>>? = null,

  /**
   * The platforms option indicates the operating systems with which the environment is compatible:
   */
  val platforms: List<String>? = null,

  /**
   * You can run commands immediately after environments install your project.
   */
  @SerialName("post-install-commands")
  val postInstallCommands: List<String>? = null,

  /**
   * You can run commands immediately before environments install your project.
   */
  @SerialName("pre-install-commands")
  val preInstallCommands: List<String>? = null,

  @SerialName("env-include")
  val envInclude: List<String>? = null,

  @SerialName("env-exclude")
  val envExclude: List<String>? = null,
)

typealias HatchDetailedEnvironments = Map<String, HatchEnvironmentDetails>

const val DEFAULT_ENV_NAME: String = "default"
const val ENV_TYPE_VIRTUAL: String = "virtual"

/**
 * Manage project environments
 */
class HatchEnv<P : PathHolder>(runtime: PyToolRuntime) : HatchCommand<P>("env", runtime) {
  companion object {
    /**
     * The `env show --ascii` response: a `Standalone` table, then an optional `Matrices` table.
     *
     * The `Matrices` heading follows the first table with no blank line between them, so nothing after the table is
     * mandatory here.
     */
    private val SHOW_RESPONSE_REGEX = """^\s*Standalone\s*\n((?:[+|].*[+|]\n)+)(?:\s*Matrices\s*\n((?:[+|].*[+|]\n)+))?$""".toRegex()
  }

  enum class CreateResult {
    Created,
    AlreadyExists,
    NotDefinedInConfig,
  }

  /**
   * Create environments.
   *
   * @return true if created, false if already exists
   */
  suspend fun create(envName: String? = null): PyResult<CreateResult> {
    val arguments = if (envName == null) emptyArray() else arrayOf(envName)
    return executeAndHandleErrors("create", *arguments) {
      val actualEnvName = envName ?: DEFAULT_ENV_NAME
      when {
        it.isSuccessStop("Creating environment") -> Result.success(CreateResult.Created)
        it.exitCode == 0 -> Result.success(CreateResult.AlreadyExists)
        it.stderrString.startsWith("Environment `$actualEnvName` is not defined by project config") -> Result.success(CreateResult.NotDefinedInConfig)
        else -> it.asFailure()
      }
    }
  }

  /**
   * Locate environments.
   *
   * @return path to environment
   */
  suspend fun find(envName: String? = null): PyResult<FullPathOnTarget?> {
    val arguments = if (envName == null) emptyArray() else arrayOf(envName)
    return executeAndHandleErrors("find", *arguments) {
      when (it.exitCode) {
        0 -> Result.success(it.stdoutString.trim())
        else -> {
          if (it.stderrString.startsWith("Environment `${envName ?: DEFAULT_ENV_NAME}` is not defined by project config")) {
            Result.success(null)
          }
          else {
            it.asFailure()
          }
        }
      }
    }
  }

  enum class RemoveResult {
    Removed,
    NotExists,
    NotDefinedInConfig,
    CantRemoveActiveEnvironment
  }

  /**
   * Removes a specified environment or the default environment if none is provided.
   *
   * @param envName The name of the environment to be removed. If null, the default environment will be targeted.
   * @return A Result instance containing:
   * - [RemoveResult.Removed] if the environment was successfully removed.
   * - [RemoveResult.NotExists] if the environment does not exist.
   * - [RemoveResult.NotDefinedInConfig] if the environment is not defined in the project configuration.
   * - [RemoveResult.CantRemoveActiveEnvironment] if the environment cannot be removed because it is currently active.
   * - An error wrapped in [ExecError] in case of execution failure.
   */
  suspend fun remove(envName: String? = null): PyResult<RemoveResult> {
    val arguments = if (envName == null) emptyArray() else arrayOf(envName)
    return executeAndHandleErrors("remove", *arguments) {
      val actualEnvName = envName ?: DEFAULT_ENV_NAME
      when {
        it.isSuccessStop("Removing environment") -> Result.success(RemoveResult.Removed)
        it.exitCode == 0 && it.stderrString.isBlank() -> Result.success(RemoveResult.NotExists)
        it.stderrString.startsWith("Environment `$actualEnvName` is not defined by project config") -> Result.success(RemoveResult.NotDefinedInConfig)
        it.stderrString.startsWith("Cannot remove active environment") -> Result.success(RemoveResult.CantRemoveActiveEnvironment)
        else -> it.asFailure()
      }
    }
  }

  /**
   * Returns details of the specified environments.
   *
   * @param envs A vararg parameter specifying the environment names to be displayed. If not provided, information for all environments is shown.
   * @return A [Result] containing:
   * - [HatchDetailedEnvironments] if operation is successful.
   * - An error wrapped in [ExecError] if an execution failure occurs.
   */
  suspend fun showWithDetails(vararg envs: String): PyResult<HatchDetailedEnvironments> {
    return executeAndHandleErrors("show", "--json", *envs, transformer = ZeroCodeStdoutParserTransformer { output ->
      val json = Json { ignoreUnknownKeys = true }
      // A response Hatch itself calls JSON, but that the reader rejects, is a failure and not an exception: the caller
      // reports it like any other bad response. Both calls below declare this exception, and nothing else here throws.
      val parsedEnvironments = try {
        // JSON mode always shows internal environments, and there is no flag to distinguish them
        val environments = json.parseToJsonElement(output).jsonObject.filterKeys { !it.startsWith("hatch-") }
        environments.mapValues { json.decodeFromJsonElement<HatchEnvironmentDetails>(it.value) }
      }
      catch (e: SerializationException) {
        return@ZeroCodeStdoutParserTransformer Result.failure(PyHatchBundle.message("python.hatch.cli.error.response.out.of.pattern", "JSON: ${e.localizedMessage}"))
      }
      Result.success(parsedEnvironments)
    })
  }

  /**
   * Returns details of the specified environments.
   *
   * @param envs A vararg parameter specifying the environment names to be displayed. If not provided, information for all environments is shown.
   * @param internal Optional parameter indicating whether to include internal environments. Defaults to false.
   * @return A [Result] containing:
   * - [HatchDetailedEnvironments] if operation is successful.
   * - An error wrapped in [ExecError] if an execution failure occurs.
   */
  suspend fun show(vararg envs: String, internal: Boolean = false): PyResult<HatchEnvironments> {
    val arguments = cliArgs {
      add(cliArg("--ascii"))
      if (internal) add(cliArg("--internal"))
      add(envs.asList())
    }

    return executeAndMatch("show", *arguments, expectedOutput = SHOW_RESPONSE_REGEX) { matchResult ->
      val (standaloneTable, matricesTable) = matchResult.destructured
      val standalone = standaloneTable.parseAsciiTable()?.parseHatchEnvironments()?.map { it.first } ?: emptyList()
      val matrices = matricesTable.parseAsciiTable()?.parseHatchEnvironments()?.mapNotNull {
        it.second?.let { envs -> HatchMatrixEnvironment(it.first, envs) }
      } ?: emptyList()
      Result.success(HatchEnvironments(standalone, matrices))
    }
  }
}

data class HatchEnvironments(
  val standalone: List<HatchEnvironment>,
  val matrices: List<HatchMatrixEnvironment>,
)

data class HatchEnvironment(
  val name: @NlsSafe String,
  val type: @NlsSafe String,
  /**
   * The `python` option of the environment, which names the interpreter it must be built from.
   *
   * Hatch writes a version such as `3.11`, a compact version such as `312`, or an absolute interpreter path. It is null
   * when the environment names no interpreter, and it is always null for an environment read from the table response,
   * which has no column for it.
   */
  val python: @NlsSafe String? = null,
  val features: String = "",
  val dependencies: String = "",
  val environmentVariables: String = "",
  val scripts: String = "",
  val description: String = "",
) {
  companion object {
    /**
     * This environment should NOT be used in equality checks, please use [isDefault] method for this purpose
     */
    val DEFAULT: HatchEnvironment = HatchEnvironment(name = DEFAULT_ENV_NAME, type = ENV_TYPE_VIRTUAL)
  }

  /**
   * It checks whether the environment is a default one. It ignores other fields on purpose. For example, they can be different depending
   * on the packages installed in system python
   */
  fun isDefault(): Boolean = name == DEFAULT.name && type == DEFAULT.type

  /**
   * The [python] option parsed, or null when the environment names no interpreter.
   *
   * See [HatchPythonSpec] for the forms Hatch accepts, and [HatchPythonSpec.versionSpecifiers] for the version
   * constraint a caller that offers base interpreters should filter by.
   */
  val pythonSpec: HatchPythonSpec?
    get() = python?.trim()?.takeIf { it.isNotEmpty() }?.let { HatchPythonSpec.parse(it) }
}

data class HatchMatrixEnvironment(
  val hatchEnvironment: HatchEnvironment,
  val envs: List<String>,
)


private fun AsciiTable.parseHatchEnvironments(): List<Pair<HatchEnvironment, List<String>?>> {
  val nameIdx = findColumnIdx("Name") ?: error("Name column not found")
  val typeIdx = findColumnIdx("Type") ?: error("Type column not found")
  val featuresIdx = findColumnIdx("Features")
  val dependenciesIdx = findColumnIdx("Dependencies")
  val environmentVariablesIdx = findColumnIdx("Environment variables")
  val scriptsIdx = findColumnIdx("Scripts")
  val descriptionIdx = findColumnIdx("Description")
  val envsIdx = findColumnIdx("Envs")

  return rows.map { row ->
    val matrixEnvironments = envsIdx?.let { idx -> row[idx].lines().map { it.trim() } }
    HatchEnvironment(
      name = row[nameIdx],
      type = row[typeIdx],
      features = row.cell(featuresIdx) ?: "",
      dependencies = row.cell(dependenciesIdx) ?: "",
      environmentVariables = row.cell(environmentVariablesIdx) ?: "",
      scripts = row.cell(scriptsIdx) ?: "",
      description = row.cell(descriptionIdx) ?: "",
    ) to matrixEnvironments
  }
}
