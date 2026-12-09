// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine

import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcess
import com.intellij.platform.eel.provider.LocalEelDescriptor
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class EngineCliTimeoutTest {
  private val parse: (EngineCliOutput) -> EngineResult<Unit> = { EngineResult.Success(Unit) }

  private class RecordingLauncher : EngineCliLauncher {
    val limits = mutableListOf<Duration?>()

    override suspend fun run(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EngineCliOutput> {
      limits += null
      return EngineResult.Success(EngineCliOutput(0, ByteArray(0), ""))
    }

    override suspend fun run(
      accessEnvironment: EelDescriptor,
      executable: String,
      arguments: List<String>,
      timeout: Duration,
    ): EngineResult<EngineCliOutput> {
      limits += timeout
      return EngineResult.Success(EngineCliOutput(0, ByteArray(0), ""))
    }

    override suspend fun start(accessEnvironment: EelDescriptor, executable: String, arguments: List<String>): EngineResult<EelProcess> =
      EngineResult.Unsupported
  }

  @Test
  fun `the time limit of the context goes to the launcher`(): Unit = runBlocking {
    val launcher = RecordingLauncher()

    withContext(EngineCliTimeout(7.seconds)) { launcher.runAndParse(LocalEelDescriptor, "docker", listOf("ps"), parse) }

    assertEquals(listOf<Duration?>(7.seconds), launcher.limits)
  }

  @Test
  fun `without a time limit in the context the launcher gets no limit`(): Unit = runBlocking {
    val launcher = RecordingLauncher()

    launcher.runAndParse(LocalEelDescriptor, "docker", listOf("ps"), parse)

    assertEquals(listOf<Duration?>(null), launcher.limits)
  }
}
