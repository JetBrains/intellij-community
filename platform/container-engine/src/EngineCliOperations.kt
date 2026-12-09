// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import kotlinx.coroutines.currentCoroutineContext
import org.jetbrains.annotations.ApiStatus
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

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

  /** Returns true when [stderr] of a `container start` or a `container stop` call tells that the engine has no such container. */
  fun isMissingContainer(stderr: String): Boolean

  fun parseList(output: EngineCliOutput): EngineResult<List<ContainerSnapshot>>

  fun parseInspect(output: EngineCliOutput): EngineResult<ContainerSnapshot>
}

/**
 * The time limit of a `container stop` call. It replaces [DEFAULT_ENGINE_CLI_TIMEOUT] for that call.
 *
 * The engine waits for the grace period of the container before it kills the container. Docker and Podman wait 10 seconds by default.
 * So the limit must be longer than the grace period. We chose 30 seconds at random: the grace period and a margin of 20 seconds.
 * No benchmark backs this value, so you can change it freely if it stays longer than the grace period.
 * A container with a longer grace period, for example from `--stop-timeout`, gives the result of the time limit.
 */
@ApiStatus.Internal
val ENGINE_CLI_STOP_TIMEOUT: Duration = 30.seconds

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

  /** Runs `container start` with the full container ID and the time limit [DEFAULT_ENGINE_CLI_TIMEOUT]. */
  override suspend fun start(container: ContainerRef): EngineResult<Unit> {
    requireOwn(container)
    return run(listOf("container", "start", container.nativeKey), dialect::parseStateChange)
  }

  /** Runs `container stop` with the full container ID and the time limit [ENGINE_CLI_STOP_TIMEOUT]. */
  override suspend fun stop(container: ContainerRef): EngineResult<Unit> {
    requireOwn(container)
    val arguments = globalArguments + listOf("container", "stop", container.nativeKey)
    return launcher.run(accessEnvironment, executable, arguments, ENGINE_CLI_STOP_TIMEOUT).parsedBy(dialect::parseStateChange)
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

/**
 * Runs [executable] with [launcher][EngineCliLauncher.run] and gives its output to [parse]. A result without output stays the same.
 * The time limit is the [EngineCliTimeout] of the coroutine context, or else [DEFAULT_ENGINE_CLI_TIMEOUT].
 */
@ApiStatus.Internal
suspend fun <T> EngineCliLauncher.runAndParse(
  accessEnvironment: EelDescriptor,
  executable: String,
  arguments: List<String>,
  parse: (EngineCliOutput) -> EngineResult<T>,
): EngineResult<T> {
  val limit = currentCoroutineContext()[EngineCliTimeout]?.limit
  val result = if (limit == null) run(accessEnvironment, executable, arguments) else run(accessEnvironment, executable, arguments, limit)
  return result.parsedBy(parse)
}

private fun <T> EngineResult<EngineCliOutput>.parsedBy(parse: (EngineCliOutput) -> EngineResult<T>): EngineResult<T> =
  when (this) {
    is EngineResult.Success -> parse(value)
    is EngineResult.Unsupported -> this
    is EngineResult.MissingPrerequisite -> this
    is EngineResult.MissingContainer -> this
    is EngineResult.Failure -> this
  }

/**
 * Gives the stdout of [output] to [parseStdout] when the exit code is 0. An exception of the JSON decoder gives [EngineResult.Failure].
 *
 * A non-zero exit code gives the result of [EngineCliDialect.missingPrerequisite] first.
 * Then, for an [inspect] output, an empty array on stdout gives [EngineResult.MissingContainer].
 * Docker also prints the empty array when the engine does not run, so the stderr rules come first.
 * Each other output gives [EngineResult.Failure] with the exit code and the stderr.
 * A failure result and a missing prerequisite carry the [EngineCliCall] of [output].
 * A decoder exception gives a [EngineResult.Failure] of the kind [EngineResult.Failure.Kind.UNREADABLE_OUTPUT].
 */
@ApiStatus.Internal
fun <T> EngineCliDialect.parseOutput(
  output: EngineCliOutput,
  inspect: Boolean = false,
  parseStdout: (String) -> EngineResult<T>,
): EngineResult<T> {
  if (output.exitCode != 0) {
    return failedOutput(output) { if (inspect && output.stdout.decodeToString().trim() == "[]") EngineResult.MissingContainer else null }
  }
  return try {
    parseStdout(output.stdout.decodeToString())
  }
  catch (e: IllegalArgumentException) {
    val stdout = output.stdout.decodeToString()
    val shownStdout = if (stdout.length <= STDERR_TAIL_LIMIT) stdout else stdout.take(STDERR_TAIL_LIMIT) + "…"
    val call = EngineCliCall(output.commandLine, output.exitCode, "${e.message}\n$shownStdout".trim())
    val text = "Cannot parse the output of $providerId: ${e.message}\n${output.stderr}"
    EngineResult.Failure(output.exitCode, text, call, EngineResult.Failure.Kind.UNREADABLE_OUTPUT)
  }
}

/**
 * Returns the result for a [output] with a non-zero exit code: the result of [EngineCliDialect.missingPrerequisite],
 * else [otherRule], else a [EngineResult.Failure]. The result carries the [EngineCliCall] of [output].
 */
private fun EngineCliDialect.failedOutput(output: EngineCliOutput, otherRule: () -> EngineResult<Nothing>?): EngineResult<Nothing> {
  val call = EngineCliCall(output.commandLine, output.exitCode, output.stderr)
  missingPrerequisite(output.stderr)?.let { return it.withCall(call) }
  otherRule()?.let { return it }
  return EngineResult.Failure(output.exitCode, output.stderr, call)
}

/**
 * Parses the output of `container start` or `container stop`. The function ignores stdout.
 *
 * The exit code 0 gives a success. Docker and Podman also end with 0 for a start of a running container and a stop of a stopped one.
 * A non-zero exit code gives the result of [EngineCliDialect.missingPrerequisite] first, and then [EngineResult.MissingContainer]
 * when [EngineCliDialect.isMissingContainer] matches. Each other output gives [EngineResult.Failure] with the exit code and the stderr.
 */
@ApiStatus.Internal
fun EngineCliDialect.parseStateChange(output: EngineCliOutput): EngineResult<Unit> {
  if (output.exitCode == 0) {
    return EngineResult.Success(Unit)
  }
  return failedOutput(output) { if (isMissingContainer(output.stderr)) EngineResult.MissingContainer else null }
}

/** Maps the container state of the CLI output, for example `running` or `exited`. */
@ApiStatus.Internal
fun cliContainerState(state: String): ContainerState =
  if (state == "running") ContainerState.RUNNING else ContainerState.NOT_RUNNING
