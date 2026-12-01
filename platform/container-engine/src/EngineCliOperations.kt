// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import org.jetbrains.annotations.ApiStatus

/**
 * The part of an engine CLI that [EngineCliOperations] cannot share: the parsers of the output and the error rules.
 *
 * A parse function takes the output of a process that ended. It does no I/O.
 * It uses [parseOutput], which classifies a non-zero exit code.
 */
@ApiStatus.Internal
interface EngineCliDialect {
  val providerId: EngineProviderId

  /** Returns the result for an error text of the tool that means an absent prerequisite, or null when no rule matches [stderr]. */
  fun missingPrerequisite(stderr: String): EngineResult.MissingPrerequisite?

  fun parseInstanceId(output: EngineCliOutput): EngineResult<EngineInstanceId>

  fun parseList(output: EngineCliOutput): EngineResult<List<ContainerSnapshot>>

  fun parseInspect(output: EngineCliOutput): EngineResult<ContainerSnapshot>
}

/**
 * The operations of a CLI connector. The CLI has the command form of the `docker` CLI, which the `podman` CLI also has.
 *
 * @property globalArguments the arguments before the command in each call, for example `--context` of Docker.
 */
@ApiStatus.Internal
class EngineCliOperations(
  private val launcher: EngineCliLauncher,
  private val accessEnvironment: EelDescriptor,
  private val dialect: EngineCliDialect,
  private val executable: String,
  private val globalArguments: List<String>,
) : ContainerOperations {
  override suspend fun instanceId(): EngineResult<EngineInstanceId> =
    run(listOf("info", "--format", "json"), dialect::parseInstanceId)

  override suspend fun list(): EngineResult<List<ContainerSnapshot>> =
    run(listOf("ps", "-a", "--no-trunc", "--format", "json"), dialect::parseList)

  override suspend fun inspect(container: ContainerRef): EngineResult<ContainerSnapshot> {
    requireOwn(container)
    return run(listOf("container", "inspect", container.nativeKey), dialect::parseInspect)
  }

  /** Starts `exec -i` without a TTY, so the streams stay binary and separate. */
  override suspend fun exec(container: ContainerRef, request: ContainerExecRequest): EngineResult<EelProcess> {
    requireOwn(container)
    return launcher.start(accessEnvironment, executable, globalArguments + execArguments(container.nativeKey, request))
  }

  private fun requireOwn(container: ContainerRef) {
    require(container.providerId == dialect.providerId) { "The container $container is not a container of ${dialect.providerId}" }
  }

  private suspend fun <T> run(command: List<String>, parse: (EngineCliOutput) -> EngineResult<T>): EngineResult<T> =
    launcher.runAndParse(accessEnvironment, executable, globalArguments + command, parse)
}

private fun execArguments(containerId: String, request: ContainerExecRequest): List<String> = buildList {
  add("exec")
  add("-i")
  request.user?.let { addAll(listOf("-u", it)) }
  request.workingDirectory?.let { addAll(listOf("-w", it)) }
  request.environment.forEach { (name, value) -> addAll(listOf("-e", "$name=$value")) }
  add(containerId)
  addAll(request.argv)
}

/** Runs [executable] with [launcher][EngineCliLauncher.run] and gives its output to [parse]. A result without output stays the same. */
@ApiStatus.Internal
suspend fun <T> EngineCliLauncher.runAndParse(
  accessEnvironment: EelDescriptor,
  executable: String,
  arguments: List<String>,
  parse: (EngineCliOutput) -> EngineResult<T>,
): EngineResult<T> =
  when (val result = run(accessEnvironment, executable, arguments)) {
    is EngineResult.Success -> parse(result.value)
    is EngineResult.Unsupported -> result
    is EngineResult.MissingPrerequisite -> result
    is EngineResult.MissingContainer -> result
    is EngineResult.Failure -> result
  }

/**
 * Gives the stdout of [output] to [parseStdout] when the exit code is 0. An exception of the JSON decoder gives [EngineResult.Failure].
 *
 * A non-zero exit code gives the result of [EngineCliDialect.missingPrerequisite] first.
 * Then, for an [inspect] output, an empty array on stdout gives [EngineResult.MissingContainer].
 * Docker also prints the empty array when the engine does not run, so the stderr rules come first.
 * Each other output gives [EngineResult.Failure] with the exit code and the stderr.
 */
@ApiStatus.Internal
fun <T> EngineCliDialect.parseOutput(
  output: EngineCliOutput,
  inspect: Boolean = false,
  parseStdout: (String) -> EngineResult<T>,
): EngineResult<T> {
  if (output.exitCode != 0) {
    missingPrerequisite(output.stderr)?.let { return it }
    if (inspect && output.stdout.decodeToString().trim() == "[]") {
      return EngineResult.MissingContainer
    }
    return EngineResult.Failure(output.exitCode, output.stderr)
  }
  return try {
    parseStdout(output.stdout.decodeToString())
  }
  catch (e: IllegalArgumentException) {
    EngineResult.Failure(output.exitCode, "Cannot parse the output of $providerId: ${e.message}\n${output.stderr}")
  }
}

/** Maps the container state of the CLI output, for example `running` or `exited`. */
@ApiStatus.Internal
fun cliContainerState(state: String): ContainerState =
  if (state == "running") ContainerState.RUNNING else ContainerState.NOT_RUNNING
