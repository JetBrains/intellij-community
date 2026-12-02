// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.conda

import com.google.gson.Gson
import com.intellij.execution.processTools.getBareExecutionResult
import com.intellij.execution.target.TargetEnvironmentRequest
import com.intellij.execution.target.TargetProgressIndicator
import com.intellij.execution.target.TargetedCommandLineBuilder
import com.intellij.execution.target.local.LocalTargetEnvironment
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest
import com.intellij.execution.target.value.TargetEnvironmentFunction
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfoRt
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.openapi.util.registry.Registry
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.configureBuilderToRunPythonOnTarget
import com.intellij.python.sdk.backend.detectedHomePath
import com.intellij.python.sdk.backend.flavor
import com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.intellij.python.sdk.backend.targetEnvironmentRequest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.env.getPythonVersion
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.run.PythonScriptExecution
import com.jetbrains.python.run.buildTargetedCommandLine
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.conda.condaIdentityOf
import com.jetbrains.python.sdk.conda.createCondaSdkAlongWithNewEnv
import com.jetbrains.python.sdk.conda.createCondaSdkFromExistingEnvironment
import com.jetbrains.python.sdk.flavors.conda.CondaEnvSdkFlavor
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.Parameter
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Ensures conda SDK could be created
 */
@RequiresPyEnvConfiguration
@PyEnvTestCaseWithConda
@ParameterizedClass(name = "useLegacy={0}")
@MethodSource("data")
internal class PyCondaSdkTest {
  private val projectFixture = projectFixture()

  private val condaFixture = pyEnvironmentFixture().localCondaFixture()

  private val yamlFileFixture = condaFixture.condaYamlFileFixture()

  private val project by projectFixture

  private val conda by condaFixture

  private val yamlFile by yamlFileFixture

  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var disposable: Disposable

  @field:Parameter(0)
  var useLegacy: Boolean = false

  companion object {
    @JvmStatic
    fun data(): List<Boolean> = listOf(false, true)
  }

  @BeforeEach
  fun before() {
    Registry.get("use.python.for.local.conda").setValue(useLegacy, disposable)
    Logger.getInstance(PyCondaSdkTest::class.java).info("Legacy: $useLegacy")
  }

  private suspend fun createCondaEnv(): PyCondaEnv {
    val name = "condaForTests"
    PyCondaEnv.createEnv(conda.condaCommand, NewCondaEnvRequest.EmptyNamedEnv(LanguageLevel.PYTHON38, name)).getOrThrow()
    return PyCondaEnv(
      envIdentity = PyCondaEnvIdentity.NamedEnv(name),
      fullCondaPathOnTarget = conda.condaPathOnTarget,
    )
  }

  /**
   * When we create fresh local SDK on Windows, it must be patched with the conda activation env vars.
   */
  @Test
  fun testLocalActivationFix(): Unit = timeoutRunBlocking(10.minutes) {

    val script = File.createTempFile("junit", null, tempDir.toFile())
    script.writeText("""
  import os
  from json import JSONEncoder
  print(JSONEncoder().encode(dict(os.environ)))
    """.trimIndent())

    Assumptions.assumeTrue(SystemInfoRt.isWindows, "Windows only")
    val condaEnvs = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
    val baseEnv = condaEnvs.first { (it.envIdentity as? PyCondaEnvIdentity.UnnamedEnv)?.isBase == true }
    val nonBaseEnv = condaEnvs.firstOrNull { it.envIdentity is PyCondaEnvIdentity.NamedEnv } ?: createCondaEnv()

    for (condaEnv in arrayOf(nonBaseEnv, baseEnv)) {
      val condaInterpreter = conda.condaCommand.createCondaSdkFromExistingEnvironment(
        moduleOrProject = ModuleOrProject.ProjectOnly(project),
        condaIdentity = condaEnv.envIdentity,
        workingDirectory = project.basePath?.toNioPathOrNull()!!,
      ).getOrThrow()
      val request = LocalTargetEnvironmentRequest()
      val targetEnvironment = LocalTargetEnvironment(request)

      val commandLine = PythonScriptExecution().apply {
        pythonScriptPath = TargetEnvironmentFunction { script.path }
      }.buildTargetedCommandLine(targetEnvironment, condaInterpreter, emptyList())

      val sdkHomePath = Path.of(condaInterpreter.binaryPathString)
      val execResult = targetEnvironment.createProcess(commandLine).getBareExecutionResult()
      Assertions.assertTrue(execResult.stdErr.isEmpty(), "Error: ${execResult.stdErr.decodeToString()}")
      val envVarsAsJson = execResult.stdOut.decodeToString()

      val envVars = Gson().fromJson(envVarsAsJson, Map::class.java).map { it.key.toString() to it.value.toString() }.toMap()
      assertThat(envVars.keys).describedAs("Conda not activated?").contains("PATH")
      assertThat(envVars.keys).describedAs("Conda not activated?").contains("CONDA_PREFIX")
      val paths = envVars["PATH"]!!.split(File.pathSeparator).map { Path.of(it) }
      assertThat(paths).describedAs("No conda python in PATH").contains(sdkHomePath.parent)
      val binPath = Path.of(condaEnv.fullCondaPathOnTarget).parent.parent.resolve("Library").resolve("Bin")
      assertThat(paths).describedAs("No conda lib bin path in PATH").contains(binPath)
    }
  }

  @Test
  fun testExecuteCommandOnSdk(): Unit = timeoutRunBlocking(60.seconds) {
    val condaEnv = getOwnBaseEnv()
    val interpreter = conda.condaCommand.createCondaSdkFromExistingEnvironment(
      moduleOrProject = ModuleOrProject.ProjectOnly(project),
      condaIdentity = condaEnv.envIdentity,
      workingDirectory = project.basePath?.toNioPathOrNull()!!,
    ).getOrThrow()
    val request = LocalTargetEnvironmentRequest()

    repeat(10) { // To measure time to compare legacy and local
      val version = pythonVersionOf(interpreter, request)
      Assertions.assertNotNull(version, "No version returned")
    }
  }

  @Test
  fun createSdkByFile(): Unit = timeoutRunBlocking(120.seconds) {
    val newCondaInfo = NewCondaEnvRequest.LocalEnvByLocalEnvironmentFile(yamlFile.yamlFilePath, emptyList())
    val interpreter = conda.condaCommand.createCondaSdkAlongWithNewEnv(
      ModuleOrProject.ProjectOnly(project),
      newCondaInfo,
      project.basePath?.toNioPathOrNull()!!,
    ).getOrThrow()
    // The ref of a conda interpreter names its environment.
    val namedEnv = condaIdentityOf(interpreter.ref.env.envRef) as PyCondaEnvIdentity.NamedEnv
    Assertions.assertEquals(yamlFile.envName, namedEnv.envName, "Wrong env name")
    ensureHomePathCorrect(interpreter)
  }

  @Test
  fun testCreateFromExisting(): Unit = timeoutRunBlocking(10.minutes) {
    val env = getOwnBaseEnv()
    val interpreter = conda.condaCommand.createCondaSdkFromExistingEnvironment(
      moduleOrProject = ModuleOrProject.ProjectOnly(project),
      condaIdentity = env.envIdentity,
      workingDirectory = project.basePath?.toNioPathOrNull()!!,
    ).getOrThrow()

    Assertions.assertEquals(CondaEnvSdkFlavor, interpreter.flavor)
    Assertions.assertTrue(pythonVersionOf(interpreter, LocalTargetEnvironmentRequest())?.isNotBlank() == true, env.toString())

    Assertions.assertTrue(Files.isExecutable(Path.of(interpreter.binaryPathString)), "Bad home path")
    ensureHomePathCorrect(interpreter)
    // The base env has no name: conda names it by its directory, which is the home of the environment.
    Assertions.assertEquals(Path.of(env.envIdentity.userReadableName), interpreter.detectedHomePath, "Wrong environment")
  }

  /**
   * Returns the base env of the conda under test.
   * The env list can also contain envs of other conda installations on the machine (from `~/.conda/environments.txt`),
   * so do not take the first env from the list.
   */
  private suspend fun getOwnBaseEnv(): PyCondaEnv =
    PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
      .first {
        when (val identity = it.envIdentity) {
          is PyCondaEnvIdentity.NamedEnv -> false
          is PyCondaEnvIdentity.UnnamedEnv -> identity.isBase
        }
      }

  /** The version that the Python of [interpreter] prints, run in [request]. */
  private suspend fun pythonVersionOf(interpreter: PythonInterpreter, request: TargetEnvironmentRequest): String? {
    val commandLineBuilder = TargetedCommandLineBuilder(request)
    withContext(Dispatchers.IO) { interpreter.configureBuilderToRunPythonOnTarget(commandLineBuilder) }
    return getPythonVersion(commandLineBuilder, interpreter.flavor, request)
  }

  /** Checks that the binary of [interpreter] is the `sys.executable` that its Python reports. */
  private suspend fun ensureHomePathCorrect(interpreter: PythonInterpreter) {
    val request = interpreter.targetEnvironmentRequest().targetEnvironmentRequest
    val commandLineBuilder = TargetedCommandLineBuilder(request)
    val output = withContext(Dispatchers.IO) {
      interpreter.configureBuilderToRunPythonOnTarget(commandLineBuilder)
      commandLineBuilder.addParameter("-c")
      commandLineBuilder.addParameter("import sys; print(sys.executable)")
      request.prepareEnvironment(TargetProgressIndicator.EMPTY).createProcess(commandLineBuilder.build()).getBareExecutionResult()
    }
    Assertions.assertEquals(0, output.exitCode, output.stdErr.decodeToString())
    Assertions.assertEquals(Path.of(interpreter.binaryPathString), Path.of(output.stdOut.decodeToString().trim()), "Wrong home path")
  }
}