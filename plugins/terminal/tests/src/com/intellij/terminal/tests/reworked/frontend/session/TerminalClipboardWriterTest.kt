// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.frontend.session

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UI
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.options.advanced.AdvancedSettings
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.emulator.TerminalClipboardLocation
import com.intellij.terminal.emulator.TerminalClipboardWrite
import com.intellij.terminal.emulator.TerminalClipboardWriteResult
import com.intellij.terminal.frontend.session.TerminalClipboardWriter
import com.intellij.terminal.frontend.session.TerminalClipboardWriterImpl
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.GraphicsEnvironment
import java.awt.datatransfer.DataFlavor
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * [TerminalClipboardWriterImpl]: the answer to a program that asks to write a clipboard, and the write itself.
 */
@TestApplication
internal class TerminalClipboardWriterTest {
  @TestDisposable
  private lateinit var testDisposable: Disposable

  @Test
  fun `a write to the standard clipboard is accepted with the setting on`(): Unit = runWriterTest { writer ->
    setClipboardWriteAllowed(true)

    assertThat(writer.check(TerminalClipboardLocation.STANDARD)).isEqualTo(TerminalClipboardWriteResult.ACCEPTED)
  }

  @Test
  fun `each write is denied with the setting off`(): Unit = runWriterTest { writer ->
    setClipboardWriteAllowed(false)

    for (location in TerminalClipboardLocation.entries) {
      assertThat(writer.check(location)).describedAs(location.name).isEqualTo(TerminalClipboardWriteResult.DENIED)
    }
  }

  @Test
  fun `a write to a selection is unsupported in a headless environment, which has no system selection`(): Unit = runWriterTest { writer ->
    assumeTrue(GraphicsEnvironment.isHeadless())
    setClipboardWriteAllowed(true)

    assertThat(writer.check(TerminalClipboardLocation.SELECTION)).isEqualTo(TerminalClipboardWriteResult.UNSUPPORTED)
    assertThat(writer.check(TerminalClipboardLocation.PRIMARY)).isEqualTo(TerminalClipboardWriteResult.UNSUPPORTED)
  }

  @Test
  fun `a write replaces the content of the clipboard`(): Unit = runWriterTest { writer ->
    CopyPasteManager.copyTextToClipboard("old")

    writer.write(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, "hello"))

    awaitClipboardText("hello")
  }

  @Test
  fun `a write with no text clears the clipboard`(): Unit = runWriterTest { writer ->
    CopyPasteManager.copyTextToClipboard("old")

    writer.write(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, null))

    awaitClipboardText("")
  }

  @Test
  fun `a newer write replaces a write that waits for the EDT`(): Unit = runWriterTest { writer ->
    CopyPasteManager.copyTextToClipboard("old")

    // A unique id: the clipboard history can hold the texts of an earlier run in the same JVM.
    val runId = UUID.randomUUID()
    val burst = List(10) { "burst $runId ${it + 1}" }
    // The writer needs the EDT to write the clipboard, so it writes nothing while this block holds the EDT.
    withContext(Dispatchers.UI + ModalityState.any().asContextElement()) {
      for (text in burst) {
        writer.write(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, text))
      }
    }

    awaitClipboardText(burst.last())
    // The clipboard history of the IDE keeps each content that the writer set. The writer can take one write
    // of the burst before the EDT is free. Each later write replaces the write that waits.
    val history = CopyPasteManager.getInstance().allContents.mapNotNull { it.getTransferData(DataFlavor.stringFlavor) as? String }
    assertThat(history).contains(burst.last())
    assertThat(history.filter { it in burst }).hasSizeLessThanOrEqualTo(2)
  }

  @Test
  fun `a write logs no error when a clipboard listener takes a read action`(): Unit = runWriterTest { writer ->
    val text = "hello"
    // The listener takes a read action, as `CopyPasteUtil.DefaultCopyPasteListener` of the platform does.
    val readActionDone = CompletableDeferred<Unit>()
    CopyPasteManager.getInstance().addContentChangedListener({ _, newContent ->
      if (newContent?.getTransferData(DataFlavor.stringFlavor) == text) {
        runReadActionBlocking {}
        readActionDone.complete(Unit)
      }
    }, testDisposable)
    // The writer catches the exception that a logged error throws in a test, so the test records the errors.
    val errors = CopyOnWriteArrayList<String>()
    val errorRecorder = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
        errors.add(message)
        return Action.NONE
      }
    }

    LoggedErrorProcessor.executeWith(errorRecorder).use {
      writer.write(TerminalClipboardWrite(TerminalClipboardLocation.STANDARD, text))
      readActionDone.await()
    }

    assertThat(errors).isEmpty()
  }

  /** Runs [test] with a new writer. The scope of the writer ends after [test]. */
  private fun runWriterTest(test: suspend (TerminalClipboardWriter) -> Unit): Unit = timeoutRunBlocking(30.seconds) {
    val writerScope = childScope("TerminalClipboardWriter", Dispatchers.Default)
    try {
      test(TerminalClipboardWriterImpl(writerScope))
    }
    finally {
      writerScope.cancel()
    }
  }

  /** Sets the setting that permits the clipboard writes until the end of the test. */
  private fun setClipboardWriteAllowed(value: Boolean) {
    val previousValue = AdvancedSettings.getBoolean(TerminalClipboardWriter.SETTING_ID)
    AdvancedSettings.setBoolean(TerminalClipboardWriter.SETTING_ID, value)
    Disposer.register(testDisposable) { AdvancedSettings.setBoolean(TerminalClipboardWriter.SETTING_ID, previousValue) }
  }

  private suspend fun awaitClipboardText(expected: String) {
    val arrived = withTimeoutOrNull(10.seconds) {
      while (clipboardText() != expected) {
        delay(10.milliseconds)
      }
    }
    assertThat(arrived).describedAs("the clipboard holds '${clipboardText()}', not '$expected'").isNotNull()
  }

  private fun clipboardText(): String? = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
}
