// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.add.v2.conda

import com.intellij.openapi.application.EDT
import com.intellij.openapi.observable.properties.ObservableMutableProperty
import com.intellij.openapi.observable.properties.PropertyGraph
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.vfs.isFile
import com.intellij.openapi.vfs.refreshAndFindVirtualFileOrDirectory
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.impl.conda.environmentYml.CondaEnvironmentYmlSdkUtils
import com.intellij.python.community.impl.conda.environmentYml.format.CondaEnvironmentYmlParser
import com.jetbrains.python.PyBundle.message
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.newProjectWizard.projectPath.ProjectPathFlows
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.add.v2.PythonToolViewModel
import com.jetbrains.python.sdk.add.v2.ToolValidator
import com.jetbrains.python.sdk.add.v2.ValidatedPath
import com.jetbrains.python.sdk.add.v2.successOrNull
import com.jetbrains.python.sdk.add.v2.validationResult
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.file.Path

class CondaViewModel<P : PathHolder>(
  val fileSystem: FileSystem<P>,
  propertyGraph: PropertyGraph,
  val projectPathFlows: ProjectPathFlows<*>,
) : PythonToolViewModel {
  val condaExecutable: ObservableMutableProperty<ValidatedPath.Executable<P>?> = propertyGraph.property(null)
  val condaEnvironmentsResult: MutableStateFlow<PyResult<List<PyCondaEnv>>?> = MutableStateFlow(null)
  val condaEnvironmentsLoading: MutableStateFlow<Boolean> = MutableStateFlow(false)
  val selectedCondaEnv: ObservableMutableProperty<PyCondaEnv?> = propertyGraph.property(null)
  val baseCondaEnv: ObservableMutableProperty<PyCondaEnv?> = propertyGraph.property(null)
  val newCondaEnvName: ObservableMutableProperty<String> = propertyGraph.property("")
  lateinit var scope: CoroutineScope

  val toolValidator: ToolValidator<P> = ToolValidator(
    fileSystem = fileSystem,
    tool = CondaPyTool.getInstance(),
    backProperty = condaExecutable,
    propertyGraph = propertyGraph,
  )

  override fun initialize(scope: CoroutineScope) {
    toolValidator.initialize(scope)
    this.scope = scope

    condaExecutable.afterChange { condaExecutable ->
      condaEnvironmentsResult.value = null
      selectedCondaEnv.set(null)
      baseCondaEnv.set(null)

      if (condaExecutable?.successOrNull != null) {
        detectCondaEnvironments(forceRefresh = false)
      }
      else {
        // A conda that the dialog did not find lists nothing, so a caller that waits for the list gets an empty one.
        condaEnvironmentsResult.value = PyResult.success(emptyList())
      }
    }
  }

  fun detectCondaEnvironments(forceRefresh: Boolean) {
    condaEnvironmentsLoading.value = true
    scope.launch(Dispatchers.EDT) {
      condaEnvironmentsResult.value = updateCondaEnvironments(forceRefresh)
    }.invokeOnCompletion {
      condaEnvironmentsLoading.value = false
    }
  }

  suspend fun updateSelection(environments: List<PyCondaEnv>): Unit =
    selectedCondaEnv.set(getBestCondaEnv(environments) ?: environments.firstOrNull())

  private suspend fun getBestCondaEnv(environments: List<PyCondaEnv>): PyCondaEnv? = withContext(Dispatchers.IO) {
    val projectPath = projectPathFlows.projectPathWithDefault.first()
    val environmentYml = if (fileSystem.isLocal) getEnvironmentYml(projectPath) else null
    val envName = environmentYml?.let { CondaEnvironmentYmlParser.readNameFromFile(it) }
    val envPrefix = environmentYml?.let { CondaEnvironmentYmlParser.readPrefixFromFile(it) }
    val shouldGuessEnvPrefix = envName == null && envPrefix == null
    environments.firstOrNull {
      val envIdentity = it.envIdentity
      when (envIdentity) {
        is PyCondaEnvIdentity.NamedEnv -> envIdentity.envName == envName
        is PyCondaEnvIdentity.UnnamedEnv -> if (shouldGuessEnvPrefix) {
          val envPath = envIdentity.envPath.toNioPathOrNull()
          !envIdentity.isBase && projectPath == envPath?.parent
        }
        else envIdentity.envPath == envPrefix
      }
    }
  }

  /**
   * The newest of [languageLevels] that the `python` dependency of the `environment.yml` in [projectPath] allows.
   * Returns `null` when the file is not there, or when it allows none of [languageLevels].
   */
  internal suspend fun readEnvironmentYmlLanguageLevel(projectPath: Path, languageLevels: List<LanguageLevel>): LanguageLevel? =
    withContext(Dispatchers.IO) {
      val environmentYml = getEnvironmentYml(projectPath) ?: return@withContext null
      CondaEnvironmentYmlParser.readPythonLanguageLevelFromFile(environmentYml, languageLevels)
    }

  private fun getEnvironmentYml(projectPath: Path) = listOf(
    CondaEnvironmentYmlSdkUtils.ENV_YAML_FILE_NAME,
    CondaEnvironmentYmlSdkUtils.ENV_YML_FILE_NAME,
  ).firstNotNullOfOrNull {
    val path = projectPath.resolve(it)
    path.refreshAndFindVirtualFileOrDirectory()?.takeIf { virtualFile -> virtualFile.isFile }
  }

  private suspend fun updateCondaEnvironments(forceRefresh: Boolean): PyResult<List<PyCondaEnv>> = withContext(Dispatchers.IO) {
    val executable = condaExecutable.get()
    if (executable == null) return@withContext PyResult.localizedError(message("python.sdk.conda.no.exec"))
    // We only take pathHolder if everything is valid
    val pathHolder = executable.validationResult.getOr { return@withContext it }.pathHolder

    val binaryToExec = fileSystem.getBinaryToExec(pathHolder)
    val environments = PyCondaEnv.getEnvs(binaryToExec, forceRefresh).getOr { return@withContext it }
    val baseConda = environments.find { env -> env.envIdentity.let { it is PyCondaEnvIdentity.UnnamedEnv && it.isBase } }

    withContext(Dispatchers.EDT) {
      baseCondaEnv.set(baseConda)
    }

    return@withContext PyResult.success(environments)
  }
}
