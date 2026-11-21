// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.util

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.platform.util.coroutines.childScope
import com.intellij.terminal.actions.TerminalPlatformDataKeys
import com.intellij.terminal.frontend.view.TerminalView
import com.intellij.terminal.frontend.view.activeOutputModel
import com.intellij.terminal.frontend.view.impl.TerminalInput
import com.intellij.terminal.frontend.view.impl.TerminalViewImpl
import com.intellij.terminal.tests.reworked.util.TerminalTestUtil.text
import com.intellij.terminal.tests.reworked.util.TerminalViewFixture.Companion.POLL_INTERVAL
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.dispatchAllEventsInIdeEventQueue
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.jediterm.core.util.TermSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.JBTerminalSystemSettingsProvider
import org.jetbrains.plugins.terminal.TerminalEmulatorType
import org.jetbrains.plugins.terminal.session.impl.TerminalSession
import org.jetbrains.plugins.terminal.util.getNow
import org.jetbrains.plugins.terminal.util.terminalProjectScope
import org.jetbrains.plugins.terminal.view.TerminalContentChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalCursorOffsetChangeEvent
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.TerminalOutputModelListener
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.jetbrains.plugins.terminal.view.shellIntegration.TerminalBlocksModel
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A real [TerminalViewImpl] connected to a loopback-backed production `TerminalSession` - no real shell process -
 * so a test can drive the whole frontend pipeline (session, output model, UI) the way production does.
 *
 * [emulatorType] selects the VT emulator ([TerminalEmulatorType.JediTerm] or [TerminalEmulatorType.Ghostty])
 * driving the session.
 *
 * Other terminal test modules use the fixture too, so it is public.
 */
@ApiStatus.Internal
class TerminalViewFixture(private val project: Project, emulatorType: TerminalEmulatorType) : AutoCloseable {
  private val scope = terminalProjectScope(project).childScope("TerminalViewFixture")

  val session: TerminalSession
  val connector: LoopbackTtyConnector
  val view: TerminalViewImpl

  /** The editor that shows the active buffer of [view]. */
  val activeEditor: EditorImpl
    get() = if (view.isAlternateScreenBuffer) checkNotNull(view.alternateBufferEditorDeferred.getNow()) else view.outputEditor

  init {
    val (session, connector) = TerminalSessionTestUtil.createLoopbackTerminalSession(project, scope, emulatorType)
    this.session = session
    this.connector = connector

    view = TerminalViewImpl(project, JBTerminalSystemSettingsProvider(), null, scope)
    view.connectToSession(session)
  }

  /**
   * Resizes the terminal to fit exactly [columns] by [rows] characters, the way a real window resize would:
   * [TerminalViewImpl] itself notices the new size and reports it to the session instead of a test constructing a resize event by hand.
   *
   * Does not wait for the session to apply it. Use [resizeAndAwait] to assert a model state afterward.
   */
  @RequiresEdt
  fun resize(columns: Int, rows: Int) {
    val editor = activeEditor
    val characterGrid = checkNotNull(editor.characterGrid) { "Character grid is not initialized" }
    EditorTestUtil.setEditorVisibleSizeInPixels(
      editor,
      ceil(columns * characterGrid.charWidth).toInt(),
      rows * editor.lineHeight
    )

    // The viewport change above isn't a resize of the editor's container that TerminalViewImpl listens on, so nudge
    // that separately; its listener re-reads the (already correct) grid size from the editor and reports it, exactly
    // as it would for a real window resize.
    val container = checkNotNull(editor.component.parent) { "The editor is not added to the terminal view" }
    container.setSize(container.width + 1, container.height + 1)
    dispatchAllEventsInIdeEventQueue()
  }

  @RequiresEdt
  fun invokeAction(actionId: String) {
    val action = ActionManager.getInstance().getAction(actionId) ?: error("Unknown action: $actionId")
    val editor = activeEditor
    val context = SimpleDataContext.builder()
      .add(CommonDataKeys.PROJECT, project)
      .add(TerminalPlatformDataKeys.EDITOR_KEY, editor)
      .add(TerminalOutputModel.DATA_KEY, view.activeOutputModel())
      .add(TerminalView.DATA_KEY, view)
      .add(TerminalInput.DATA_KEY, editor.getUserData(TerminalInput.KEY))
      .build()
    val event = AnActionEvent.createEvent(action, context, null, "", ActionUiKind.NONE, null)
    ActionUtil.updateAction(action, event)
    assertThat(event.presentation.isEnabledAndVisible)
      .describedAs("$actionId was not enabled and visible when invoked")
      .isTrue()
    ActionUtil.performAction(action, event)
  }

  /**
   * Resizes to [columns] by [rows], then waits until the resize really landed: the session reported the
   * new size to the pty, and the active output model applied a content update for it.
   */
  suspend fun resizeAndAwait(columns: Int, rows: Int, timeout: Duration = 5.seconds) {
    val model = view.activeOutputModel()
    val contentChanged = CompletableDeferred<Unit>()
    val listenerDisposable = Disposer.newDisposable()
    model.addListener(listenerDisposable, object : TerminalOutputModelListener {
      override fun afterContentChanged(event: TerminalContentChangeEvent) {
        contentChanged.complete(Unit)
      }
    })
    try {
      resize(columns, rows)
      awaitReportedSize(TermSize(columns, rows), timeout)
      withTimeoutOrNull(timeout) { contentChanged.await() }
      ?: error("the resize to ${columns}x$rows reached the pty, but $model never applied an update for it")
    }
    finally {
      Disposer.dispose(listenerDisposable)
    }
  }

  /**
   * Resizes to [columns] by [rows], then waits until the session reports the new size to the pty.
   * Unlike [resizeAndAwait], it does not wait for a content update.
   * The JediTerm session reports the size only after it resizes its text buffer.
   */
  suspend fun resizeAndAwaitReportedSize(columns: Int, rows: Int, timeout: Duration = 5.seconds) {
    resize(columns, rows)
    awaitReportedSize(TermSize(columns, rows), timeout)
  }

  /**
   * Suspends until the session asks the pty for [expected]. Drains the sizes reported before it, so an
   * earlier resize in the same case cannot satisfy this one.
   */
  private suspend fun awaitReportedSize(expected: TermSize, timeout: Duration) {
    val seen = ArrayList<TermSize>()
    val found = withTimeoutOrNull(timeout) {
      var reported: TermSize? = null
      while (reported != expected) {
        // The poll blocks, so it must not run on the EDT: the session controller applies its events
        // there, and a blocked EDT would stop the very update this waits for.
        reported = withContext(Dispatchers.IO) {
          connector.awaitResize(REPORTED_SIZE_POLL_INTERVAL.inWholeMilliseconds)
        }
        if (reported != null && reported != expected) {
          seen.add(reported)
        }
      }
      true
    }
    assertThat(found)
      .describedAs("the session never asked the pty for $expected; it asked for $seen")
      .isTrue()
  }

  /**
   * Runs [action], then suspends until the session handles every input event that the view sent before, and the events of [action].
   * The session handles the input events in order, so it writes [INPUT_BARRIER] to the pty only after them.
   * Returns the writes to the pty before [INPUT_BARRIER], in order.
   * The recording starts before [action], because the session can write for an event of [action] before this function sends
   * [INPUT_BARRIER].
   * [LoopbackTtyConnector.responseHandler] is replaced while this function waits.
   */
  suspend fun awaitInputEventsHandled(timeout: Duration = 5.seconds, action: () -> Unit = {}): List<String> {
    val previousHandler = connector.responseHandler
    val written = LinkedBlockingQueue<String>()
    connector.responseHandler = { bytes -> written.add(String(bytes, Charsets.UTF_8)) }
    try {
      action()
      view.sendText(INPUT_BARRIER)
      val writtenBefore = ArrayList<String>()
      // The polls block, so they must not run on the EDT.
      withContext(Dispatchers.IO) {
        while (true) {
          val next = written.poll(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
          assertThat(next).describedAs("the session never wrote the input barrier to the pty; it wrote $writtenBefore").isNotNull()
          if (next == INPUT_BARRIER) break
          writtenBefore.add(next!!)
        }
      }
      return writtenBefore
    }
    finally {
      connector.responseHandler = previousHandler
    }
  }

  /**
   * Suspends until [condition] holds for [model] (by default, the currently active output buffer), checking
   * immediately and then again after every model change. Returns `false` if [timeout] elapses first.
   */
  suspend fun awaitOutputModelState(
    model: TerminalOutputModel = view.activeOutputModel(),
    timeout: Duration = 10.seconds,
    condition: (TerminalOutputModel) -> Boolean,
  ): Boolean {
    val result = withTimeoutOrNull(timeout) {
      suspendCancellableCoroutine { continuation ->
        if (condition(model)) {
          continuation.resume(Unit)
          return@suspendCancellableCoroutine
        }

        val disposable = Disposer.newDisposable()
        continuation.invokeOnCancellation { Disposer.dispose(disposable) }

        fun check() {
          if (condition(model)) {
            Disposer.dispose(disposable)
            continuation.resume(Unit)
          }
        }

        model.addListener(disposable, object : TerminalOutputModelListener {
          override fun afterContentChanged(event: TerminalContentChangeEvent) = check()
          override fun cursorOffsetChanged(event: TerminalCursorOffsetChangeEvent) = check()
        })
      }
    }
    return result != null
  }

  /**
   * Suspends until [condition] holds for [model], checking immediately and then again every
   * [POLL_INTERVAL]. Returns `false` if [timeout] elapses first.
   *
   * This polls on purpose. [org.jetbrains.plugins.terminal.view.shellIntegration.TerminalBlocksModelListener]
   * reports an added, a removed and a replaced block, but never an offset update - so a listener never sees
   * `commandStartOffset`, `outputStartOffset` or `exitCode` change on the active block.
   */
  suspend fun awaitBlocksModelState(
    model: TerminalBlocksModel,
    timeout: Duration = 10.seconds,
    condition: (TerminalBlocksModel) -> Boolean,
  ): Boolean {
    return awaitCondition(timeout) { condition(model) }
  }

  /**
   * Suspends until [condition] holds, checking immediately and then again every [POLL_INTERVAL].
   * Returns `false` if [timeout] elapses first.
   *
   * Use it for a state that has no listener, for example the markup of the editor.
   */
  suspend fun awaitCondition(timeout: Duration = 10.seconds, condition: () -> Boolean): Boolean {
    val result = withTimeoutOrNull(timeout) {
      while (!condition()) {
        delay(POLL_INTERVAL)
      }
    }
    return result != null
  }

  /** Like [awaitOutputModelState], but the condition is that [model] renders as [pattern]. */
  @Suppress("unused") // part of the fixture's contract; no current caller needs a styled/hyperlink pattern yet.
  internal suspend fun awaitOutputModelMatches(
    pattern: TerminalOutputPattern,
    model: TerminalOutputModel = view.activeOutputModel(),
    timeout: Duration = 10.seconds,
  ): Boolean {
    return awaitOutputModelState(model, timeout) {
      (it as MutableTerminalOutputModel).matches(pattern)
    }
  }

  override fun close() {
    scope.cancel()
  }

  companion object {
    /** How often [awaitCondition] re-checks its condition. */
    private val POLL_INTERVAL: Duration = 10.milliseconds

    /** How long [awaitReportedSize] waits on the connector queue before it checks the overall timeout. */
    private val REPORTED_SIZE_POLL_INTERVAL: Duration = 10.milliseconds

    /** The text that [awaitInputEventsHandled] sends through the view. */
    private const val INPUT_BARRIER: String = "input barrier"
  }
}

/** Awaits [condition] on [model] via [TerminalViewFixture.awaitOutputModelState] and asserts it was met. */
internal suspend fun TerminalViewFixture.assertOutputModelState(
  model: TerminalOutputModel,
  timeout: Duration = 10.seconds,
  condition: (TerminalOutputModel) -> Boolean,
) {
  assertThat(awaitOutputModelState(model, timeout, condition))
    .describedAs("the output model never satisfied the condition; it holds:\n${model.text}")
    .isTrue()
}

/** Awaits [condition] on [model] via [TerminalViewFixture.awaitBlocksModelState] and asserts it was met. */
internal suspend fun TerminalViewFixture.assertBlocksModelState(
  model: TerminalBlocksModel,
  timeout: Duration = 10.seconds,
  condition: (TerminalBlocksModel) -> Boolean,
) {
  assertThat(awaitBlocksModelState(model, timeout, condition))
    .describedAs("the blocks model never satisfied the condition; it holds:\n${model.blocks.joinToString("\n")}")
    .isTrue()
}
