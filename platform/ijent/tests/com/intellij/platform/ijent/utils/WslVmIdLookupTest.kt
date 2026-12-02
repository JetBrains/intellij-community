// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.ijent.utils

import com.intellij.platform.eel.EelApi
import com.intellij.platform.eel.EelDescriptor
import com.intellij.platform.eel.EelProcessInfo
import com.intellij.platform.eel.EelProcessManagementWindowsApi
import com.intellij.platform.eel.SafeDeferred
import com.intellij.platform.eel.provider.LocalEelDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class WslVmIdLookupTest {
  private val expectedId = UUID.fromString("12345678-1234-5678-9abc-1234567890ab")

  @Test
  fun `parses braced GUID from argument list`() {
    val args = listOf("--distro-id", "{aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee}", "--vm-id", "{$expectedId}", "--handle", "42")
    parseVmIdFromArguments(args) shouldBe expectedId
  }

  @Test
  fun `parses bare GUID without braces`() {
    parseVmIdFromArguments(listOf("--vm-id", "$expectedId")) shouldBe expectedId
  }

  @Test
  fun `parses equals-separated GUID`() {
    parseVmIdFromArguments(listOf("--vm-id={$expectedId}")) shouldBe expectedId
    parseVmIdFromArguments(listOf("--vm-id=$expectedId")) shouldBe expectedId
  }

  @Test
  fun `returns null when vm-id is missing, malformed, or inside another argument`() {
    parseVmIdFromArguments(listOf("--distro-id", "{aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee}")) shouldBe null
    parseVmIdFromArguments(listOf("--vm-id", "not-a-guid")) shouldBe null
    parseVmIdFromArguments(listOf("--other", "foo --vm-id $expectedId")) shouldBe null
  }

  @Test
  fun `returns null when multiple distinct vm ids exist`() {
    val otherId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    selectSingleVmId(setOf(expectedId, otherId)) shouldBe null
    selectSingleVmId(setOf(expectedId)) shouldBe expectedId
    selectSingleVmId(emptySet()) shouldBe null
  }

  @Test
  fun `filters by executable name before awaiting arguments`() = timeoutRunBlocking {
    val nonWslReads = AtomicInteger(0)
    val wslReads = AtomicInteger(0)

    val notepadDeferred = async(start = CoroutineStart.LAZY) {
      nonWslReads.incrementAndGet()
      listOf("--vm-id", "{$expectedId}")
    }
    try {
      val notepad = FakeProcessInfo(
        pidValue = 100L,
        executable = "C:\\Windows\\System32\\notepad.exe",
        arguments = SafeDeferred(notepadDeferred),
      )
      val wslHost = FakeProcessInfo(
        pidValue = 200L,
        executable = "C:\\Program Files\\WSL\\WslHost.exe",
        arguments = SafeDeferred(async(start = CoroutineStart.LAZY) {
          wslReads.incrementAndGet()
          listOf("--distro-id", "{aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee}", "--vm-id", "{$expectedId}")
        }),
      )
      val brokenWslRelay = FakeProcessInfo(
        pidValue = 300L,
        executable = "C:/Program Files/WSL/wslrelay.exe",
        arguments = SafeDeferred(CompletableDeferred<List<String>>().apply {
          completeExceptionally(IllegalStateException("access denied"))
        }),
      )

      val result = FakeProcessManagementApi(listOf(notepad, wslHost, brokenWslRelay)).guessVmIdOfWsl()

      result shouldBe expectedId
      nonWslReads.get() shouldBe 0
      notepad.arguments.state shouldBe SafeDeferred.State.Active
      wslReads.get() shouldBe 1
    }
    finally {
      notepadDeferred.cancel()
    }
  }

  private class FakeProcessManagementApi(
    private val processes: List<EelProcessInfo>,
  ) : EelProcessManagementWindowsApi {
    override val descriptor: EelDescriptor = LocalEelDescriptor
    override suspend fun listProcesses(): List<EelProcessInfo> = processes
    override suspend fun processInfo(pid: Long): EelProcessInfo? = processes.firstOrNull { it.pid.value == pid }
    override suspend fun kill(pid: Long): Boolean = false
  }

  private class FakeProcessInfo(
    pidValue: Long,
    override val executable: String?,
    override val arguments: SafeDeferred<List<String>>,
  ) : EelProcessInfo {
    override val pid: EelApi.Pid = object : EelApi.Pid {
      override val value: Long = pidValue
    }
    override val parentPid: EelApi.Pid? = null
    override val startInstant: Instant? = null
    override val user: String? = null
  }
}
