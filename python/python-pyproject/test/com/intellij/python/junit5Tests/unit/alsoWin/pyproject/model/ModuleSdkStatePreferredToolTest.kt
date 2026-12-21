// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject.model

import com.jetbrains.python.project.pyProject
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.project.modules
import com.intellij.openapi.util.Disposer
import com.intellij.python.pytools.backend.PyTool
import com.jetbrains.python.packaging.PyPackageName
import com.intellij.python.junit5Tests.framework.PyDefaultTestApplication
import com.intellij.python.pyproject.model.api.ModuleSdkState
import com.intellij.python.pyproject.model.api.SdkForModuleConfigInstruction
import com.intellij.python.pyproject.model.api.getModuleSdkState
import com.intellij.python.pyproject.model.internal.SuggestedSdk
import com.intellij.python.pyproject.model.internal.suggestSdk
import com.intellij.python.pyproject.model.internal.workspaceBridge.PY_PROJECT_MODEL_OWNS_MODULES_KEY
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKeyAppLevel
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.Result
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.prepareSdkCreator
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import kotlin.time.Duration.Companion.seconds


private const val OTHER_TOOL = "other-tool"
private const val DECLARED_TOOL = "declared-tool"

/**
 * Each configurator answers by its own evidence, and [getModuleSdkState] asks each one once. When no answer has an
 * existing environment, the answer of a tool that the `pyproject.toml` names comes first, also when another
 * configurator comes earlier on the extension point.
 */
internal abstract class ModuleSdkStatePreferredToolTest {

  private val f by pyProjectTomlSyncFixture()

  /**
   * Answers with an environment to create, named [intentionName]. Not an `ExistingEnv`: an existing environment comes
   * first whatever the toml names, so the test would pass for the wrong reason.
   */
  private class AnsweringConfigurator(override val tool: PyTool, private val intentionName: String) : PyProjectSdkConfigurationExtension {
    override val potentialDependencyFiles: Set<String> = emptySet()

    override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo? =
      prepareSdkCreator({ EnvCheckerResult.EnvNotFound(intentionName) }) { { Result.localizedError("never created") } }
  }

  /** A tool whose `fusId` is [name]. Only the `fusId` matters here. */
  private fun fakeTool(name: String): PyTool = object : PyTool {
    override val packageName: PyPackageName = PyPackageName.from(name)
  }

  @Test
  fun `the answer of the tool that the toml names comes first`(): Unit = timeoutRunBlocking(60.seconds) {
    // `[tool.poetry]` makes the module tool-managed, so the tool is in `preferTools`.
    edtWriteAction {
      f.root.writePyprojectToml("""
        [project]
        name = "preferred"
        version = "0.1.0"

        [tool.poetry]
        name = "preferred"
        version = "0.1.0"
      """.trimIndent())
    }
    f.reloadProject()

    val module = f.project.modules.single { it.name == "preferred" }
    val declaredTool = when (val suggested = module.pyProject?.suggestSdk()) {
      is SuggestedSdk.PyProjectIndependent -> suggested.preferTools.single()
      is SuggestedSdk.SameAs, null ->
        fail("the toml declares a tool, so the module must be pyproject-managed, got $suggested")
    }

    val other = AnsweringConfigurator(fakeTool("other"), OTHER_TOOL)
    val declared = AnsweringConfigurator(fakeTool(declaredTool.value), DECLARED_TOOL)
    val disposable = Disposer.newDisposable()
    try {
      // The other tool comes first on the point, so only the toml can put the declared tool first.
      ExtensionTestUtil.maskExtensions(PyProjectSdkConfigurationExtension.EP_NAME, listOf(other, declared), disposable)

      // `fresh` skips the shared cache, whose contents depend on what asked before this test.
      val state = checkNotNull(module.asPyProject()).getModuleSdkState(fresh = true)

      val answer = when (state) {
        is ModuleSdkState.HasSdk -> fail("the module should have no SDK yet, got ${state.interpreter}")
        is ModuleSdkState.Unavailable -> fail("the module names no interpreter, got ${state.key}")
        is ModuleSdkState.NoSdk -> when (val instruction = state.sdkConfigInstruction) {
          is SdkForModuleConfigInstruction.CreateSdkInfoWrapper -> instruction.createSdkInfoWithTool
          is SdkForModuleConfigInstruction.SameAs, null ->
            fail("the configurators answered, so the instruction should wrap an answer, got $instruction")
        }
      }
      assertThat(answer.configurator).isSameAs(declared)
      assertThat(answer.createSdkInfo.intentionName).isEqualTo(DECLARED_TOOL)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}

@PyDefaultTestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "true")
@Subsystems.IDE
@Layers.Functional
internal class ModuleSdkStatePreferredToolOwningTest : ModuleSdkStatePreferredToolTest()

@PyDefaultTestApplication
@RegistryKeyAppLevel(key = PY_PROJECT_MODEL_OWNS_MODULES_KEY, value = "false")
@Subsystems.IDE
@Layers.Functional
internal class ModuleSdkStatePreferredToolKeepingTest : ModuleSdkStatePreferredToolTest()
