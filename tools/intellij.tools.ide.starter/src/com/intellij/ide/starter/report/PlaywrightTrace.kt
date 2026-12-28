// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter.report

import com.fasterxml.jackson.databind.ObjectMapper
import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.tools.ide.util.common.logError
import com.intellij.tools.ide.util.common.logOutput
import org.jetbrains.annotations.ApiStatus
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.io.path.outputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val PAGE = "page@driver"
private const val FRAME = "frame@driver"
private const val SCREEN = "https://driver.invalid/"
private val NESTED_SNAPSHOT_INTERVAL = 50.milliseconds

/**
 * Records synchronous steps in the version 8 format of the Playwright Trace Viewer.
 * Each snapshot shows one PNG from [screenshot]. The viewer resolves its URL through the resource entries in `trace.network`.
 * A late screenshot keeps the time and the step of its request. Only one request can run at a time.
 * Nested steps can share a PNG when they start together or finish together within 50 ms. Failures request a fresh screenshot.
 * A failed screenshot is left out, and the next step requests a new one.
 * [close] writes the timeline and the resource entries to [archive].
 */
@ApiStatus.Internal
class PlaywrightTrace(
  reportsDir: Path,
  title: String,
  private val frameClock: TimeSource = TimeSource.Monotonic,
  private val timeout: Duration = 5.seconds,
  private val screenshot: () -> CompletableFuture<Path?>,
) : AutoCloseable {
  companion object {
    const val SCREENSHOT_FOLDER: String = "driverTrace"
  }

  private class Capture(val event: MutableMap<String, Any>, val timestamp: Double, val result: CompletableFuture<Path?>)
  private class Frame(val phase: String, val resource: String, val viewport: Map<String, Int>, val savedAt: TimeMark)

  val archive: Path = newArchive(reportsDir)
  private val zip = ZipOutputStream(archive.outputStream().buffered())
  private val resourceBase = "$SCREEN${UUID.randomUUID()}/"
  private val start = TimeSource.Monotonic.markNow()
  private val wallTime = System.currentTimeMillis()
  private val events = mutableListOf<Map<String, Any>>()
  private val resources = mutableListOf<String>()
  private var parent: String? = null
  private var sequence = 0
  private var captureFailed = false
  private var pending: Capture? = null
  private var lastFrame: Frame? = null

  init {
    event("context-options", "version" to 8, "origin" to "library", "title" to title,
          "contextId" to "context@driver", "browserName" to "", "options" to emptyMap<String, String>(),
          "platform" to System.getProperty("os.name"), "sdkLanguage" to "java", "wallTime" to wallTime, "monotonicTime" to 0)
    zip.setLevel(Deflater.NO_COMPRESSION)
  }

  private fun time(): Double = start.elapsedNow().inWholeNanoseconds / 1_000_000.0

  fun <T> step(name: String, action: () -> T): T {
    val id = "call@${++sequence}"
    val outer = parent
    val before = event("before", "callId" to id, "parentId" to outer, "pageId" to PAGE, "title" to name,
                       "class" to "Tracing", "method" to "tracingGroup", "params" to emptyMap<String, String>())
    processScreenshots(before)
    before["startTime"] = time()
    parent = id
    val result = runCatching(action)
    parent = outer
    val end = time()
    val error = result.exceptionOrNull()?.let {
      mapOf("name" to it.javaClass.name, "message" to it.message.orEmpty(), "stack" to it.stackTraceToString())
    }
    processScreenshots(event("after", "callId" to id, "endTime" to end, "error" to error))
    return result.getOrThrow()
  }

  private fun event(type: String, vararg fields: Pair<String, Any?>): MutableMap<String, Any> {
    val event = mutableMapOf<String, Any>("type" to type)
    for ((key, value) in fields) {
      if (value != null) event[key] = value
    }
    events.add(event)
    return event
  }

  private fun processScreenshots(action: MutableMap<String, Any>? = null) {
    if (pending?.result?.isDone == false) return
    pending?.let { late -> tryCapture { saveSnapshot(late) } }
    if (action == null) return
    val frame = lastFrame
    if (frame != null && frame.phase == action["type"] && "error" !in action &&
        frame.savedAt.elapsedNow() < NESTED_SNAPSHOT_INTERVAL) {
      addSnapshot(action, time(), frame)
      return
    }
    lastFrame = null
    tryCapture {
      val capture = Capture(action, time(), screenshot())
      pending = capture
      lastFrame = saveSnapshot(capture)
    }
  }

  private fun tryCapture(capture: () -> Unit) {
    try {
      capture()
      captureFailed = false
    }
    catch (_: TimeoutException) {
      logOutput("The Driver trace still waits for a screenshot after $timeout. The test continues.")
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      if (e is InterruptedException) Thread.currentThread().interrupt()
      if (pending?.result?.isDone == true) pending = null
      // A closed IDE fails each capture. Log only the first failure in a row.
      if (!captureFailed) logError("Cannot capture the screen for the Driver trace", e)
      captureFailed = true
    }
  }

  private fun saveSnapshot(capture: Capture): Frame? {
    val path = capture.result.get(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)
    pending = null
    val viewport = readViewport(path ?: return null) ?: return null
    val phase = capture.event.getValue("type") as String
    val resource = "$phase@${capture.event.getValue("callId")}.png"
    zip.putNextEntry(ZipEntry("resources/$resource"))
    Files.copy(path, zip)
    zip.closeEntry()
    resources.add(resource)

    val frame = Frame(phase, resource, viewport, frameClock.markNow())
    addSnapshot(capture.event, capture.timestamp, frame)
    return frame.takeUnless { "error" in capture.event }
  }

  private fun addSnapshot(action: MutableMap<String, Any>, timestamp: Double, frame: Frame) {
    val resource = frame.resource
    val viewport = frame.viewport
    val id = action.getValue("callId")
    val name = "${frame.phase}@$id"
    action["${frame.phase}Snapshot"] = name
    event("screencast-frame", "pageId" to PAGE, "sha1" to resource, "timestamp" to timestamp,
          "width" to viewport.getValue("width"), "height" to viewport.getValue("height"))
    val image = listOf("IMG", mapOf("src" to resourceBase + resource, "style" to "display:block"))
    val body = listOf("BODY", mapOf("style" to "margin:0"), image)
    event("frame-snapshot", "snapshot" to mapOf(
      "callId" to id, "snapshotName" to name, "pageId" to PAGE, "frameId" to FRAME,
      "frameUrl" to SCREEN, "isMainFrame" to true, "doctype" to "html",
      "timestamp" to timestamp, "wallTime" to wallTime + timestamp.toLong(), "collectionTime" to 0,
      "viewport" to viewport, "html" to listOf("HTML", emptyMap<String, String>(), body),
      "resourceOverrides" to emptyList<String>(),
    ))
  }

  override fun close() {
    try {
      zip.use {
        processScreenshots()
        zip.setLevel(Deflater.DEFAULT_COMPRESSION)
        val mapper = ObjectMapper()
        zip.putNextEntry(ZipEntry("trace.trace"))
        for (event in events) {
          zip.write(mapper.writeValueAsBytes(event))
          zip.write('\n'.code)
        }
        zip.putNextEntry(ZipEntry("trace.network"))
        for (resource in resources) {
          zip.write(mapper.writeValueAsBytes(resourceEvent(resource)))
          zip.write('\n'.code)
        }
      }
    }
    catch (e: Exception) {
      rethrowControlFlowException(e)
      Files.deleteIfExists(archive)
      throw e
    }
  }

  private fun resourceEvent(resource: String): Map<String, Any> = mapOf(
    "type" to "resource-snapshot",
    "snapshot" to mapOf(
      "_frameref" to FRAME, "_monotonicTime" to 0, "time" to 0,
      "request" to mapOf("method" to "GET", "url" to resourceBase + resource, "headers" to emptyList<String>()),
      "response" to mapOf("status" to 200, "statusText" to "OK", "headers" to emptyList<String>(),
                          "content" to mapOf("mimeType" to "image/png", "_sha1" to resource)),
    ),
  )
}

private fun readViewport(path: Path): Map<String, Int>? {
  val input = ImageIO.createImageInputStream(path.toFile()) ?: return null
  input.use {
    val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
    try {
      reader.input = input
      return mapOf("width" to reader.getWidth(0), "height" to reader.getHeight(0))
    }
    finally {
      reader.dispose()
    }
  }
}

private fun newArchive(directory: Path): Path {
  var number = 1
  while (true) {
    val name = if (number == 1) "trace.zip" else "trace-$number.zip"
    try {
      return Files.createFile(directory.resolve(name))
    }
    catch (_: FileAlreadyExistsException) {
      number++
    }
  }
}
