// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.tests.eelHelpers.ttyAndExit

import org.jetbrains.annotations.TestOnly
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import com.sun.jna.Function
import com.sun.jna.Native
import com.sun.jna.NativeLibrary
import com.sun.jna.Platform
import sun.misc.Signal
import sun.misc.SignalHandler
import kotlin.system.exitProcess

@TestOnly
private object OnSigint : SignalHandler, Terminal.SignalHandler {
  override fun handle(sig: Signal?) {
    onSigInt()
  }

  override fun handle(signal: Terminal.Signal?) {
    onSigInt()
  }

  private fun onSigInt() {
    exitProcess(INTERRUPT_EXIT_CODE)
  }
}


/**
 * 1. prints hello into stderr
 * 2. prints tty and its size to stdout
 * 3. waits for command exit (exit 0) or sleep (sleep 15_000)
 * 4. installs signal for SIGINT to return 42
 */
@TestOnly
internal fun startTtyAndExitHelper() {

  // Exit once SIGINT sent without terminal
  Signal.handle(Signal("INT"), OnSigint)

  val terminal = TerminalBuilder.terminal()
  val terminalSize = if (terminal.type == Terminal.TYPE_DUMB) null else terminal.size

  // Exit once SIGINT sent with terminal
  terminal.handle(Terminal.Signal.INT, OnSigint)

  // Bazel's Windows test wrapper uses WaitableProcess::Create with handle_signals=false.
  // That path sets CREATE_NEW_PROCESS_GROUP:
  // https://github.com/bazelbuild/bazel/blob/9.0.0/src/main/native/windows/process.cc#L67-L185
  // Windows disables Ctrl+C for a new process group:
  // https://learn.microsoft.com/en-us/windows/win32/procthread/process-creation-flags#CREATE_NEW_PROCESS_GROUP
  // Child processes inherit the ignore setting, so a helper can ignore Ctrl+C even with a signal handler.
  //
  // SetConsoleCtrlHandler(NULL, FALSE) clears the ignore setting without installing a handler:
  // https://learn.microsoft.com/en-us/windows/console/setconsolectrlhandler#parameters
  // Reset it before tests create child processes so that they inherit enabled Ctrl+C handling.
  // Keep this opt-in because it also enables Ctrl+C for the test process itself.
  if (Platform.isWindows()) {
    val setConsoleCtrlHandler = NativeLibrary.getInstance("kernel32").getFunction("SetConsoleCtrlHandler", Function.ALT_CONVENTION)
    check(setConsoleCtrlHandler.invokeInt(arrayOf(null, false)) != 0) {
      "Failed to enable Ctrl+C: Windows error ${Native.getLastError()}"
    }
  }

  // The first thing to do is to print this to the stderr
  // print as chunks to emulate a slow process
  for (part in HELLO.chunked(2)) {
    System.err.print(part)
    System.err.flush()
    Thread.sleep(10)
  }
  System.err.print('\n')
  System.err.flush()

  val ttyState = TTYState(terminalSize?.let { Size(cols = it.columns, rows = it.rows) }, termName = System.getenv("TERM"))

  // Then, print terminal info to the stdout, again in chunks as in a slow process
  for (chunk in ttyState.serialize().chunked(2)) {
    print(chunk)
    System.out.flush()
  }
  println()
  System.out.flush()

  when (Command.valueOf(readln().trim().uppercase())) {
    Command.EXIT -> {
      exitProcess(GRACEFUL_EXIT_CODE)
    }
    Command.SLEEP -> {
      Thread.sleep(15_000)
    }
  }
}