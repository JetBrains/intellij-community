// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk.pipenv

import com.intellij.python.community.impl.pipenv.PipEnvPyTool
import com.intellij.python.community.impl.pipenv.common.icons.PythonCommunityImplPipenvCommonIcons
import com.intellij.python.sdk.backend.fileName
import com.intellij.python.sdk.backend.resolvePythonHome
import com.jetbrains.python.PyInternalExecApi
import com.jetbrains.python.getOrNull
import com.jetbrains.python.sdk.add.v2.FileSystem
import com.jetbrains.python.sdk.add.v2.PathHolder
import com.jetbrains.python.sdk.flavors.CPythonSdkFlavor
import com.jetbrains.python.sdk.flavors.PyFlavorData
import com.jetbrains.python.sdk.flavors.PythonFlavorProvider
import com.jetbrains.python.venvReader.VirtualEnvReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.swing.Icon
import kotlin.io.path.exists


@PyInternalExecApi
internal object PyPipEnvSdkFlavor : CPythonSdkFlavor<PyFlavorData.Empty>() {
  override fun getIcon(): Icon = PythonCommunityImplPipenvCommonIcons.Pipenv
  override fun getFlavorDataClass(): Class<PyFlavorData.Empty> = PyFlavorData.Empty::class.java
  override fun getManagerId(): String = PipEnvPyTool.getInstance().fusId.value

  /** Pipenv names an environment outside the project by a fixed token, see [pipenvEnvRefOf]. */
  override fun toolEnvRefOf(pythonBinary: PathHolder, data: PyFlavorData.Empty): String? = pipenvEnvRefOf(pythonBinary)

  override fun isValidSdkPath(pythonBinaryPath: Path): Boolean = false
}

/**
 * The env ref of the one pipenv environment of a project when it is outside the project. `pipenv --venv` resolves it,
 * see [pipenvEnvRootOf]. The folder of such an environment has a hash of the project path in its name, so no path
 * names it on another machine or after a move.
 */
const val PIPENV_DEFAULT_ENV_REF: String = "default"

/**
 * The env ref of the local pipenv environment whose interpreter is [pythonBinary]: [PIPENV_DEFAULT_ENV_REF] for an
 * environment outside the project. `null` for an in-project `.venv`, which its relative path names, and for a binary
 * on a target, which its path names.
 */
fun pipenvEnvRefOf(pythonBinary: PathHolder): String? = when (pythonBinary) {
  is PathHolder.Eel -> PIPENV_DEFAULT_ENV_REF.takeUnless {
    pythonBinary.resolvePythonHome().fileName == VirtualEnvReader.DEFAULT_VIRTUALENV_DIRNAME
  }
  is PathHolder.Target -> null
}

/**
 * The root of the pipenv environment of the project in [projectDir], on the machine of [fileSystem], or `null` when
 * the project has none yet.
 *
 * The `Pipfile` check comes first and is not an optimization. Pipenv searches the parent directories for a `Pipfile`,
 * so in a project without one it can answer with an unrelated environment of a directory above, the user's home
 * included.
 */
suspend fun <P : PathHolder> pipenvEnvRootOf(fileSystem: FileSystem<P>, projectDir: Path): P? {
  if (!withContext(Dispatchers.IO) { projectDir.resolve(PIP_FILE).exists() }) return null
  // `pipenv --venv` exits non-zero when the project has no environment, which arrives here as a null.
  val stdout = runPipEnv(fileSystem = fileSystem, dirPath = projectDir, "--venv").getOrNull() ?: return null
  val path = stdout.trim().takeIf { it.isNotBlank() } ?: return null
  // Parsed by the file system of the machine, so a remote path keeps its own syntax.
  return fileSystem.parsePath(path).getOrNull()
}


internal class PyPipEnvSdkFlavorProvider : PythonFlavorProvider {
  override fun getFlavor(): PyPipEnvSdkFlavor = PyPipEnvSdkFlavor
}
