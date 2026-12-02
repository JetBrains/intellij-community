// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session

import com.intellij.openapi.Disposable
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.frontend.session.ghostty.GhosttyTerminalSession
import com.intellij.terminal.frontend.session.jediterm.JediTerminalSession
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.cancel
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * How `createTerminalSession` resolves the [TerminalEmulatorType] of a session: an emulator specified in
 * [org.jetbrains.plugins.terminal.ShellStartupOptions.emulatorType] always wins, and only an unspecified
 * (null) emulator falls back to [TerminalEmulatorType.default], i.e. the registry key behind it.
 *
 * Uses the low-level session (see `TerminalSessionTestUtil.createLoopbackTerminalSession`'s
 * `isLowLevelSession`): the engine choice is made entirely inside `createTerminalSession`, before the result
 * would get wrapped in `StateAwareTerminalSession`, and that wrapper's own runtime class would otherwise hide
 * which engine was actually picked. Each emulator's actual pipeline behavior is covered by the parameterized
 * suites (see [TerminalSessionTestCase]); this test only pins which pipeline gets chosen.
 */
@TestApplication
internal class TerminalEmulatorTypeResolutionTest {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  @Test
  fun `explicit Ghostty wins when the registry says JediTerm`() {
    TerminalEmulatorType.JediTerm.setDefault(testDisposable)
    assertSessionUsesEmulator(requested = TerminalEmulatorType.Ghostty, expected = TerminalEmulatorType.Ghostty)
  }

  @Test
  fun `explicit JediTerm wins when the registry says Ghostty`() {
    TerminalEmulatorType.Ghostty.setDefault(testDisposable)
    assertSessionUsesEmulator(requested = TerminalEmulatorType.JediTerm, expected = TerminalEmulatorType.JediTerm)
  }

  @Test
  fun `unspecified emulator falls back to the registry saying Ghostty`() {
    TerminalEmulatorType.Ghostty.setDefault(testDisposable)
    assertSessionUsesEmulator(requested = null, expected = TerminalEmulatorType.Ghostty)
  }

  @Test
  fun `unspecified emulator falls back to the registry saying JediTerm`() {
    TerminalEmulatorType.JediTerm.setDefault(testDisposable)
    assertSessionUsesEmulator(requested = null, expected = TerminalEmulatorType.JediTerm)
  }

  /** Starts a loopback session with [requested] in its startup options and asserts the [expected] emulator is behind it. */
  private fun assertSessionUsesEmulator(requested: TerminalEmulatorType?, expected: TerminalEmulatorType) {
    timeoutRunBlocking(20.seconds) {
      val sessionScope = childScope("TerminalSession")
      try {
        val (session, _) = TerminalSessionTestUtil.createLoopbackTerminalSession(
          project = projectFixture.get(),
          coroutineScope = sessionScope,
          emulatorType = requested,
          isLowLevelSession = true,
        )
        val expectedClass = when (expected) {
          TerminalEmulatorType.JediTerm -> JediTerminalSession::class
          TerminalEmulatorType.Ghostty -> GhosttyTerminalSession::class
        }
        assertThat(session::class).isEqualTo(expectedClass)
      }
      finally {
        sessionScope.cancel()
      }
    }
  }

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }
}
