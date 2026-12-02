// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.conda

import com.intellij.execution.processTools.getResultStdoutStr
import com.intellij.execution.target.TargetProgressIndicator
import com.intellij.execution.target.TargetedCommandLineBuilder
import com.intellij.execution.target.local.LocalTargetEnvironmentRequest
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.eel.provider.localEel
import com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration
import com.intellij.python.junit5Tests.framework.env.pyEnvironmentFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.env.getPythonVersion
import com.jetbrains.python.conda.loadPythonCondaPath
import com.jetbrains.python.conda.savePythonCondaPath
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.flavors.conda.CondaEnvSdkFlavor
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest.EmptyNamedEnv
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest.LocalEnvByLocalEnvironmentFile
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvProvider
import com.jetbrains.python.sdk.flavors.conda.addCondaPythonToTargetCommandLine
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.Parameter
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@RequiresPyEnvConfiguration
@PyEnvTestCaseWithConda
@ParameterizedClass(name = "useLegacy={0}")
@MethodSource("data")
internal class PyCondaTest {

  private val languageLevel = LanguageLevel.PYTHON310

  private val condaFixture = pyEnvironmentFixture().localCondaFixture()

  private val yamlFileFixture = condaFixture.condaYamlFileFixture(languageLevel)

  private val conda by condaFixture

  private val yamlFile by yamlFileFixture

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

  @Test
  fun testBasePython(): Unit = timeoutRunBlocking(10.minutes) {
    val baseConda = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
      .first { (it.envIdentity as? PyCondaEnvIdentity.UnnamedEnv)?.isBase == true }
    val targetRequest = LocalTargetEnvironmentRequest()
    val commandLineBuilder = TargetedCommandLineBuilder(targetRequest)
    addCondaPythonToTargetCommandLine(commandLineBuilder, baseConda, null)
    commandLineBuilder.addParameter("-c")
    commandLineBuilder.addParameter("import conda; print(conda.CONDA_PACKAGE_ROOT)")
    val targetEnv = targetRequest.prepareEnvironment(TargetProgressIndicator.EMPTY)
    val condaPackageRoot = targetEnv.createProcess(commandLineBuilder.build())
      .getResultStdoutStr()
      .getOrThrow()
    Assertions.assertTrue(Path.of(condaPackageRoot).exists(), "Script should return path to conda packages")
  }

  @Test
  fun testLocalPathSaveLoad() {
    savePythonCondaPath(conda.condaPath)
    Assertions.assertEquals(conda.condaPath, loadPythonCondaPath(localEel.descriptor), "Incorrectly loaded path")
  }

  @Test
  fun testCondaCreateByYaml(): Unit = timeoutRunBlocking(5.minutes) {
    PyCondaEnv.createEnv(conda.condaCommand,
                         LocalEnvByLocalEnvironmentFile(yamlFile.yamlFilePath, emptyList())).getOrThrow()
    val condaEnv = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true)
      .getOrThrow().first { (it.envIdentity as? PyCondaEnvIdentity.NamedEnv)?.envName == yamlFile.envName }

    // Python version contains word "Python", LanguageLevel doesn't expect it
    val pythonVersion = getPythonVersion(condaEnv).trimStart { !it.isDigit() && it != '.' }
    Assertions.assertEquals(languageLevel, LanguageLevel.fromPythonVersion(pythonVersion), "Wrong python version installed")
  }

  @Test
  fun testCondaCreateEnv(): Unit = timeoutRunBlocking(5.minutes) {
    val envName = "myNewEnvForTests" + System.currentTimeMillis()
    PyCondaEnv.createEnv(conda.condaCommand,
                         EmptyNamedEnv(LanguageLevel.PYTHON39, envName)).getOrThrow()
    val envs = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
    Assertions.assertTrue(envs.any { (it.envIdentity as? PyCondaEnvIdentity.NamedEnv)?.envName == envName }, "Env $envName not found")
  }

  @Test
  fun testCondaListEnvs(): Unit = timeoutRunBlocking(10.minutes) {
    val condaEnvs = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
    Assertions.assertTrue(condaEnvs.isNotEmpty(), "No environments returned")

    var baseFound = false

    //Check first three, checking same for all envs may be too slow
    condaEnvs.take(3).forEach { condaEnv ->
      val version = getPythonVersion(condaEnv)
      Assertions.assertTrue(version.isNotBlank(), condaEnv.envIdentity.toString())
      println("${condaEnv.envIdentity}: $version")
    }

    for (condaEnv in condaEnvs) {
      if ((condaEnv.envIdentity as? PyCondaEnvIdentity.UnnamedEnv)?.isBase == true) {
        Assertions.assertFalse(baseFound, "More than one base environment")
        baseFound = true
      }
    }
    Assertions.assertTrue(baseFound, "No base conda found")
  }

  @Test
  fun testCondaListUnnamedEnvs(): Unit = timeoutRunBlocking(90.seconds) {
    // conda 25.11 and later do not give `envs_dirs` in `conda info --envs --json`: https://github.com/conda/conda/issues/16430
    // We use the high-level API, which supports old and new conda, and take the default envs dir `<base>/envs`.
    val basePrefix = PyCondaEnvProvider(100.minutes, 10.minutes).getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true)
      .getOrThrow()
      .firstNotNullOf { env ->
        when (val identity = env.envIdentity) {
          is PyCondaEnvIdentity.NamedEnv -> null
          is PyCondaEnvIdentity.UnnamedEnv -> identity.envPath.takeIf { identity.isBase }
        }
      }
    val envsDirs = Path.of(basePrefix).resolve("envs")
    val childDir = envsDirs.resolve("child")
    val childEnvPrefix = childDir.resolve("childEnv").toString()
    val siblingDir = envsDirs.resolveSibling("${envsDirs.fileName}Sibling")
    val siblingEnvPrefix = siblingDir.resolve("siblingEnv").toString()

    PyCondaEnv.createEnv(conda.condaCommand,
                         NewCondaEnvRequest.EmptyUnnamedEnv(LanguageLevel.PYTHON39, childEnvPrefix)).getOrThrow()
    PyCondaEnv.createEnv(conda.condaCommand,
                         NewCondaEnvRequest.EmptyUnnamedEnv(LanguageLevel.PYTHON39, siblingEnvPrefix)).getOrThrow()

    // Important to check that envIdentity is UnnamedEnv as this is testing to make sure that
    // getEnvs doesn't mistakenly return a NamedEnv for an environment that isn't a direct child of envsDirs
    val envs = PyCondaEnv.getEnvs(conda.getCondaBinaryToExec(), forceRefresh = true).getOrThrow()
      .map { it.envIdentity }
      .filterIsInstance<PyCondaEnvIdentity.UnnamedEnv>()
    Assertions.assertTrue(envs.any { it.envPath == childEnvPrefix }, "No child $childEnvPrefix in $envs")
    Assertions.assertTrue(envs.any { it.envPath == siblingEnvPrefix }, "No sibling $siblingEnvPrefix in $envs")
  }

  private suspend fun getPythonVersion(condaEnv: PyCondaEnv): String {
    val req = LocalTargetEnvironmentRequest()
    val commandLine = TargetedCommandLineBuilder(req).also { condaEnv.addCondaToTargetBuilder(it) }
    commandLine.addParameter("python")
    return getPythonVersion(commandLine, CondaEnvSdkFlavor, req) ?: error("No version for $condaEnv")
  }
}