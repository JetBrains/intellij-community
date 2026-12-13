// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session.ghostty

import com.intellij.terminal.emulator.CellPixelSize
import com.intellij.terminal.emulator.TerminalGridGeometry
import com.intellij.terminal.emulator.TerminalSize
import com.intellij.terminal.tests.reworked.util.LoopbackTtyConnector
import com.intellij.terminal.tests.reworked.util.awaitEvent
import com.jediterm.core.util.TermSize
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.session.TerminalGridSize
import org.jetbrains.plugins.terminal.session.impl.TerminalClearBufferEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalContentUpdatedEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalResizeEvent
import org.jetbrains.plugins.terminal.session.impl.TerminalWriteBytesEvent
import org.jetbrains.plugins.terminal.session.impl.dto.CellPixelSizeDto
import org.jetbrains.plugins.terminal.session.impl.dto.TerminalGridGeometryDto
import org.junit.jupiter.api.Test
import java.util.concurrent.BlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The Ghostty-backed [com.intellij.terminal.frontend.session.ghostty.GhosttyTerminalSession] answers host
 * queries (DSR, DA, OSC reports) through the emulator's write-pty effect, which fires *synchronously* inside
 * `emulator.write` — on the read thread, under the session lock, with ghostty still mid-parse.
 *
 * Writing the reply to the pty from there is therefore doubly wrong: libghostty-vt requires effects not to
 * block ("they are blocking further IO processing", `terminal.h`), and a pty whose buffer is full would park
 * the read thread while it still owns the lock, freezing resize and teardown along with it. The session must
 * queue replies and write them after releasing the lock.
 */
internal class GhosttyTerminalSessionResponseTest : GhosttyTerminalSessionTestCase() {

  @Test
  fun `a stalled reply write does not block resize`(): Unit = runSessionTest { session, connector, _ ->
    val replyStarted = CountDownLatch(1)
    val releaseReply = CountDownLatch(1)
    connector.responseHandler = {
      replyStarted.countDown()
      releaseReply.await() // a pty whose buffer nobody is draining
    }

    try {
      connector.feed(csi("6n")) // DSR: report cursor position; the emulator replies via the write-pty effect
      assertThat(replyStarted.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        .describedAs("the emulator never answered DSR, so nothing is being stalled and the test proves nothing")
        .isTrue()

      // The read thread is now parked inside the reply write. If it were still holding the session lock,
      // this resize could never be serviced.
      session.getInputChannel().send(TerminalResizeEvent(TerminalGridGeometryDto(
        TerminalGridSize(columns = 100, rows = 30),
        CellPixelSizeDto(width = 8, height = 16),
      )))

      assertThat(connector.awaitResize(AWAIT_TIMEOUT_MS))
        .describedAs("resize never reached the pty: it is stuck behind the stalled reply write")
        .isEqualTo(TermSize(100, 30))
    }
    finally {
      // Always unpark the read thread, or teardown waits on it and the failure is reported as a timeout.
      releaseReply.countDown()
    }
  }

  @Test
  fun `replies still reach the pty`(): Unit = runSessionTest { _, connector, _ ->
    val replies = ArrayList<String>()
    val replyArrived = CountDownLatch(1)
    connector.responseHandler = { bytes ->
      synchronized(replies) { replies.add(String(bytes, Charsets.UTF_8)) }
      replyArrived.countDown()
    }

    connector.feed(csi("6n"))

    assertThat(replyArrived.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
      .describedAs("deferring the reply must not drop it")
      .isTrue()
    // Fresh 80x24 screen, cursor still home: CSI 1 ; 1 R.
    assertThat(synchronized(replies) { replies.toList() }).containsExactly(csi("1;1R"))
  }

  @Test
  fun `resize reports the cell pixel size in band`(): Unit = runSessionTest { session, connector, _ ->
    val replies = connector.collectReplies()

    // CSI 48 ; rows ; columns ; height_px ; width_px t
    connector.feed(csi("?2048h"))
    assertThat(replies.awaitNext())
      .describedAs("enabling mode 2048 reports the current size; a fresh 80x24 screen has no cell pixel size yet")
      .isEqualTo(csi("48;24;80;0;0t"))

    val resize = TerminalResizeEvent(TerminalGridGeometryDto(
      TerminalGridSize(columns = 100, rows = 30),
      CellPixelSizeDto(width = 8, height = 16),
    ))
    session.getInputChannel().send(resize)
    assertThat(replies.awaitNext())
      .describedAs("a resize while mode 2048 is on reports the new size with its pixel size")
      .isEqualTo(csi("48;30;100;480;800t"))
  }

  @Test
  fun `initial cell pixel size is reported in band before any resize`(): Unit = runSessionTest(
    initialGridGeometry = TerminalGridGeometry(TerminalSize(80, 24), CellPixelSize(8, 16)),
  ) { _, connector, _ ->
    val replies = connector.collectReplies()

    // CSI 48 ; rows ; columns ; height_px ; width_px t, with 24 * 16 and 80 * 8 pixels
    connector.feed(csi("?2048h"))
    assertThat(replies.awaitNext())
      .describedAs("enabling mode 2048 reports the 80x24 screen with the cell pixel size the session started with")
      .isEqualTo(csi("48;24;80;384;640t"))
  }

  @Test
  fun `Terminal ClearBuffer wipes the screen and sends one Ctrl-L byte to the pty`(): Unit = runSessionTest { session, connector, collector ->
    connector.feed((0 until 40).joinToString("\r\n") { "L%02d".format(it) })
    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("L39") }

    val writes = ArrayList<String>()
    val writeArrived = CountDownLatch(1)
    connector.responseHandler = { bytes ->
      synchronized(writes) { writes.add(String(bytes, Charsets.UTF_8)) }
      writeArrived.countDown()
    }

    session.getInputChannel().send(TerminalClearBufferEvent())

    assertThat(writeArrived.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
      .describedAs("Terminal.ClearBuffer never wrote its Ctrl-L byte to the pty")
      .isTrue()
    assertThat(synchronized(writes) { writes.toList() })
      .describedAs("exactly one Ctrl-L (0x0C) byte, the only pty interaction anywhere in Terminal.ClearBuffer")
      .containsExactly("\u000C")

    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.isBlank() }
    assertThat(collector.documentText())
      .describedAs("no line from before Terminal.ClearBuffer may survive")
      .isBlank()
  }

  @Test
  fun `Terminal ClearBuffer on the alternate screen neither clears nor writes to the pty`(): Unit = runSessionTest { session, connector, collector ->
    connector.feed(csi("?1049h") + "ALT-GUARD-MARK")
    collector.awaitEvent<TerminalContentUpdatedEvent> { it.text.contains("ALT-GUARD-MARK") }

    val writes = ArrayList<String>()
    val markerArrived = CountDownLatch(1)
    connector.responseHandler = { bytes ->
      val text = String(bytes, Charsets.UTF_8)
      synchronized(writes) { writes.add(text) }
      if (text == MARKER) markerArrived.countDown()
    }

    session.getInputChannel().send(TerminalClearBufferEvent())
    // A trailing marker write, on the same single-consumer input channel right after ClearBuffer, proves
    // ClearBuffer's own pty write (if any) already happened - with no side effect of its own on content or
    // resize, unlike a resize would have.
    session.getInputChannel().send(TerminalWriteBytesEvent(MARKER.encodeToByteArray()))

    assertThat(markerArrived.await(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
      .describedAs("the marker write never reached the pty, so this test proves nothing")
      .isTrue()
    assertThat(synchronized(writes) { writes.toList() })
      .describedAs("Terminal.ClearBuffer must not touch the pty on the alternate screen")
      .containsExactly(MARKER)
    assertThat(collector.alternateBufferText())
      .describedAs("a full-screen program's alternate screen must survive Terminal.ClearBuffer")
      .contains("ALT-GUARD-MARK")
  }

  /** Collects each reply that the emulator sends to the pty, decoded as UTF-8. */
  private fun LoopbackTtyConnector.collectReplies(): BlockingQueue<String> {
    val replies = LinkedBlockingQueue<String>()
    responseHandler = { bytes -> replies.add(String(bytes, Charsets.UTF_8)) }
    return replies
  }

  /** Waits for the next reply, or returns null after [AWAIT_TIMEOUT_MS]. */
  private fun BlockingQueue<String>.awaitNext(): String? = poll(AWAIT_TIMEOUT_MS, TimeUnit.MILLISECONDS)

  companion object {
    private const val MARKER = "ORDERING-MARKER"
  }
}
