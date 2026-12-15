// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.uv.sdk.configuration

import com.jetbrains.python.sdk.configuration.suggestToolInstallationFor
import com.intellij.python.pytools.backend.PyTool
import com.jetbrains.python.sdk.configuration.nativeHomeOf
import com.intellij.python.sdk.backend.resolveHomeEnvRef
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.pyproject.PY_PROJECT_TOML
import com.intellij.python.pyproject.PyProjectToml
import com.intellij.python.pyproject.safeGet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.tuweni.toml.TomlTable
import com.intellij.python.pytools.backend.PyExecutableCache
import com.intellij.python.uv.backend.UvPyTool
import com.intellij.python.uv.backend.PyUvBundle
import com.jetbrains.python.PythonBinary
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.eelDescriptor
import com.jetbrains.python.project.project
import com.jetbrains.python.sdk.configuration.CreateInterpreterInfo
import com.jetbrains.python.sdk.configuration.EnvCheckerResult
import com.jetbrains.python.sdk.configuration.PyProjectSdkConfigurationExtension
import com.jetbrains.python.sdk.configuration.prepareSdkCreator
import com.jetbrains.python.uv.findUvLock
import java.nio.file.Path

internal class PyUvSdkConfiguration : PyProjectSdkConfigurationExtension {
  override val tool: PyTool get() = UvPyTool.getInstance()
  override val potentialDependencyFiles: Set<String> = setOf(PY_PROJECT_TOML)

  override suspend fun isExclusiveFor(pyProject: PyProject): Boolean = uvOwnsSetupOf(pyProject)

  override suspend fun checkEnvironmentAndPrepareSdkCreator(pyProject: PyProject, venvs: List<PythonBinary>): CreateInterpreterInfo? =
    prepareSdkCreator(
      { checkManageableUvEnvWithUvLock(pyProject, venvs) }
    ) { envExists -> { createUvSdk(pyProject, venvs, envExists) } }

  private suspend fun checkManageableUvEnvWithUvLock(pyProject: PyProject, venvs: List<PythonBinary>): EnvCheckerResult {
    val baseCheckResult = checkManageableUvEnvBase(pyProject, venvs)
    return when (baseCheckResult) {
      is EnvCheckerResult.EnvFound, is EnvCheckerResult.SuggestToolInstallation -> baseCheckResult
      is EnvCheckerResult.EnvNotFound -> if (declaresUv(pyProject)) baseCheckResult else EnvCheckerResult.CannotConfigure
      is EnvCheckerResult.CannotConfigure -> if (declaresUv(pyProject)) {
        // uv was just installed; drop the detection cache so the next lookup finds it (don't persist).
        val pathPersister: (Path) -> Unit = { _ ->
          PyExecutableCache.getInstance().invalidate(pyProject.eelDescriptor, UvPyTool.getInstance())
        }
        val toolName = "uv"
        EnvCheckerResult.SuggestToolInstallation(
          toolToInstall = toolName,
          pathPersister = pathPersister,
          intentionName = PyUvBundle.message("sdk.create.custom.venv.install.fix.title", toolName)
        )
      } else baseCheckResult
    }
  }

  /**
   * Whether the files alone say this is a uv project, with no uv installed to ask.
   *
   * A `uv.lock` says so. So does a declared uv workspace: `[tool.uv.workspace]` names the member, and uv manages it
   * whether or not the workspace has been synchronized yet. Read from the lock alone, a workspace nobody had synced
   * offered no uv option at all, so on a machine without uv another tool's option was offered for it instead.
   * A `[tool.uv]` table says so too, for a new project that has no lock yet.
   */
  private suspend fun declaresUv(pyProject: PyProject): Boolean =
    findUvLock(pyProject) != null || uvOwnsSetupOf(pyProject) || pyProject.pyProjectUvTable() != null

  /**
   * The `[tool.uv]` table of the `pyproject.toml` of [this], or `null` when the file or the table is not there.
   * [PyProjectToml.parseCached] gives no table for a file without a `[project]` table.
   */
  private suspend fun PyProject.pyProjectUvTable(): TomlTable? {
    val pyProjectToml = withContext(Dispatchers.IO) { PyProjectToml.findPyProjectTomlFile(this@pyProjectUvTable) } ?: return null
    val parsed = PyProjectToml.parseCached(project, pyProjectToml.virtualFile) ?: return null
    return parsed.toml.safeGet<TomlTable>("tool.uv", unquotedDottedKey = true).successOrNull
  }

  /** A uv environment that the entry places at its home, see [resolveHomeEnvRef]. A home that is there gives nothing. */
  override suspend fun prepareSdkCreatorFor(pyProject: PyProject, key: PythonInterpreterKey): CreateInterpreterInfo? {
    if (key.ref.manager != UvPyTool.getInstance().fusId) return null
    // A machine without the tool gets the offer to install it.
    suggestToolInstallationFor(pyProject, key.ref)?.let { return it }
    val home = nativeHomeOf(key) ?: return null
    return prepareSdkCreator(
      { EnvCheckerResult.EnvNotFound(PyUvBundle.message("sdk.recreate.uv.environment", home.fileName)) }
    ) { { createUvSdk(pyProject, emptyList(), envExists = false, venvPath = home) } }
  }
}
