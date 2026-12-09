// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.eel.util

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelExecApi
import com.intellij.platform.eel.EelExecPosixApi
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelResult.Error
import com.intellij.platform.eel.EelResult.Ok
import com.intellij.platform.eel.environmentVariables
import com.intellij.platform.eel.fs.EelFileInfo
import com.intellij.platform.eel.fs.EelPosixFileInfo
import com.intellij.platform.eel.fs.stat
import com.intellij.platform.eel.path.EelPath
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.platform.testFramework.junit5.eel.params.api.EelType
import com.intellij.testFramework.common.DEFAULT_TEST_TIMEOUT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.util.PathUtil
import com.intellij.util.system.OS
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.TestOnly
import org.jetbrains.plugins.terminal.util.ShellNameUtil
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.DynamicTest
import kotlin.time.Duration

@TestOnly
fun EelHolder.assumeWsl() {
  val isWsl = when (type) {
    EelType.Wsl -> true
    EelType.Docker, EelType.Local, EelType.Ssh -> false
  }
  Assumptions.assumeTrue(isWsl)
}

/**
 * Returns `PATH` overrides without `/mnt/...` entries on WSL.
 * This prevents shell command generators from scanning Windows drives over 9P.
 */
@TestOnly
suspend fun EelHolder.envVariablesWithoutMountedWindowsPath(): Map<String, String> {
  if (type != EelType.Wsl) {
    return emptyMap()
  }
  val exec = eel.exec as? EelExecPosixApi ?: return emptyMap()
  val path = try {
    exec.environmentVariables().minimal().eelIt().await()["PATH"]
  }
  catch (_: EelExecApi.EnvironmentVariablesException) {
    null
  } ?: return emptyMap()
  val linuxPath = removeMountedWindowsPaths(path)
  if (linuxPath.isEmpty() || linuxPath == path) {
    return emptyMap()
  }
  return mapOf(
    "PATH" to linuxPath,
    "_INTELLIJ_FORCE_SET_PATH" to linuxPath,
  )
}

private fun removeMountedWindowsPaths(path: String): String {
  return path.split(':')
    .filter { it.isNotEmpty() && !it.startsWith("/mnt/") }
    .joinToString(":")
}

@TestOnly
fun noShellDynamicTest(eelDescriptor: EelDescriptor): List<DynamicTest> = listOf(
  DynamicTest.dynamicTest("No supported shell") {
    Assumptions.abort("No supported shell is available on $eelDescriptor")
  }
)

@TestOnly
fun <T> dynamicTestWithDisposable(
  name: String,
  timeout: Duration = DEFAULT_TEST_TIMEOUT,
  action: suspend CoroutineScope.(dynamicTestDisposable: Disposable) -> T,
): DynamicTest = DynamicTest.dynamicTest(name) {
  timeoutRunBlocking(timeout) {
    val disposable = Disposer.newDisposable()
    try {
      action(disposable)
    }
    finally {
      Disposer.dispose(disposable)
    }
  }
}

@TestOnly
fun <T> withShellPath(
  eelApi: EelApi,
  includeFish: Boolean = true,
  timeout: Duration = DEFAULT_TEST_TIMEOUT,
  action: suspend CoroutineScope.(shellPath: EelPath, dynamicTestDisposable: Disposable) -> T,
): List<DynamicTest> {
  val shellPaths = timeoutRunBlocking(timeout) {
    listAvailableShellPaths(eelApi, includeFish = includeFish)
  }
  if (shellPaths.isEmpty()) {
    return noShellDynamicTest(eelApi.descriptor)
  }
  return shellPaths.map { shellPath ->
    dynamicTestWithDisposable(shellPath.toString(), timeout) { disposable ->
      action(shellPath, disposable)
    }
  }
}

@TestOnly
fun <T> withShellPathAndShellIntegration(
  eelApi: EelApi,
  timeout: Duration = DEFAULT_TEST_TIMEOUT,
  action: suspend CoroutineScope.(shellPath: EelPath, shellIntegration: Boolean, dynamicTestDisposable: Disposable) -> T,
): List<DynamicTest> {
  val shellPaths = timeoutRunBlocking(timeout) {
    listAvailableShellPaths(eelApi)
  }
  if (shellPaths.isEmpty()) {
    return noShellDynamicTest(eelApi.descriptor)
  }
  return shellPaths.flatMap { listOf(it to false, it to true) }.map { (shellPath, shellIntegration) ->
    dynamicTestWithDisposable("$shellPath, shell_integration=$shellIntegration", timeout) { disposable ->
      action(shellPath, shellIntegration, disposable)
    }
  }
}

@TestOnly
fun <T> withShellIntegration(
  timeout: Duration = DEFAULT_TEST_TIMEOUT,
  action: suspend CoroutineScope.(shellIntegration: Boolean, dynamicTestDisposable: Disposable) -> T,
): List<DynamicTest> {
  return listOf(false, true).map { shellIntegration ->
    dynamicTestWithDisposable("shell integration: $shellIntegration", timeout) { disposable ->
      action(shellIntegration, disposable)
    }
  }
}

@TestOnly
suspend fun listAvailableShellPaths(eelApi: EelApi, includeFish: Boolean = true): List<EelPath> {
  val shells = (findAbsoluteShellPaths(eelApi) + findShellPathsFromPATH(eelApi)).distinct()
  if (includeFish) {
    return shells
  }
  return shells.filter { PathUtil.getFileName(it.toString()) != ShellNameUtil.FISH_NAME }
}

@TestOnly
suspend fun listAvailablePowerShellPaths(eelApi: EelApi): List<EelPath> {
  // On a Windows host, LocalOptionsConfigurer runs a PowerShell executable on LocalEelDescriptor even for a remote working directory.
  if (OS.CURRENT == OS.Windows && eelApi.descriptor != LocalEelDescriptor) {
    return emptyList()
  }
  val absolutePaths = when (eelApi.descriptor.osFamily) {
    EelOsFamily.Posix -> listOf(
      "/bin/pwsh",
      "/usr/bin/pwsh",
      "/usr/local/bin/pwsh",
      "/opt/homebrew/bin/pwsh",
    )
    EelOsFamily.Windows -> emptyList()
  }.map { EelPath.parse(it, eelApi.descriptor) }
    .filter { it.isFile(eelApi) }

  val exeNames = when (eelApi.descriptor.osFamily) {
    EelOsFamily.Posix -> listOf("pwsh", "powershell")
    EelOsFamily.Windows -> listOf("powershell.exe", "pwsh.exe")
  }
  val pathExecutables = exeNames.mapNotNull {
    eelApi.exec.findExeFilesInPath(it).firstOrNull()
  }
  return (absolutePaths + pathExecutables).distinct()
}

private suspend fun findAbsoluteShellPaths(eelApi: EelApi): List<EelPath> {
  val absoluteShellPaths = when (eelApi.descriptor.osFamily) {
    EelOsFamily.Posix -> listOf(
      "/bin/zsh",
      "/usr/bin/zsh",
      "/usr/local/bin/zsh",
      "/opt/homebrew/bin/zsh",
      "/bin/bash",
      "/usr/bin/bash",
      "/usr/local/bin/bash",
      "/opt/homebrew/bin/bash",
      "/usr/bin/fish",
      "/usr/local/bin/fish",
      "/opt/homebrew/bin/fish",
    )
    EelOsFamily.Windows -> emptyList()
  }
  return absoluteShellPaths
    .map { EelPath.parse(it, eelApi.descriptor) }
    .filter { it.isFile(eelApi) }
}

private suspend fun findShellPathsFromPATH(eelApi: EelApi): List<EelPath> {
  val shellExeNames = when (eelApi.descriptor.osFamily) {
    EelOsFamily.Posix -> listOf(
      "bash",
      "zsh",
      "fish",
    )
    EelOsFamily.Windows -> listOf(
      "powershell.exe",
      "pwsh.exe",
    )
  }
  return shellExeNames.mapNotNull {
    eelApi.exec.findExeFilesInPath(it).firstOrNull()
  }
}

private suspend fun EelPath.isFile(eelApi: EelApi): Boolean {
  return when (val result = eelApi.fs.stat(this).resolveAndFollow().eelIt()) {
    is Ok -> when (result.value.type) {
      is EelFileInfo.Type.Regular -> true
      is EelFileInfo.Type.Directory,
      is EelFileInfo.Type.Other,
      is EelPosixFileInfo.Type.Symlink,
        -> false
    }
    is Error -> false
  }
}
