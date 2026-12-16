// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.test.env.junit5.conda

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.python.community.impl.conda.CondaPyTool
import com.intellij.python.community.junit5Tests.framework.conda.CondaEnv
import com.intellij.python.pytools.backend.getCustomExecutablePath
import com.intellij.python.pytools.backend.setCustomExecutablePath
import com.intellij.python.test.env.conda.CondaPyEnvironment
import com.intellij.python.test.env.junit5.RunOnEnvironmentsExtension
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import kotlinx.coroutines.runBlocking
import org.jetbrains.annotations.ApiStatus.Internal
import org.junit.jupiter.api.extension.AfterAllCallback
import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeAllCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext
import org.junit.jupiter.api.extension.ParameterContext
import org.junit.jupiter.api.extension.ParameterResolver
import java.nio.file.Path

/**
 * Extension that provides [PyCondaEnv] parameter annotated with [CondaEnv].
 * Retrieves the Conda environment initialized by [RunOnEnvironmentsExtension] with conda tags.
 *
 * The conda of the environment is the conda of the machine during each test. The custom conda path is an application
 * setting, so the extension restores the previous one after each test and after the class. The restore also drops a
 * path that the code under test saved.
 */
@Internal
internal class CondaPythonEnvExtension : ParameterResolver, BeforeAllCallback, AfterAllCallback, BeforeEachCallback, AfterEachCallback {

  override fun beforeAll(context: ExtensionContext) {
    rememberCondaPath(context)
  }

  override fun afterAll(context: ExtensionContext) {
    restoreCondaPath(context)
  }

  override fun beforeEach(context: ExtensionContext) {
    val conda = rememberCondaPath(context)
    CondaPyTool.getInstance().setCustomExecutablePath(conda.getEelDescriptor(), conda)
  }

  override fun afterEach(context: ExtensionContext) {
    restoreCondaPath(context)
  }

  override fun supportsParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): Boolean {
    return parameterContext.parameter.type == PyCondaEnv::class.java &&
           parameterContext.parameter.isAnnotationPresent(CondaEnv::class.java)
  }

  override fun resolveParameter(parameterContext: ParameterContext, extensionContext: ExtensionContext): PyCondaEnv {
    val condaEnv = condaOf(extensionContext)

    return runBlocking {
      PyCondaEnv(
        envIdentity = PyCondaEnvIdentity.UnnamedEnv(condaEnv.envPath, isBase = false),
        fullCondaPathOnTarget = condaEnv.condaExecutable.toString()
      )
    }
  }

  /** Remembers the custom conda path of the machine of the conda of [context] in the store of [context], and gives that conda. */
  private fun rememberCondaPath(context: ExtensionContext): Path {
    val conda = condaOf(context).condaExecutable
    val machine = conda.getEelDescriptor()
    context.getStore(NAMESPACE).put(PREVIOUS_CONDA_PATH, PreviousCondaPath(machine, CondaPyTool.getInstance().getCustomExecutablePath(machine)))
    return conda
  }

  private fun restoreCondaPath(context: ExtensionContext) {
    val previous = context.getStore(NAMESPACE).remove(PREVIOUS_CONDA_PATH, PreviousCondaPath::class.java) ?: return
    CondaPyTool.getInstance().setCustomExecutablePath(previous.machine, previous.path)
  }

  private fun condaOf(context: ExtensionContext): CondaPyEnvironment {
    val pyEnv = RunOnEnvironmentsExtension.getPythonEnvironment(context)
    return pyEnv.unwrap<CondaPyEnvironment>()
           ?: throw IllegalStateException(
             "Environment is not a Conda environment (actual type: ${pyEnv::class.qualifiedName}). " +
             "Make sure @PyEnvTestCaseWithConda or @PyEnvTestCase(tags=[\"conda\"]) is used."
           )
  }

  private class PreviousCondaPath(val machine: EelDescriptor, val path: Path?)

  private companion object {
    val NAMESPACE: ExtensionContext.Namespace = ExtensionContext.Namespace.create(CondaPythonEnvExtension::class.java)
    const val PREVIOUS_CONDA_PATH = "previousCondaPath"
  }
}