// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.util

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.progress.runBlockingMaybeCancellable
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.plugins.terminal.TerminalEngine
import org.jetbrains.plugins.terminal.TerminalOptionsProvider
import org.jetbrains.plugins.terminal.session.impl.StyleRange
import org.jetbrains.plugins.terminal.session.impl.TerminalOutputModelState
import org.jetbrains.plugins.terminal.settings.TerminalWorkspaceOptionsProvider
import org.jetbrains.plugins.terminal.view.TerminalOutputModel
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModel
import org.jetbrains.plugins.terminal.view.impl.MutableTerminalOutputModelImpl
import java.awt.KeyboardFocusManager
import java.nio.file.Path
import kotlin.reflect.KMutableProperty0

@ApiStatus.Internal
object TerminalTestUtil {
  fun createOutputModel(maxLength: Int = 0): MutableTerminalOutputModelImpl {
    val document = DocumentImpl("", true)
    return MutableTerminalOutputModelImpl(document, maxLength)
  }

  val TerminalOutputModel.text: String
    get() = getText(startOffset, endOffset).toString()

  suspend fun MutableTerminalOutputModel.update(absoluteLineIndex: Long, text: String, styles: List<StyleRange> = emptyList()) {
    updateOutputModel { updateContent(absoluteLineIndex, text, styles) }
  }

  suspend fun MutableTerminalOutputModel.replace(relativeStartOffset: Int, length: Int, text: String, styles: List<StyleRange> = emptyList()) {
    updateOutputModel { replaceContent(startOffset + relativeStartOffset.toLong(), length, text, styles) }
  }

  suspend fun MutableTerminalOutputModel.updateCursor(absoluteLineIndex: Long, column: Int) {
    updateOutputModel { updateCursorPosition(absoluteLineIndex, column) }
  }

  suspend fun MutableTerminalOutputModel.restore(state: TerminalOutputModelState) {
    updateOutputModel { restoreFromState(state) }
  }

  private suspend fun updateOutputModel(action: () -> Unit) {
    withContext(Dispatchers.EDT) {
      action()
    }
  }

  /**
   * Updates the terminal engine value to [engine], but returns the previous value on [parentDisposable] dispose.
   */
  fun setTerminalEngineForTest(engine: TerminalEngine, parentDisposable: Disposable) {
    val options = TerminalOptionsProvider.instance
    val prevValue = options.terminalEngine
    options.terminalEngine = engine
    Disposer.register(parentDisposable) {
      options.terminalEngine = prevValue
    }
  }

  fun <V> KMutableProperty0<V>.setValueInTest(newValue: V, disposable: Disposable) {
    val prevValue = this.get()
    this.set(newValue)
    Disposer.register(disposable) {
      this.set(prevValue)
    }
  }

  /** Sets the start options of the workspace of [project], and sets the previous values back when [disposable] ends. */
  fun setStartOptionsInTest(project: Project, startingDirectory: Path?, shellCommandLine: String?, disposable: Disposable) {
    val options = TerminalWorkspaceOptionsProvider.getInstance(project)
    runBlockingMaybeCancellable {
      val prevStartingDirectory = options.startingDirectory
      val prevShellCommandLine = options.getShellCommandLine()
      options.updateStartOptions(startingDirectory, shellCommandLine)
      Disposer.register(disposable) {
        runBlockingMaybeCancellable { options.updateStartOptions(prevStartingDirectory, prevShellCommandLine) }
      }
    }
  }

  /**
   * Can be used to provide parameter values for a parameterized test.
   */
  fun enginesWithCompletionSupport(): List<TerminalEngine> {
    return listOf(TerminalEngine.REWORKED, TerminalEngine.NEW_TERMINAL)
  }

  /**
   * Replaces the keyboard focus manager with [focusManager]. The original focus manager is restored
   * when [parentDisposable] is disposed.
   */
  fun replaceKeyboardFocusManager(parentDisposable: Disposable, focusManager: KeyboardFocusManager) {
    val originalFocusManager = KeyboardFocusManager.getCurrentKeyboardFocusManager()
    Disposer.register(parentDisposable) {
      KeyboardFocusManager.setCurrentKeyboardFocusManager(originalFocusManager)
    }
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focusManager)
  }
}