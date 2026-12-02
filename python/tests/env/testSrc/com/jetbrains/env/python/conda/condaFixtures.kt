// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.conda

import com.charleskorn.kaml.Yaml
import com.charleskorn.kaml.YamlConfiguration
import com.intellij.execution.target.FullPathOnTarget
import com.intellij.python.community.execService.BinOnEel
import com.intellij.python.community.execService.BinaryToExec
import com.intellij.python.junit5Tests.framework.winLockedFile.deleteCheckLocking
import com.intellij.python.test.env.conda.CondaPyEnvironment
import com.intellij.python.test.env.core.PyEnvironment
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.io.delete
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.sdk.add.v2.conda.getCondaVersion
import com.jetbrains.python.sdk.conda.execution.CondaExecutor
import com.jetbrains.python.sdk.flavors.conda.NewCondaEnvRequest
import com.jetbrains.python.sdk.flavors.conda.PyCondaCommand
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.serialization.Serializable
import org.opentest4j.TestAbortedException
import java.io.File
import java.nio.file.Path
import kotlin.io.path.isExecutable

/**
 * The conda executable [condaPath] of a conda environment of the env test framework.
 */
internal class LocalConda(val condaPath: Path) {
  val condaPathOnTarget: FullPathOnTarget get() = condaPath.toString()

  val condaCommand: PyCondaCommand get() = PyCondaCommand(condaPathOnTarget, null)

  fun getCondaBinaryToExec(): BinaryToExec = BinOnEel(Path.of(condaPathOnTarget))
}

/**
 * Gives the conda of this conda environment, for example of `pyEnvironmentFixture()` in a
 * [com.intellij.python.community.junit5Tests.framework.conda.PyEnvTestCaseWithConda] class.
 *
 * The test is skipped when the conda executable is not executable. The fixture fails when conda gives no version.
 */
internal fun TestFixture<PyEnvironment>.localCondaFixture(): TestFixture<LocalConda> = testFixture {
  val env = this@localCondaFixture.init()
  val condaEnv = env.unwrap<CondaPyEnvironment>() ?: error("No conda found")
  val condaPath = condaEnv.condaExecutable
  if (!condaPath.isExecutable()) {
    throw TestAbortedException("$condaPath is not executable")
  }
  BinOnEel(condaPath).getCondaVersion().getOrThrow()
  initialized(LocalConda(condaPath)) {}
}

/**
 * An environment file [yamlFilePath] for the env [envName]. This env does not exist, so `conda env create -f` must create it.
 */
internal class CondaYamlFile(val yamlFilePath: Path, val envName: String)

/**
 * Writes a [CondaYamlFile] with this conda, and deletes the file at the end of the test.
 *
 * The fixture exports a different env to get the file content, then writes the env name into the file and removes the `prefix`.
 * Thus `conda env create -f` never sees an existing directory, even if the delete of the exported env did not remove it.
 */
internal fun TestFixture<LocalConda>.condaYamlFileFixture(
  languageLevel: LanguageLevel = LanguageLevel.PYTHON39,
): TestFixture<CondaYamlFile> = testFixture {
  val conda = this@condaYamlFileFixture.init()
  val envName = Math.random().toString()
  val command = PyCondaCommand(conda.condaPathOnTarget, null, null)

  val sourceEnvName = Math.random().toString()
  val sourceEnvRequest = NewCondaEnvRequest.EmptyNamedEnv(languageLevel, sourceEnvName)
  PyCondaEnv.createEnv(command, sourceEnvRequest).getOrThrow()
  val exportedText = CondaExecutor.exportEnvironmentFile(command.asBinaryToExec(), PyCondaEnvIdentity.NamedEnv(sourceEnvName)).getOrThrow()
  (val prefix, val channels, val dependencies) = yaml.decodeFromString(CondaEnvYaml.serializer(), exportedText)
  checkNotNull(prefix) { "No prefix in the exported file: $exportedText" }

  val file = File.createTempFile("ijconda", ".yaml")
  file.writeText(yaml.encodeToString(CondaEnvYaml.serializer(),
                                     CondaEnvYaml(name = envName, channels = channels, dependencies = dependencies)))
  val yamlFilePath = file.toPath()

  // Clean up the source env: the test does not need it.
  deleteCheckLocking(Path.of(prefix))

  initialized(CondaYamlFile(yamlFilePath, envName)) {
    yamlFilePath.delete()
  }
}

/**
 * Does not write default values, so the file has no `prefix` when it is `null`.
 */
private val yaml = Yaml(configuration = YamlConfiguration(encodeDefaults = false))

/**
 * `conda env export` always writes [prefix]. Keep it `null` in a file for `conda env create`.
 */
@Serializable // TODO: Create KSerializer<Path> in the platform, use it instead of String for prefix
private data class CondaEnvYaml(
  val name: String,
  val prefix: String? = null,
  val channels: List<String>,
  val dependencies: List<String>,
)
