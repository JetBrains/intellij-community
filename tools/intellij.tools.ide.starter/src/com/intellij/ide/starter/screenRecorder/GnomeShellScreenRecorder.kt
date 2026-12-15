// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter.screenRecorder

import com.intellij.ide.starter.utils.catchAll
import com.intellij.tools.ide.util.common.logOutput
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.types.Variant
import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.pathString

private const val SCREENCAST_BUS = "org.gnome.Shell.Screencast"
private const val SCREENCAST_PATH = "/org/gnome/Shell/Screencast"

/** The two values that `Screencast` returns. dbus-java calls the public constructor, so the class cannot be private. */
internal class ScreencastResult<A, B>(@field:Position(0) val success: A, @field:Position(1) val file: B) : Tuple()

/** dbus-java writes a wrong signature for a wildcard type, so [JvmSuppressWildcards] keeps the Kotlin wildcards out. */
@Suppress("FunctionName")
@DBusInterfaceName(SCREENCAST_BUS)
@JvmSuppressWildcards
private interface ScreencastService : DBusInterface {
  fun Screencast(fileTemplate: String, options: Map<String, Variant<*>>): ScreencastResult<Boolean, String>
  fun StopScreencast(): Boolean
}

/**
 * Records the screen of a GNOME session on Wayland with the screencast service of GNOME Shell.
 * The service shows no dialog. It selects the encoder, so the recording is an `mp4` file or a `webm` file.
 *
 * The service keeps one recording for each D-Bus connection, and stops the recording when the connection closes.
 * Thus this recorder has a connection of its own, and keeps it open until [stop].
 */
internal class GnomeShellScreenRecorder(recordingPath: Path, recordingFilePrefix: String) :
  IDEScreenRecorder(recordingPath, recordingFilePrefix) {
  private var connection: DBusConnection? = null

  override fun start() {
    check(!isStarted()) { "GNOME Shell screen recorder is already started" }

    ensureRecordingDirExists()
    catchAll("Start the screen recording of GNOME Shell") {
      val newConnection = DBusConnectionBuilder.forSessionBus().withShared(false).build()
      try {
        // The service adds the file extension. `%` starts an escape sequence in the file template.
        val fileTemplate = (recordingDir / recordingFilePrefix).pathString.replace("%", "%%")
        val result = newConnection.screencastService().Screencast(fileTemplate, emptyMap())
        check(result.success) { "GNOME Shell did not start the screen recording" }
        logOutput("GNOME Shell records the screen to ${result.file}")
        connection = newConnection
      }
      finally {
        if (connection !== newConnection) newConnection.close()
      }
    }
  }

  override fun stop() {
    val startedConnection = connection
    if (startedConnection == null) {
      logOutput("GNOME Shell screen recorder was not started")
      return
    }

    logOutput("GNOME Shell screen recorder: stopping")
    connection = null
    startedConnection.use {
      catchAll("Stop the screen recording of GNOME Shell") {
        check(it.screencastService().StopScreencast()) { "GNOME Shell had no screen recording to stop" }
      }
    }
  }

  override fun isStarted(): Boolean = connection != null

  private fun DBusConnection.screencastService(): ScreencastService =
    getRemoteObject(SCREENCAST_BUS, SCREENCAST_PATH, ScreencastService::class.java)
}
