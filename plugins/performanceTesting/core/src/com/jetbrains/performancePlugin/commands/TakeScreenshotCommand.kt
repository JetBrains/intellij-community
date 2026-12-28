// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.asContextElement
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.playback.PlaybackContext
import com.intellij.openapi.ui.playback.commands.PlaybackCommandCoroutineAdapter
import com.intellij.util.io.PreemptiveSafeFileOutputStream
import com.intellij.util.io.createDirectories
import com.intellij.util.system.OS
import com.intellij.util.ui.ImageUtil
import com.intellij.util.ui.StartupUiUtil
import com.jetbrains.performancePlugin.LogDirHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.awt.AWTException
import java.awt.Component
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.Window
import java.awt.image.BufferedImage
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.time.Duration.Companion.seconds

private val LOG: Logger
  get() = logger<TakeScreenshotCommand>()

private val screenshotSequence = AtomicInteger(1)

/**
 * The system property that selects the desktop portal as the way to take a screenshot of the whole screen of a Wayland session.
 * Without the property, `java.awt.Robot` takes the screenshot, and [takeFullScreenshot] takes none in a Wayland session.
 *
 * The backend of the portal takes the screenshot and does not ask the user, see [savePortalScreenshot].
 * Thus only the test infrastructure sets the property, and only on a CI server, see `com.intellij.ide.starter.runner.TestContainer`.
 */
private const val PORTAL_SCREENSHOT_PROPERTY = "ide.performance.screenshot.wayland.portal"

/**
 * Command takes screenshot.
 * Takes JPG screenshot of current screen to subfolder
 * (or if empty parameter is specified, the file will be stored under the LOG dir).
 *
 *
 * Syntax: %takeScreenshot <path_to_subfolder_if_needed>
 * Example: %takeScreenshot onExit
</fullPathToFile> */
class TakeScreenshotCommand(text: String, line: Int) : PlaybackCommandCoroutineAdapter(text, line) {

  @Suppress("UNUSED") //Needs for Driver
  constructor() : this("", 0)

  companion object {
    const val PREFIX: String = CMD_PREFIX + "takeScreenshot"
  }

  override suspend fun doExecute(context: PlaybackContext) {
    takeScreenshotOfAllWindows(extractCommandArgument(PREFIX).ifEmpty { "beforeExit" })
  }

  @Suppress("UNUSED") //Needs for Driver
  fun takeScreenshot(childFolder: String?) {
    runBlocking { takeScreenshotOfAllWindows(childFolder) }
  }
}

/**
 * Takes a screenshot of the whole screen, and writes it to [fullPathToFile].
 *
 * `java.awt.Robot` takes the screenshot, unless [PORTAL_SCREENSHOT_PROPERTY] selects the desktop portal for a Wayland session.
 * The portal gives a PNG file, so [formatName] has no effect then.
 */
fun takeScreenshotOfScreen(fullPathToFile: String, formatName: String = "jpg") {
  if (isWaylandPortalScreenshotEnabled()) {
    takeScreenshotWithPortal(Path(fullPathToFile))
  }
  else {
    takeScreenshotWithAwtRobot(fullPathToFile, formatName)
  }
}

private fun takeScreenshotWithPortal(file: Path) {
  try {
    savePortalScreenshot(file)
    LOG.info("Screenshot saved: ${file.absolutePathString()}")
  }
  catch (e: Exception) {
    LOG.warn("Cannot take a screenshot through the desktop portal", e)
  }
}

private fun isWaylandPortalScreenshotEnabled(): Boolean =
  StartupUiUtil.isWayland && System.getProperty(PORTAL_SCREENSHOT_PROPERTY).toBoolean()

fun takeScreenshotWithAwtRobot(fullPathToFile: String, formatName: String = "jpg") {
  val image = captureScreenWithAwtRobot() ?: return
  writeScreenshot(image, formatName, Path(fullPathToFile))
}

private fun captureScreenWithAwtRobot(): BufferedImage? {
  try {
    return Robot().createScreenCapture(Rectangle(Toolkit.getDefaultToolkit().screenSize))
  }
  catch (e: AWTException) {
    LOG.info("Exceptions occurs at attempt to create Robot for taking screenshot")
    LOG.info(e)
    return null
  }
}

private fun writeScreenshot(image: BufferedImage, formatName: String, file: Path) {
  try {
    writeScreenshotAtomically(image, formatName, file)
    if (file.exists()) {
      LOG.info("Screenshot saved: ${file.absolutePathString()}")
    }
  }
  catch (e: IOException) {
    LOG.info("Exceptions occurs at attempt to write screenshot to file")
    LOG.info(e)
  }
}

/**
 * Publishes the image only after encoding succeeds. Aborts the temporary output if encoding fails.
 *
 * The IDE can encode a screenshot while a separate test process collects attachments.
 * Encoding uses a `.tmp` file. An atomic rename publishes the completed image at [file].
 * Screenshot collectors must ignore `.tmp` files and `~` backups.
 * IDE Starter's `com.intellij.ide.starter.report.TimeoutAnalyzer` follows this convention for timeout screenshots.
 * See [AT-5703](https://youtrack.jetbrains.com/issue/AT-5703).
 *
 * [ImageIO.write] returns `false` when no registered writer supports [formatName] and the image type.
 * It can also throw an [IOException] during encoding.
 *
 * Concurrent calls must use different target paths. Callers must serialize writes to the same [file].
 */
internal fun writeScreenshotAtomically(image: BufferedImage, formatName: String, file: Path) {
  val output = PreemptiveSafeFileOutputStream(file)
  var complete = false
  try {
    val buffered = BufferedOutputStream(output, 64 * 1024)
    if (!ImageIO.write(image, formatName, buffered)) {
      throw IOException("No image writer for $formatName")
    }
    buffered.flush()
    complete = true
  }
  finally {
    if (complete) output.close()
    else output.abort()
  }
}

private fun isBlack(image: BufferedImage): Boolean {
  val row = IntArray(image.width)
  for (y in 0 until image.height) {
    image.getRGB(0, y, image.width, 1, row, 0, image.width)
    if (row.any { (it and 0xFFFFFF) != 0 }) return false
  }
  return true
}

// paints each showing window at its place on the screen
private fun paintShowingWindows(width: Int, height: Int): BufferedImage {
  val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
  // on the EDT, invokeAndWait paints at once
  ApplicationManager.getApplication().invokeAndWait({ paintShowingWindowsInto(image) }, ModalityState.any())
  return image
}

private fun paintShowingWindowsInto(image: BufferedImage) {
  val graphics = image.createGraphics()
  try {
    // the order of creation, so that a dialog or a popup is usually painted over its frame
    for (window in Window.getWindows()) {
      if (!window.isShowing || window.width == 0 || window.height == 0) continue
      val location = window.locationOnScreen
      val windowGraphics = graphics.create(location.x, location.y, window.width, window.height)
      try {
        window.paint(windowGraphics)
      }
      finally {
        windowGraphics.dispose()
      }
    }
  }
  finally {
    graphics.dispose()
  }
}

suspend fun captureComponent(component: Component, file: Path) {
  if (component.width == 0 || component.height == 0) {
    LOG.info(component.name + " has zero size, skipping")
    LOG.info(component.javaClass.toString())
    return
  }
  val image = ImageUtil.createImage(component.width, component.height, BufferedImage.TYPE_INT_ARGB)
  val g: Graphics2D = image.createGraphics()
  component.paint(g)
  withContext(Dispatchers.IO) {
    try {
      writeScreenshotAtomically(image, "png", file)
    }
    catch (e: IOException) {
      LOG.info(e)
    }
  }
  g.dispose()
}

fun getNextFolder(base: Path): Path {
  val counter = "%03d".format(screenshotSequence.getAndIncrement())
  val folder = base.resolveSibling("${counter}_${base.name}")
  try {
    folder.createDirectories()
  }
  catch (e: IOException) {
    LOG.info("Cannot create the folder for screenshots: $folder", e)
  }
  return folder
}

@Suppress("SSBasedInspection")
internal fun takeScreenshotOfAllWindowsBlocking(childFolder: String? = null) {
  runBlocking { takeScreenshotOfAllWindows(childFolder) }
}

internal fun takeFullScreenshot(childFolder: String? = null): String? {
  // don't try to take a screenshot when IDE in a headless mode
  if (ApplicationManager.getApplication().isHeadlessEnvironment) return null
  val usePortal = isWaylandPortalScreenshotEnabled()
  // On Wayland, `java.awt.Robot` triggers system dialog about granting permissions each time, and it can't be disabled.
  if (StartupUiUtil.isWayland && !usePortal) return null

  var screenshotPath = LogDirHandler.currentLogDir().resolve("screenshots").resolve(childFolder ?: "default")
  screenshotPath = getNextFolder(screenshotPath)
  val screenshotPathWithFile = screenshotPath.resolve("full_screen.png")
  if (usePortal) {
    takeScreenshotWithPortal(screenshotPathWithFile)
  }
  else {
    val screenCapture = captureScreenWithAwtRobot() ?: return null
    // the screen capture is black when the IDE runs on a desktop that is not on the screen, such as a hidden Windows desktop
    val image = if (isBlack(screenCapture)) paintShowingWindows(screenCapture.width, screenCapture.height) else screenCapture
    writeScreenshot(image, "png", screenshotPathWithFile)
  }
  if (screenshotPathWithFile.exists()) {
    return screenshotPathWithFile.absolutePathString()
  }
  return null
}

internal suspend fun takeScreenshotOfAllWindows(childFolder: String? = null) {
  // don't try to take a screenshot when IDE in a headless mode
  if (ApplicationManager.getApplication().isHeadlessEnvironment) return

  val projects = ProjectManager.getInstance().openProjects.filterNot { it.isDisposed }
  var screenshotPath = LogDirHandler.currentLogDir().resolve("screenshots").resolve(childFolder ?: "default")
  screenshotPath = getNextFolder(screenshotPath)

  for (project in projects) {
    try {
      withTimeout(30.seconds) {
        withContext(Dispatchers.EDT + ModalityState.any().asContextElement()) {
          val prefix = if (projects.size == 1) "" else "${project.name}_"
          for (it in Window.getWindows()) {
            LOG.info("Capturing screenshot of ${it.javaClass}")
            val file = screenshotPath.resolve(prefix + it.name + ".png")

            captureComponent(it, file)

            LOG.warn("Screenshot saved to:\n" + toLoggedImageLink(file))
          }
        }
      }
    }
    catch (e: TimeoutCancellationException) {
      LOG.info(e)
    }
  }
}

private fun toLoggedImageLink(file: Path): String {
  // makes is possible to open image from console output
  if (OS.CURRENT == OS.Windows) {
    return "file:///" + file.absolutePathString().replace('\\', '/')
  }
  return "file://" + file.absolutePathString()
}
