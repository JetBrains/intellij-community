// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.eel.util

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.fs.createTemporaryDirectory
import com.intellij.platform.eel.getOrThrow
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.asNioPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.util.io.delete
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions
import org.jetbrains.plugins.terminal.LocalTerminalDirectRunner
import org.jetbrains.plugins.terminal.ShellStartupOptions
import org.jetbrains.plugins.terminal.createEnvVariablesMap
import java.nio.file.Path

/** Checks that this path is a directory of [descriptor] and returns its [EelPath]. */
internal fun Path.toCheckedEelDirectory(descriptor: EelDescriptor): EelPath {
  Assertions.assertThat(getEelDescriptor()).isEqualTo(descriptor)
  Assertions.assertThat(this).isDirectory()
  val eelDir = asEelPath()
  Assertions.assertThat(eelDir.descriptor).isEqualTo(descriptor)
  return eelDir
}

/** Creates a temporary directory with [prefix] in [eelApi]. The disposal of [parentDisposable] deletes the directory. */
internal suspend fun createEelTempDirectory(eelApi: EelApi, prefix: String, parentDisposable: Disposable): Path {
  val dir = withContext(Dispatchers.IO) {
    eelApi.fs.createTemporaryDirectory().prefix(prefix).eelIt().getOrThrow().asNioPath()
  }
  Disposer.register(parentDisposable) {
    dir.delete(recursively = true)
  }
  return dir
}

/**
 * Configures the startup options of [LocalTerminalDirectRunner] for [workingDir].
 * The environment is the one of [osFamily], and [initialEnvironmentCallback] can change it first.
 */
internal fun configureLocalStartupOptions(
  project: Project,
  workingDir: Path,
  osFamily: EelOsFamily,
  initialEnvironmentCallback: ((MutableMap<String, String>) -> Unit)?,
): ShellStartupOptions {
  val envVariables = createEnvVariablesMap(osFamily)
  initialEnvironmentCallback?.invoke(envVariables)
  val startupOptions = ShellStartupOptions.Builder()
    .workingDirectory(workingDir.toString())
    .envVariables(envVariables)
    .build()
  return LocalTerminalDirectRunner(project).configureStartupOptions(startupOptions)
}
