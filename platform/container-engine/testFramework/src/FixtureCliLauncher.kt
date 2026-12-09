// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.testFramework

import com.intellij.platform.containerEngine.EngineCliLauncher
import com.intellij.platform.containerEngine.EngineCliOutput
import com.intellij.platform.containerEngine.EngineResult
import com.intellij.platform.containerEngine.engineCommandLine
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelOsFamily
import com.intellij.platform.eel.EelProcess
import java.lang.reflect.Proxy
import kotlin.time.Duration

/**
 * Replays the recorded CLI output from the classpath directory `/cli`. Each call takes the next stem of [stems].
 *
 * A stem names three fixture files: `<stem>.stdout`, `<stem>.stderr` and `<stem>.exit`.
 */
class FixtureCliLauncher(vararg stems: String) : EngineCliLauncher {
  private val stems = ArrayDeque(stems.toList())

  /** The calls in their order. Each call is the executable and then the arguments. */
  val calls: MutableList<List<String>> = mutableListOf()

  /** The time limit of each [run] call with a time limit, in the order of the calls. A [run] call without a time limit adds nothing. */
  val timeouts: MutableList<Duration> = mutableListOf()

  /** When true, [run] answers as a launcher that finds no executable. */
  var absentExecutable: Boolean = false

  /** When not null, [run] gives this result and reads no fixture. For example, a test sets the result of a tool that did not answer. */
  var runResult: EngineResult<EngineCliOutput>? = null

  /** The result of [start]. */
  var startResult: EngineResult<EelProcess> = EngineResult.Success(fakeProcess)

  override suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput> {
    calls += listOf(executable) + arguments
    if (absentExecutable) {
      return EngineResult.MissingPrerequisite("no $executable", isExecutableAbsent = true)
    }
    runResult?.let { return it }
    val recorded = fixture(stems.removeFirst())
    val output = EngineCliOutput(recorded.exitCode, recorded.stdout, recorded.stderr, engineCommandLine(executable, arguments))
    return EngineResult.Success(output)
  }

  /** Records [timeout] and then runs like the default implementation. */
  override suspend fun run(
    accessEnvironment: EelDescriptor,
    executable: String,
    arguments: List<String>,
    timeout: Duration,
  ): EngineResult<EngineCliOutput> {
    timeouts += timeout
    return super.run(accessEnvironment, executable, arguments, timeout)
  }

  override suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess> {
    calls += listOf(executable) + arguments
    return startResult
  }

  companion object {
    fun fixture(stem: String): EngineCliOutput = EngineCliOutput(
      exitCode = read("$stem.exit").decodeToString().trim().toInt(),
      stdout = read("$stem.stdout"),
      stderr = read("$stem.stderr").decodeToString(),
    )

    private fun read(name: String): ByteArray =
      checkNotNull(FixtureCliLauncher::class.java.getResourceAsStream("/cli/$name")) { "No fixture $name" }.use { it.readBytes() }

    /** A process that fails on each call. The tests only compare it by identity. */
    val fakeProcess: EelProcess = Proxy.newProxyInstance(EelProcess::class.java.classLoader, arrayOf(EelProcess::class.java)) { _, method, _ ->
      error("Unexpected call of ${method.name}")
    } as EelProcess
  }
}

/** An access environment that the tests never reach. */
object TestAccessEnvironment : EelDescriptor {
  override val name: String = "test"
  override val osFamily: EelOsFamily = EelOsFamily.Posix
}
