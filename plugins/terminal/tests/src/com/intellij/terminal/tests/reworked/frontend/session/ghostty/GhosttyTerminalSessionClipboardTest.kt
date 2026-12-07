// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.ghostty

import com.intellij.openapi.application.ApplicationManager
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.emulator.TerminalClipboardLocation
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalClipboardWriteResult
import com.intellij.terminal.frontend.session.TerminalClipboardWriter
import com.intellij.terminal.tests.reworked.frontend.session.setDefault
import com.intellij.terminal.tests.reworked.util.LoopbackTtyConnector
import com.intellij.terminal.tests.reworked.util.TerminalOutputEventCollector
import com.intellij.terminal.tests.reworked.util.TerminalSessionTestUtil
import com.intellij.terminal.tests.reworked.util.awaitEvent
import com.intellij.terminal.tests.reworked.util.promptStartedOsc
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.replaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.junit.jupiter.api.Test
import java.util.Base64
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The clipboard writes of the program (OSC 52) in the Ghostty-backed
 * [com.intellij.terminal.frontend.session.ghostty.GhosttyTerminalSession].
 *
 * An accepted write goes to [TerminalClipboardWriter] during the write to the emulator.
 * The write does not go through the output flow, so it needs no projection and no collector of the flow.
 * `ClipboardWriteTest` in the emulator module covers the escape sequences. The snapshot swap is in
 * `GhosttyTerminalSessionSnapshotTest`.
 */
internal class GhosttyTerminalSessionClipboardTest : GhosttyTerminalSessionTestCase() {
  private val writer = RecordingClipboardWriter()

  @Test
  fun `a clipboard write of the program goes to the writer`(): Unit = runClipboardTest { connector, _ ->
    connector.feed(osc52("c", "hello"))

    assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
  }

  @Test
  fun `two clipboard writes go to the writer in their order`(): Unit = runClipboardTest { connector, _ ->
    connector.feed(osc52("c", "one") + osc52("p", "two"))

    assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "one"))
    assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.PRIMARY, "two"))
  }

  @Test
  fun `a clipboard write inside an open synchronized-output block goes to the writer at once`(): Unit =
    runClipboardTest { connector, collector ->
      val mark = collector!!.currentEventCount()

      connector.feed(csi("?2026h") + "hidden" + osc52("c", "hello"))

      assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
      assertThat(collector.eventsSince(mark).filterIsInstance<TerminalContentUpdatedEvent>().filter { it.text.contains("hidden") })
        .describedAs("the write must not wait for the frame of the open block")
        .isEmpty()
    }

  @Test
  fun `a denied clipboard write does not go to the writer`(): Unit = runClipboardTest { connector, collector ->
    writer.result = TerminalClipboardWriteResult.DENIED

    connector.feed(osc52("c", "hello") + "after")

    collector!!.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("after") }
    assertThat(writer.takeWriteIfPresent()).isNull()
  }

  @Test
  fun `a clipboard write goes to the writer while the output flow has no collector`(): Unit =
    runClipboardTest(withCollector = false) { connector, _ ->
      connector.feed(osc52("c", "hello"))

      assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    }

  // A shell integration command forces a batch of output events, and the emission of a batch waits for a collector.
  @Test
  fun `a clipboard write next to a shell integration command goes to the writer while the output flow has no collector`(): Unit =
    runClipboardTest(withCollector = false) { connector, _ ->
      connector.feed(promptStartedOsc() + osc52("c", "hello"))

      assertThat(writer.awaitWrite()).isEqualTo(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))
    }

  /**
   * Starts a loopback-backed Ghostty session that uses [writer], and runs [test].
   * Without [withCollector], nothing collects the output flow of the session, and the collector of [test] is null.
   */
  private fun runClipboardTest(
    withCollector: Boolean = true,
    test: suspend (connector: LoopbackTtyConnector, collector: TerminalOutputEventCollector?) -> Unit,
  ) {
    ApplicationManager.getApplication().replaceService(TerminalClipboardWriter::class.java, writer, testDisposable)
    if (withCollector) {
      runSessionTest { _, connector, collector -> test(connector, collector) }
      return
    }
    TerminalEmulatorType.Ghostty.setDefault(testDisposable)
    timeoutRunBlocking(30.seconds) {
      val sessionScope = childScope("TerminalSession", Dispatchers.Default)
      try {
        val (_, connector) = TerminalSessionTestUtil.createLoopbackTerminalSession(
          project = projectFixture.get(),
          coroutineScope = sessionScope,
          isLowLevelSession = true,
        )
        test(connector, null)
      }
      finally {
        sessionScope.cancel()
      }
    }
  }
}

/** A [TerminalClipboardWriter] that answers [result] and keeps the writes for the test. */
internal class RecordingClipboardWriter : TerminalClipboardWriter {
  private val writes = Channel<TerminalClipboardWrite>(Channel.UNLIMITED)

  @Volatile
  var result: TerminalClipboardWriteResult = TerminalClipboardWriteResult.ACCEPTED

  override fun check(location: TerminalClipboardLocation): TerminalClipboardWriteResult = result

  override fun write(write: TerminalClipboardWrite) {
    writes.trySend(write)
  }

  /** Returns the next write, in the order of the [write] calls. Fails if none arrives in time. */
  suspend fun awaitWrite(): TerminalClipboardWrite = withTimeout(AWAIT_TIMEOUT_MS.milliseconds) { writes.receive() }

  /** Returns the next write, or null if the session passed none. */
  fun takeWriteIfPresent(): TerminalClipboardWrite? = writes.tryReceive().getOrNull()
}

/** An OSC 52 that writes [text] to the clipboard [location]: `c`, `p` or `s`. */
internal fun osc52(location: String, text: String): String =
  osc("52;$location;${Base64.getEncoder().encodeToString(text.encodeToByteArray())}")
