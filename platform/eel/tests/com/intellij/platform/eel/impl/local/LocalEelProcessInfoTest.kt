// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.eel.impl.local

import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.spawnProcess
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.time.Duration.Companion.minutes

@TestApplication
@EnabledOnOs(OS.WINDOWS)
internal class LocalEelProcessInfoTest {
  @Test
  fun `listProcesses and processInfo load Windows arguments lazily`(): Unit = timeoutRunBlocking(1.minutes) {
    val systemRoot = System.getenv("SystemRoot") ?: "C:\\Windows"
    val cmd = "$systemRoot\\System32\\cmd.exe"
    val process = localEel.exec.spawnProcess(cmd, "/c", "pause").eelIt()
    try {
      val processManagement = localEel.exec.processManagement
      val fromList = processManagement.listProcesses().firstOrNull { it.pid == process.pid }
      assertNotNull(fromList, "listProcesses() must contain the spawned process")
      val fromSingle = processManagement.processInfo(process.pid.value)
      assertNotNull(fromSingle, "processInfo() must return the spawned process")

      for (info in listOf(fromList!!, fromSingle!!)) {
        assertTrue(info.executable?.lowercase()?.endsWith("cmd.exe") == true, "Unexpected executable: ${info.executable}")
        assertNotNull(info.parentPid, "parentPid must be reported")
        when (val state = info.arguments.state) {
          SafeDeferred.State.Active -> Unit
          is SafeDeferred.State.Completed,
          is SafeDeferred.State.Canceled,
          is SafeDeferred.State.Failed,
          is SafeDeferred.State.UnmappedError,
            -> fail("Windows arguments must stay lazy until awaited, got $state")
        }
        assertEquals(listOf("/c", "pause"), info.arguments.await())
        when (val state = info.arguments.state) {
          is SafeDeferred.State.Completed -> assertEquals(listOf("/c", "pause"), state.value)
          SafeDeferred.State.Active,
          is SafeDeferred.State.Canceled,
          is SafeDeferred.State.Failed,
          is SafeDeferred.State.UnmappedError,
            -> fail("Expected completed arguments state, got $state")
        }
      }
    }
    finally {
      process.kill()
      process.exitCode.await()
    }
  }
}
