// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution.build

import com.intellij.compiler.options.CompileStepBeforeRun
import com.intellij.execution.CantRunException
import com.intellij.execution.ExecutionBundle
import com.intellij.execution.Executor
import com.intellij.execution.JavaRunConfigurationBase
import com.intellij.execution.ShortenCommandLine.ARGS_FILE
import com.intellij.execution.ShortenCommandLine.MANIFEST
import com.intellij.execution.configurations.JavaParameters
import com.intellij.execution.configurations.ParametersList
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.runners.ExecutionEnvironment
import com.intellij.execution.target.getEffectiveConfiguration
import com.intellij.execution.util.ExecutionErrorDialog
import com.intellij.execution.util.JavaParametersUtil
import com.intellij.execution.util.ProgramParametersUtil
import com.intellij.openapi.application.AppUIExecutor
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemRunConfiguration
import com.intellij.openapi.externalSystem.util.ExternalSystemUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.task.ExecuteRunConfigurationTask
import com.intellij.util.lang.JavaVersion
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.plugins.gradle.execution.target.GradleServerEnvironmentSetup
import org.jetbrains.plugins.gradle.service.execution.GradleRunConfiguration
import org.jetbrains.plugins.gradle.service.execution.loadApplicationInitScript
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil.getGradleIdentityPathOrNull
import org.jetbrains.plugins.gradle.service.task.GradleTaskManager
import org.jetbrains.plugins.gradle.settings.GradleSettings
import org.jetbrains.plugins.gradle.util.GradleBundle
import org.jetbrains.plugins.gradle.util.GradleConstants
import java.nio.charset.StandardCharsets

@ApiStatus.Experimental
abstract class GradleBaseApplicationEnvironmentProvider : GradleExecutionEnvironmentProvider {
  protected open fun generateInitScript(params: GradleInitScriptParameters): String? {
    val scriptText = loadApplicationInitScript(
      gradlePath = params.gradleTaskPath,
      runAppTaskName = params.runAppTaskName,
      mainClassToRun = params.mainClass,
      javaExePath = params.javaExePath,
      sourceSetName = params.sourceSetName,
      params = params.params,
      definitions = params.definitions,
      intelliJRtPath = null,
      workingDirectory = params.workingDirectory,
      useManifestJar = params.configuration.shortenCommandLine === MANIFEST,
      useArgsFile = params.configuration.shortenCommandLine === ARGS_FILE,
      useClasspathFile = false,
      javaModuleName = params.javaModuleName
    )
    return scriptText
  }

  protected open fun argsString(params: JavaParameters): String {
    return createEscapedParameters(params.programParametersList.parameters, "args") +
           createEscapedParameters(params.vmParametersList.parameters, "jvmArgs")
  }

  protected open fun definitionsString(params: JavaParameters): String = ""

  protected open fun getMainClass(profile: JavaRunConfigurationBase): String? = profile.runClass

  protected open fun getConfigurationRunName(profile: JavaRunConfigurationBase): String? = getMainClass(profile)

  protected open fun configureParameters(runProfile: JavaRunConfigurationBase): JavaParameters? = JavaParameters().apply {
    JavaParametersUtil.configureConfiguration(this, runProfile)
    this.vmParametersList.addParametersString(runProfile.vmParameters)
  }

  override fun createExecutionEnvironment(project: Project,
                                          executeRunConfigurationTask: ExecuteRunConfigurationTask,
                                          executor: Executor?): ExecutionEnvironment? {
    if (!isApplicable(executeRunConfigurationTask)) return null

    val runProfile = executeRunConfigurationTask.runProfile
    if (runProfile !is JavaRunConfigurationBase) return null

    val mainClass = runReadAction {
      getMainClass (runProfile)
    } ?: return null
    val configurationRunName = runReadAction {
      getConfigurationRunName(runProfile)
    } ?: return null
    val module = runProfile.configurationModule.module ?: return null
    val javaModuleName = runProfile.findJavaModuleName(isTestModule(module))

    val gradleModuleData = CachedModuleDataFinder.getGradleModuleData(module) ?: return null
    val externalProjectPath = gradleModuleData.directoryToRunTask
    val settings = GradleSettings.getInstance(project)
    val projectSettings = settings.getLinkedProjectSettings(externalProjectPath) ?: return null
    if (!projectSettings.isResolveModulePerSourceSet) {
      return null
    }
    val params = configureParameters(runProfile) ?: return null

    val taskSettings = ExternalSystemTaskExecutionSettings()
    taskSettings.isPassParentEnvs = params.isPassParentEnvs
    taskSettings.env = if (params.env.isEmpty()) emptyMap() else HashMap(params.env)
    taskSettings.externalSystemIdString = GradleConstants.SYSTEM_ID.id
    taskSettings.externalProjectPath = externalProjectPath

    val runAppTaskName = "$configurationRunName.main()"
    taskSettings.taskNames = listOf(gradleModuleData.getTaskPath(runAppTaskName))
    customiseTaskExecutionsSettings(taskSettings, module)

    val executorId = executor?.id ?: DefaultRunExecutor.EXECUTOR_ID
    val environment = ExternalSystemUtil.createExecutionEnvironment(project, GradleConstants.SYSTEM_ID, taskSettings, executorId)
                      ?: return null
    val runnerAndConfigurationSettings = environment.runnerAndConfigurationSettings!!
    val gradleRunConfiguration = runnerAndConfigurationSettings.configuration as ExternalSystemRunConfiguration

    val gradlePath = getGradleIdentityPathOrNull(module) ?: return null
    val sourceSetName = GradleProjectResolverUtil.getSourceSetName(module) ?: return null
    val workingDir = ProgramParametersUtil.getWorkingDir(runProfile, module.project, module)?.let {
      FileUtil.toSystemIndependentName(it)
    }
    val (javaExePath, jdkVersion) = resolveJavaConfiguration(project, runProfile)
    appendConsoleEncodingParameters(params.vmParametersList, jdkVersion)
    val builder = GradleInitScriptParametersBuilder(runProfile, module)
      .withWorkingDirectory(workingDir)
      .withParams(argsString(params))
      .withDefinitions(definitionsString(params))
      .withGradleTaskPath(gradlePath)
      .withRunAppTaskName(runAppTaskName)
      .withMainClass(mainClass)
      .withJavaModuleName(javaModuleName)
      .withSourceSetName(sourceSetName)
      .withJavaExePath(javaExePath)

    val initScript = generateInitScript(builder.build())
    gradleRunConfiguration.putUserData<String>(GradleTaskManager.INIT_SCRIPT_KEY, initScript)
    gradleRunConfiguration.putUserData<String>(GradleTaskManager.INIT_SCRIPT_PREFIX_KEY, runAppTaskName)
    (gradleRunConfiguration as GradleRunConfiguration).isDebugServerProcess = false

    // reuse all before tasks except 'Make' as it doesn't make sense for delegated run
    gradleRunConfiguration.beforeRunTasks = RunManagerImpl.getInstanceImpl(project).getBeforeRunTasks(runProfile)
      .filter { it.providerId !== CompileStepBeforeRun.ID }
    return environment
  }

  private fun isTestModule(module: Module): Boolean = ModuleRootManager.getInstance(module)
    .getSourceRoots(JavaSourceRootType.SOURCE).isEmpty()

  private data class JavaConfiguration(
    val javaExePath: String,
    val jdkVersion: JavaVersion?,
  )

  private fun resolveJavaConfiguration(project: Project, runProfile: JavaRunConfigurationBase): JavaConfiguration {
    if (getEffectiveConfiguration(runProfile, project) != null) {
      return JavaConfiguration(GradleServerEnvironmentSetup.targetJavaExecutablePathMappingKey, null)
    }
    else {
      val jdk = resolveRunConfigurationJdk(project, runProfile)
      val type = jdk.sdkType as JavaSdkType

      val javaExePath = type.getVMExecutablePath(jdk)
                        ?: throw RuntimeException(ExecutionBundle.message("run.configuration.cannot.find.vm.executable"))
      val jdkVersion = jdk.versionString?.let { JavaVersion.tryParse(it) }
      return JavaConfiguration(FileUtil.toSystemIndependentName(javaExePath), jdkVersion)
    }
  }

  private fun resolveRunConfigurationJdk(project: Project, runProfile: JavaRunConfigurationBase): Sdk {
    try {
      return JavaParametersUtil.createProjectJdk(project, runProfile.alternativeJrePath)
             ?: throw RuntimeException(ExecutionBundle.message("run.configuration.error.no.jdk.specified"))
    }
    catch (e: CantRunException) {
      @Suppress("IncorrectParentDisposable")
      AppUIExecutor.onUiThread().expireWith(project).submit {
        ExecutionErrorDialog.show(e, GradleBundle.message("dialog.title.cannot.use.specified.jre"), project)
      }
      throw RuntimeException(ExecutionBundle.message("run.configuration.cannot.find.vm.executable"))
    }
  }

  protected open fun customiseTaskExecutionsSettings(taskSettings: ExternalSystemTaskExecutionSettings, module: Module) {}

  companion object {
    private const val STDOUT_ENCODING_PROPERTY = "stdout.encoding"
    private const val STDERR_ENCODING_PROPERTY = "stderr.encoding"
    private const val SUN_STDOUT_ENCODING_PROPERTY = "sun.stdout.encoding"
    private const val SUN_STDERR_ENCODING_PROPERTY = "sun.stderr.encoding"

    fun createEscapedParameters(parameters: List<String>, prefix: String): String {
      val result = StringBuilder()
      for (parameter in parameters) {
        if (StringUtil.isEmpty(parameter)) continue
        val escaped = StringUtil.escapeChars(parameter, '\\', '"', '\'')
        result.append(prefix).append(" '").append(escaped).append("'\n")
      }
      return result.toString()
    }

    @ApiStatus.Internal
    @VisibleForTesting
    fun appendConsoleEncodingParameters(vmParameters: ParametersList, jdkVersion: JavaVersion?) {
      val hasStdoutEncoding = vmParameters.hasProperty(STDOUT_ENCODING_PROPERTY) ||
                              vmParameters.hasProperty(SUN_STDOUT_ENCODING_PROPERTY)
      val hasStderrEncoding = vmParameters.hasProperty(STDERR_ENCODING_PROPERTY) ||
                              vmParameters.hasProperty(SUN_STDERR_ENCODING_PROPERTY)
      if (hasStdoutEncoding && hasStderrEncoding) {
        return
      }
      val encoding = StandardCharsets.UTF_8.name()
      if (!hasStdoutEncoding) {
        addStreamEncodingParameters(vmParameters, STDOUT_ENCODING_PROPERTY, SUN_STDOUT_ENCODING_PROPERTY, encoding, jdkVersion)
      }
      if (!hasStderrEncoding) {
        addStreamEncodingParameters(vmParameters, STDERR_ENCODING_PROPERTY, SUN_STDERR_ENCODING_PROPERTY, encoding, jdkVersion)
      }
    }

    private fun addStreamEncodingParameters(
      vmParameters: ParametersList,
      standardProperty: String,
      legacyProperty: String,
      encoding: String,
      jdkVersion: JavaVersion?,
    ) {
      when {
        jdkVersion == null -> {
          vmParameters.addProperty(standardProperty, encoding)
          vmParameters.addProperty(legacyProperty, encoding)
        }
        jdkVersion.isAtLeast(19) -> {
          vmParameters.addProperty(standardProperty, encoding)
        }
        else -> {
          vmParameters.addProperty(legacyProperty, encoding)
        }
      }
    }
  }

  private class GradleInitScriptParametersBuilder(val configuration: JavaRunConfigurationBase, val module: Module) {
    private var workingDirectory: String? = null
    private lateinit var params: String
    private lateinit var definitions: String
    private lateinit var gradleTaskPath: String
    private lateinit var runAppTaskName: String
    private lateinit var mainClass: String
    private lateinit var javaExePath: String
    private lateinit var sourceSetName: String
    private var javaModuleName: String? = null

    fun build(): GradleInitScriptParameters {
      return GradleInitScriptParametersImpl(configuration,
                                            module,
                                            workingDirectory,
                                            params,
                                            definitions,
                                            gradleTaskPath,
                                            runAppTaskName,
                                            mainClass,
                                            javaExePath,
                                            sourceSetName,
                                            javaModuleName
      )
    }

    fun withWorkingDirectory(workingDirectory: String?): GradleInitScriptParametersBuilder {
      this.workingDirectory = workingDirectory
      return this
    }

    fun withParams(params: String): GradleInitScriptParametersBuilder {
      this.params = params
      return this
    }

    fun withDefinitions(definitions: String): GradleInitScriptParametersBuilder {
      this.definitions = definitions
      return this
    }

    fun withGradleTaskPath(gradleTaskPath: String): GradleInitScriptParametersBuilder {
      this.gradleTaskPath = gradleTaskPath
      return this
    }

    fun withRunAppTaskName(runAppTaskName: String): GradleInitScriptParametersBuilder {
      this.runAppTaskName = runAppTaskName
      return this
    }

    fun withMainClass(mainClass: String): GradleInitScriptParametersBuilder {
      this.mainClass = mainClass
      return this
    }

    fun withJavaModuleName(javaModuleName: String?): GradleInitScriptParametersBuilder {
      this.javaModuleName = javaModuleName
      return this
    }

    fun withJavaExePath(javaExePath: String): GradleInitScriptParametersBuilder {
      this.javaExePath = javaExePath
      return this
    }

    fun withSourceSetName(sourceSetName: String): GradleInitScriptParametersBuilder {
      this.sourceSetName = sourceSetName
      return this
    }
  }

  private class GradleInitScriptParametersImpl(
    override val configuration: JavaRunConfigurationBase,
    override val module: Module,
    override val workingDirectory: String?,
    override val params: String,
    override val definitions: String,
    override val gradleTaskPath: String,
    override val runAppTaskName: String,
    override val mainClass: String,
    override val javaExePath: String,
    override val sourceSetName: String,
    override val javaModuleName: String?
  ) : GradleInitScriptParameters
}