// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.conda

import com.intellij.platform.eel.provider.asPathOnEel
import com.intellij.platform.eel.provider.utils.EelPathUtils
import com.intellij.platform.testFramework.junit5.eel.params.api.DockerTest
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.platform.testFramework.junit5.eel.params.api.TestApplicationWithEel
import com.intellij.python.community.execService.Args
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.ExecService
import com.intellij.python.community.execService.execGetStdout
import com.intellij.python.sdk.backend.ShellActivation
import com.intellij.python.sdk.backend.binaryPathString
import com.intellij.python.sdk.backend.detectPythonEnvironment
import com.intellij.python.sdk.backend.removeTestInterpreterFromOpenProjects
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.ModuleOrProject
import com.jetbrains.python.sdk.ShellType
import com.jetbrains.python.sdk.conda.createCondaSdkFromExistingEnvironment
import com.jetbrains.python.sdk.conda.execution.CondaExecutor
import com.jetbrains.python.sdk.flavors.conda.PyCondaCommand
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.params.ParameterizedClass
import org.opentest4j.TestAbortedException
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.pathString
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * conda runs on the Eel machine of the env, so each path that it reads must be a path of that machine. The IDE keeps
 * such a path in its own form, for example `/$devcontainer.ij/640f83a34df0@/opt/conda` for a dev container, and conda
 * in the container cannot open it (PY-94613).
 *
 * The image has conda in `/opt/conda`.
 */
@Subsystems.Interpreters
@Components.Conda
@Layers.Functional
@ParameterizedClass
@TestApplicationWithEel(osesMayNotHaveRemoteEels = [OS.WINDOWS, OS.MAC, OS.LINUX])
@DockerTest(mandatory = false, image = "continuumio/miniconda3")
internal class CondaPathsOnEelTest(private val eelHolder: EelHolder) {
  private val tempDirFixture = tempPathFixture()
  private val projectFixture = projectFixture()

  @BeforeEach
  fun skipEelsWithoutTheImage() {
    when (val type = eelHolder.type) {
      EelType.Docker -> Unit
      EelType.Local, EelType.Wsl, EelType.Ssh -> throw TestAbortedException("$type has no conda in /opt/conda")
    }
  }

  /**
   * conda gives the Python binary of the env as a path of its own machine, `/opt/conda/bin/python`. The interpreter
   * must be that file in the container. Read as a path of the IDE, it was a local path that does not exist, and the
   * widget reported "Environment '\opt\conda\bin\python' not found".
   */
  @Test
  fun `interpreter of a conda env in the container is the Python of the container`(): Unit = timeoutRunBlocking(5.minutes) {
    val conda = PyCondaCommand(pathInContainer("/opt/conda/bin/conda").pathString, targetConfig = null)
    val interpreter = conda.createCondaSdkFromExistingEnvironment(
      ModuleOrProject.ProjectOnly(projectFixture.get()),
      PyCondaEnvIdentity.UnnamedEnv("/opt/conda", isBase = true),
      tempDirFixture.get(),
    ).orThrow()
    try {
      assertEquals(pathInContainer("/opt/conda/bin/python"), Path.of(interpreter.binaryPathString))
    }
    finally {
      removeTestInterpreterFromOpenProjects(interpreter)
    }
  }

  @Test
  fun `conda in the container reads an environment file in the container`(): Unit = timeoutRunBlocking(10.minutes) {
    val envName = "py94613_${System.nanoTime()}"
    val environmentYaml = tempDirFixture.get().resolve("environment.yml")
    withContext(Dispatchers.IO) {
      environmentYaml.writeText("name: $envName\ndependencies: []\n")
    }
    val conda = BinOnEel(pathInContainer("/opt/conda/bin/conda"))

    CondaExecutor.createFileEnv(conda, environmentYaml).orThrow()
    val envDir = pathInContainer("/opt/conda/envs/$envName")
    assertTrue(withContext(Dispatchers.IO) { envDir.resolve("conda-meta").isDirectory() }, "conda did not create $envDir")

    CondaExecutor.updateFromEnvironmentFile(conda, environmentYaml, PyCondaEnvIdentity.NamedEnv(envName)).orThrow()
  }

  /**
   * The terminal of the container sources the activation script with its arguments, see `PyVirtualEnvTerminalCustomizer`.
   * The test sources them the same way in the shell of the container.
   *
   * The env is not the base env: the image already sets `CONDA_PREFIX` to the base env, so an activation that fails
   * would leave the base prefix and look correct. For conda, a directory with `conda-meta/history` is an env, so the env
   * is such a directory with a link to the Python of the base env, and nothing is downloaded.
   *
   * The shell is bash, as in the terminal: `dash`, the `sh` of the image, does not give arguments to a sourced script.
   */
  @Test
  fun `activation of a conda env in the container gets the prefix of the container`(): Unit = timeoutRunBlocking(5.minutes) {
    val envDir = tempDirFixture.get().resolve("env")
    val envPrefix = envDir.asPathOnEel()
    bashInContainer("mkdir -p '$envPrefix/conda-meta' '$envPrefix/bin' && touch '$envPrefix/conda-meta/history' && " +
                    "ln -s /opt/conda/bin/python '$envPrefix/bin/python'")

    val environment = withContext(Dispatchers.IO) { envDir.resolve("bin/python").detectPythonEnvironment() }.orThrow()
    val activation = when (val activation = environment.activationScript(ShellType.BASH)) {
      is ShellActivation.SourceScript -> activation
      is ShellActivation.Snippet, null -> fail("No activation script for $environment: $activation")
    }
    val script = activation.scriptPath.asPathOnEel()
    val args = activation.args.orEmpty().joinToString(" ") { "'$it'" }
    val activatedPrefix = bashInContainer(". '$script' $args && printf %s \"\$CONDA_PREFIX\"")

    assertEquals(envPrefix, activatedPrefix, "Wrong activation by $script $args")
  }

  private suspend fun bashInContainer(command: String): String =
    ExecService().execGetStdout(eelHolder.eel, "bash", Args("-c", command)).orThrow()

  private fun pathInContainer(path: String): Path = EelPathUtils.getNioPath(path, eelHolder.eel.descriptor)
}
