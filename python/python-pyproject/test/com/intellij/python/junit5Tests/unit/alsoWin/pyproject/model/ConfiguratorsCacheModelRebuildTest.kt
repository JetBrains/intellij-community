// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject.model

import com.intellij.idea.TestFor
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.project.modules
import com.intellij.openapi.util.Disposer
import com.intellij.python.community.common.tools.ToolId
import com.intellij.python.junit5Tests.framework.PyDefaultTestApplication
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.Result
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProject.Companion.asPyProject
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.PyProjectTomlConfigurationExtension
import com.jetbrains.python.sdk.configuration.prepareSdkCreator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.time.Duration.Companion.seconds

private const val DECLARES_NO_TOOL = "declares-no-tool"
private const val DECLARES_HATCH = "declares-hatch"

/**
 * A rebuild of the `pyproject.toml` model drops the cached answers of the configurators for a module that gets other
 * tools. So the options that [PyProjectSdkConfigurationExtension.findAllSortedCached] gives come from the new
 * `pyproject.toml` at once, and not when the cache expires. The notification of a file without an interpreter reads
 * these options. A rebuild that keeps the tools of a module keeps its cached answers, so the tools do not run again.
 */
@TestFor(issues = ["PY-89606"])
@PyDefaultTestApplication
internal class ConfiguratorsCacheModelRebuildTest {

  private val f by pyProjectTomlSyncFixture()

  /**
   * Answers by the text of the `pyproject.toml`, so that an answer tells which file the probe read. [probes] counts the
   * probes of the module of the `pyproject.toml`.
   *
   * The automatic configuration that a rebuild starts can also probe the bystander modules of the fixture. They have no
   * `pyproject.toml`, so this gives them no answer and does not count them.
   */
  private class TomlReadingConfigurator : PyProjectSdkConfigurationExtension {
    val probes = AtomicInteger()
    override val toolId: ToolId = ToolId("toml-reading")
    override val potentialDependencyFiles: Set<String> = emptySet()

    override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo? {
      val tomlFile = pyProject.baseDir.resolve(PY_PROJECT_TOML)
      val toml = withContext(Dispatchers.IO) { if (tomlFile.exists()) tomlFile.readText() else null } ?: return null
      probes.incrementAndGet()
      val answer = if ("[tool.hatch." in toml) DECLARES_HATCH else DECLARES_NO_TOOL
      return prepareSdkCreator({ EnvCheckerResult.EnvNotFound(answer) }) { { Result.localizedError("never created") } }
    }

    override fun asPyProjectTomlSdkConfigurationExtension(): PyProjectTomlConfigurationExtension? = null
  }

  @Test
  fun `a rebuild after an edit of pyproject toml gives the options of the new file`(): Unit = timeoutRunBlocking(60.seconds) {
    edtWriteAction { f.root.writePyprojectToml("[project]\nname = \"rebuilt\"\nversion = \"0.1.0\"") }
    f.reloadProject()

    val disposable = Disposer.newDisposable()
    try {
      // Masked: the answers of real tools depend on the machine.
      ExtensionTestUtil.maskExtensions(PyProjectSdkConfigurationExtension.EP_NAME, listOf(TomlReadingConfigurator()), disposable)
      // The configuration that the rebuild starts can cache answers of the real tools before the mask.
      PyProjectSdkConfigurationExtension.invalidateCached(pyProject())
      assertThat(cachedAnswers()).containsExactly(DECLARES_NO_TOOL)

      edtWriteAction {
        f.root.writePyprojectToml("[project]\nname = \"rebuilt\"\nversion = \"0.1.0\"\n\n[tool.hatch.envs.default]\ndependencies = []")
      }
      f.reloadProject()

      assertThat(cachedAnswers())
        .describedAs("the cached options after the rebuild must come from the new pyproject.toml")
        .containsExactly(DECLARES_HATCH)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  @Test
  fun `a rebuild that keeps the tools keeps the cached options`(): Unit = timeoutRunBlocking(60.seconds) {
    edtWriteAction { f.root.writePyprojectToml("[project]\nname = \"rebuilt\"\nversion = \"0.1.0\"") }
    f.reloadProject()

    val disposable = Disposer.newDisposable()
    try {
      val configurator = TomlReadingConfigurator()
      // Masked: the answers of real tools depend on the machine.
      ExtensionTestUtil.maskExtensions(PyProjectSdkConfigurationExtension.EP_NAME, listOf(configurator), disposable)
      // The configuration that the rebuild starts can cache answers of the real tools before the mask.
      PyProjectSdkConfigurationExtension.invalidateCached(pyProject())
      assertThat(cachedAnswers()).containsExactly(DECLARES_NO_TOOL)
      // The configuration that the first rebuild starts can also probe before the invalidation, so the count can be 2.
      val probesBeforeRebuild = configurator.probes.get()

      edtWriteAction { f.root.writePyprojectToml("[project]\nname = \"rebuilt\"\nversion = \"0.2.0\"") }
      f.reloadProject()

      assertThat(cachedAnswers()).containsExactly(DECLARES_NO_TOOL)
      assertThat(configurator.probes.get())
        .describedAs("a rebuild that keeps the tools of the module must not probe the configurators again")
        .isEqualTo(probesBeforeRebuild)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private suspend fun pyProject(): PyProject =
    checkNotNull(f.project.modules.single { it.name == "rebuilt" }.asPyProject()) { "The module of pyproject.toml is not a Python project" }

  private suspend fun cachedAnswers(): List<String> =
    PyProjectSdkConfigurationExtension.findAllSortedCached(pyProject()).options.map { it.createSdkInfo.intentionName }
}
