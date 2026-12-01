// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.NonNls

/**
 * The output of a tool process that ended.
 *
 * @property stderr the end of the error output. The launcher limits its size.
 */
@ApiStatus.Internal
class EngineCliOutput(val exitCode: Int, val stdout: ByteArray, val stderr: @NonNls String)

/**
 * Starts the command line tool of an engine in an access environment.
 *
 * A CLI connector builds the arguments and parses the output. It runs each process through this interface,
 * so a test can replace the launcher with recorded output.
 */
@ApiStatus.Internal
interface EngineCliLauncher {
  /**
   * Runs [executable] with [arguments] to its end and collects the output.
   *
   * The result is [EngineResult.MissingPrerequisite] when [accessEnvironment] has no such executable.
   * A non-zero exit code is a [EngineResult.Success]. The connector decides what it means.
   */
  suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput>

  /**
   * Starts [executable] with [arguments] and returns the process with its binary streams.
   *
   * The caller owns the process and must end it. The caller also keeps [accessEnvironment] available while the process runs.
   */
  suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess>
}
