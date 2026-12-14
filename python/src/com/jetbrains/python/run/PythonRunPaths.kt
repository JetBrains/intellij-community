// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PythonRunPaths")

package com.jetbrains.python.run

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.RuntimeConfigurationError
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.path.EelPathException
import com.intellij.platform.eel.provider.equalsMayBeUsingMachine
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.eel.provider.utils.Path
import com.intellij.python.sdk.backend.PySdkBundle
import com.jetbrains.python.PyBundle
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.target.PyTargetAwareAdditionalData
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * Parses [raw], a path of a run configuration, on the machine of the interpreter of [sdk]. So `/tmp/x.py` of a WSL or
 * a dev container interpreter names the file in that environment, also on a Windows host.
 *
 * A relative path stays relative: the process resolves it against its working directory. A target SDK maps the host
 * paths with its path mappings, so its paths stay host paths, as do the paths without an SDK.
 * The result is a failure for a string that is no path there.
 */
@ApiStatus.Internal
fun parseRunPath(raw: String, sdk: Sdk?): PyResult<Path> {
  val eel = sdk?.eelOfHomeOrNull() ?: return parseHostPath(raw)
  return parseRunPathOnEel(raw, eel)
}

/**
 * Reports a failure of [parseRunPath] as an error of the run configuration. The platform checks the run configuration
 * before each run, so the user sees the message before the run starts.
 */
@ApiStatus.Internal
@Throws(RuntimeConfigurationError::class)
fun checkRunPath(raw: String, sdk: Sdk?) {
  parseRunPath(raw, sdk).orThrow { RuntimeConfigurationError(it.message) }
}

/**
 * [parseRunPath] for a run. [checkRunPath] reports a failure before the run, so a failure here throws
 * [ExecutionException], which stops the run with the message.
 */
@ApiStatus.Internal
fun parseRunPathForRun(raw: String, sdk: Sdk?): Path =
  parseRunPath(raw, sdk).orThrow { ExecutionException(it.message) }

/** [parseRunPath] for an SDK whose interpreter runs on [eel]. */
@ApiStatus.Internal
@VisibleForTesting
fun parseRunPathOnEel(raw: String, eel: EelDescriptor): PyResult<Path> {
  parsePathOnEel(raw, eel)?.let { return PyResult.success(it) }
  relativePathOrNull(raw)?.let { return PyResult.success(it) }
  return PyResult.localizedError(PyBundle.message("runcfg.error.path.not.on.eel", raw, eel.name))
}

private fun relativePathOrNull(raw: String): Path? =
  try {
    Path.of(raw).takeUnless { it.isAbsolute }
  }
  catch (_: InvalidPathException) {
    null
  }

private fun parseHostPath(raw: String): PyResult<Path> =
  try {
    PyResult.success(Path.of(raw))
  }
  catch (_: InvalidPathException) {
    PyResult.localizedError(PySdkBundle.message("path.validation.invalid", raw))
  }

/**
 * The eel where the interpreter of this SDK runs, as `asBinToExecute` decides it: the eel of the home path. A target SDK
 * and an SDK without Python data have none. This reads only the SDK, so a run configuration check can call it on the EDT.
 */
private fun Sdk.eelOfHomeOrNull(): EelDescriptor? {
  val data = sdkAdditionalData
  if (data !is PythonSdkAdditionalData || data is PyTargetAwareAdditionalData) return null
  val home = homePath ?: return null
  return try {
    Path.of(home).getEelDescriptor()
  }
  catch (_: InvalidPathException) {
    null
  }
}

/**
 * Parses [raw], a path that the user typed, on [eel]. A path of [eel] in the IDE form (`\\wsl.localhost\Ubuntu\home`)
 * stays as it is. Any other string is a path on [eel], so `/home` of a WSL eel gives `\\wsl.localhost\Ubuntu\home` also
 * on a Windows host. Returns `null` when [raw] is no path in either form, such as a relative path on a remote eel.
 */
@ApiStatus.Internal
fun parsePathOnEel(raw: String, eel: EelDescriptor): Path? {
  val idePath = try {
    Path.of(raw)
  }
  catch (_: InvalidPathException) {
    null
  }
  if (idePath != null && idePath.getEelDescriptor().equalsMayBeUsingMachine(eel)) {
    return idePath
  }
  return try {
    Path(raw, eel)
  }
  catch (_: InvalidPathException) {
    null
  }
  catch (_: EelPathException) {
    null
  }
}
