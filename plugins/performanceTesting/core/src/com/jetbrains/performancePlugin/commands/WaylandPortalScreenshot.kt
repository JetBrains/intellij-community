// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.platform.eel.provider.localEel
import com.intellij.platform.eel.provider.utils.awaitProcessResult
import com.intellij.platform.eel.provider.utils.stderrString
import com.intellij.platform.eel.provider.utils.stdoutString
import com.intellij.platform.eel.spawnProcess
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

private const val BACKEND_BUS = "org.freedesktop.impl.portal.desktop.gnome"
private const val BACKEND_PATH = "/org/freedesktop/portal/desktop"
private const val SCREENSHOT_METHOD = "org.freedesktop.impl.portal.Screenshot.Screenshot"

/** The time that `gdbus` waits for the answer of the backend, in seconds. */
private const val CALL_TIMEOUT_SECONDS = 10

/** The time after which this process stops a `gdbus` that did not end by itself. */
private val PROCESS_TIMEOUT = 15.seconds

/** The file of the screenshot in the answer of the backend, such as `(uint32 0, {'uri': <'file:///home/user/Pictures/Screenshot.png'>})`. */
private val URI_PATTERN = Regex("""'uri': <'([^']+)'>""")

private val requestSequence = AtomicInteger(1)

/**
 * Takes a screenshot of the whole screen of a GNOME session on Wayland, and moves it to [target].
 * The screenshot is a PNG file.
 *
 * It asks the GNOME backend of the desktop portal with one `gdbus call`, so the IDE needs no D-Bus library.
 * The backend gives the file as the result of the call.
 * The portal itself gives it in a signal to the connection of the caller, and `gdbus call` closes that connection before the signal.
 *
 * The option `permission_store_checked` tells the backend that the portal has the permission of the user.
 * The backend then shows no dialog, so the caller must have another reason to take the screenshot with no question.
 *
 * It throws when the backend gives no screenshot.
 */
internal fun savePortalScreenshot(target: Path) {
  // The backend registers the request at this path. The path must be unique among the requests that are open.
  val requestPath = "$BACKEND_PATH/request/ide/screenshot_${ProcessHandle.current().pid()}_${requestSequence.getAndIncrement()}"
  val answer = callBackend("objectpath '$requestPath'", "''", "''", "{'interactive': <false>, 'permission_store_checked': <true>}")
  val uri = URI_PATTERN.find(answer)?.groupValues?.get(1) ?: error("The portal backend gave no screenshot: $answer")
  // The backend saves the screenshot to a file of its own choice.
  val savedFile = Path.of(URI.create(uri))
  // The rename publishes the complete file at once, see `writeScreenshotAtomically`. The first move can be a copy from another file system.
  val temporaryFile = target.resolveSibling("${target.fileName}.tmp")
  Files.move(savedFile, temporaryFile, StandardCopyOption.REPLACE_EXISTING)
  Files.move(temporaryFile, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
}

/** Calls the screenshot method of the backend with [arguments] in the text format of GVariant, and returns the answer of `gdbus`. */
@Suppress("SSBasedInspection") // A caller can be on the EDT, and `runBlockingCancellable` is forbidden there.
private fun callBackend(vararg arguments: String): String = runBlocking {
  // The scope owns the process. So each exit with an exception kills the process, also the timeout and an interrupt of the thread.
  val process = localEel.exec.spawnProcess(
    "gdbus", "call", "--session", "--timeout", CALL_TIMEOUT_SECONDS.toString(),
    "--dest", BACKEND_BUS, "--object-path", BACKEND_PATH, "--method", SCREENSHOT_METHOD, *arguments,
  ).scope(this).eelIt()
  val result = withTimeoutOrNull(PROCESS_TIMEOUT) { process.awaitProcessResult() }
               ?: error("'gdbus' did not end in $PROCESS_TIMEOUT")
  check(result.exitCode == 0) { "'gdbus' ended with the exit code ${result.exitCode}: ${result.stdoutString} ${result.stderrString}" }
  result.stdoutString
}
