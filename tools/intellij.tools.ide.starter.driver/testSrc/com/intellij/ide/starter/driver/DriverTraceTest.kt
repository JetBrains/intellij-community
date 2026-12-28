// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.starter.driver

import com.intellij.driver.client.Driver
import com.intellij.driver.model.RdTarget
import com.intellij.driver.sdk.step
import com.intellij.driver.sdk.ui.DefaultSearchContext
import com.intellij.driver.sdk.ui.components.ComponentData
import com.intellij.driver.sdk.ui.components.UiComponent
import com.intellij.driver.sdk.ui.remote.Component
import com.intellij.driver.sdk.ui.remote.RobotProvider
import com.intellij.driver.sdk.ui.remote.SearchService
import com.intellij.driver.sdk.ui.remote.SwingHierarchyService
import com.intellij.ide.starter.config.ConfigurationStorage
import com.intellij.ide.starter.config.driverTraceEnabled
import com.intellij.ide.starter.driver.engine.DriverWithDetailedLogging
import com.intellij.ide.starter.report.AllureHelper
import com.intellij.ide.starter.report.PlaywrightTrace
import com.intellij.ide.starter.runner.CurrentTestMethod
import com.intellij.ide.starter.runner.IDEHandle
import com.intellij.ide.starter.runner.IDERunContext
import com.intellij.ide.starter.runner.TestMethod
import com.intellij.ide.starter.runner.events.IdeLaunchEvent
import com.intellij.ide.starter.testContextCache.createDummyTestContext
import com.intellij.tools.ide.starter.bus.EventsBus
import io.qameta.allure.Allure
import io.qameta.allure.AllureLifecycle
import io.qameta.allure.FileSystemResultsWriter
import io.qameta.allure.model.TestResult
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Isolated
import java.awt.Point
import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readBytes
import kotlin.io.path.writeText
import kotlin.reflect.KClass
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

@Isolated
internal class DriverTraceTest {
  private val previousTraceSetting = ConfigurationStorage.instance().get("DRIVER_TRACE_ENABLED")

  @AfterEach
  fun restoreTraceSetting() {
    ConfigurationStorage.instance().put("DRIVER_TRACE_ENABLED", previousTraceSetting)
  }

  @Test
  fun `tracing follows the current test unless explicitly configured`() {
    val previous = CurrentTestMethod.get()
    val method = TestMethod("test", "test", javaClass, isPerformanceTest = true)
    try {
      ConfigurationStorage.instance().put("DRIVER_TRACE_ENABLED", null)
      CurrentTestMethod.set(method)
      assertFalse(ConfigurationStorage.driverTraceEnabled())

      CurrentTestMethod.set(method.copy(isPerformanceTest = false))
      assertTrue(ConfigurationStorage.driverTraceEnabled())
      ConfigurationStorage.driverTraceEnabled(false)
      assertFalse(ConfigurationStorage.driverTraceEnabled())
      CurrentTestMethod.set(method)
      ConfigurationStorage.driverTraceEnabled(true)
      assertTrue(ConfigurationStorage.driverTraceEnabled())
    }
    finally {
      CurrentTestMethod.set(previous)
    }
  }

  @Test
  fun `Allure shows one trace and groups the other diagnostics without duplicate screenshots`(@TempDir dir: Path) {
    val screenshots = dir.resolve("screenshots")
    val screen = screenshots.resolve("001_driverTrace").createDirectories().resolve("full_screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    val error = screenshots.resolve("002_driverError").createDirectories().resolve("full_screen.png")
    val heartbeat = screenshots.resolve("003_heartbeat").createDirectories().resolve("dialog0.png")
    screen.toFile().copyTo(error.toFile())
    screen.toFile().copyTo(heartbeat.toFile())
    dir.resolve("idea.log").writeText("log")

    withAllureResult(dir, tracing = true) { result ->
      FakeDriver(screenshot = { screen.toString() }).proxy.withDriverTrace(dir, "test") {
        step("open") {}
      }
      AllureHelper.attachIdeDiagnostics(dir)

      assertTrue(result.attachments.isEmpty())
      assertEquals(listOf("open", "Playwright trace", "IDE diagnostics"), result.steps.map { it.name })
      val trace = result.steps[1].attachments.single()
      assertEquals("application/vnd.allure.playwright-trace", trace.type)
      assertEquals("trace", trace.name)
      assertArrayEquals(dir.resolve("trace.zip").readBytes(), dir.resolve(trace.source).readBytes())
      assertEquals(listOf("002_driverError/full_screen.png", "003_heartbeat/dialog0.png", "idea.log"),
                   result.steps[2].attachments.map { it.name }.sorted())
    }
  }

  @Test
  fun `Allure uses the current step and skips screenshots already added by the extension`(@TempDir dir: Path) {
    val added = mutableSetOf<Path>()
    val file = dir.resolve("screenshots/001_manual").createDirectories().resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", file.toFile())
    withAllureResult(dir, tracing = true) { result ->
      step("Upload Allure results") {
        AllureHelper.attachIdeDiagnostics(dir, added)
        AllureHelper.attachIdeDiagnostics(dir, added)
      }
      assertTrue(result.steps.single().steps.isEmpty())
      assertEquals("001_manual/screen.png", result.steps.single().attachments.single().name)
    }
    withAllureResult(dir, tracing = false) { result ->
      AllureHelper.attachIdeDiagnostics(dir)
      assertTrue(result.steps.isEmpty())
      assertEquals("001_manual/screen.png", result.attachments.single().name)
    }
  }

  private fun withAllureResult(dir: Path, tracing: Boolean, action: (TestResult) -> Unit) {
    val previous = Allure.getLifecycle()
    val lifecycle = AllureLifecycle(FileSystemResultsWriter(dir))
    val result = TestResult().setUuid("driver-test")
    try {
      ConfigurationStorage.driverTraceEnabled(tracing)
      Allure.setLifecycle(lifecycle)
      lifecycle.scheduleTestCase(result)
      lifecycle.startTestCase(result.uuid)
      action(result)
      lifecycle.stopTestCase(result.uuid)
    }
    finally {
      Allure.setLifecycle(previous)
    }
  }

  @Test
  fun `a late screenshot keeps its original step and the next step gets a fresh screenshot`(@TempDir dir: Path) {
    val late = CompletableFuture<Path?>()
    val first = dir.resolve("first.png")
    val next = dir.resolve("next.png")
    ImageIO.write(BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB), "png", first.toFile())
    ImageIO.write(BufferedImage(16, 32, BufferedImage.TYPE_INT_RGB), "png", next.toFile())
    var requests = 0
    val trace = PlaywrightTrace(dir, "test", timeout = Duration.ZERO) {
      if (++requests == 1) late else CompletableFuture.completedFuture(next)
    }
    trace.use {
      trace.step("first") {}
      assertEquals(1, requests)
      late.complete(first)
      trace.step("next") {}
    }

    ZipFile(trace.archive.toFile()).use { zip ->
      val events = zip.events()
      assertEquals(3, events.count { it.contains("\"type\":\"screencast-frame\"") })
      assertFalse(events.any { it.contains("after@call@1") })
      assertArrayEquals(first.readBytes(), zip.getInputStream(zip.getEntry("resources/before@call@1.png")).readBytes())
      assertArrayEquals(next.readBytes(), zip.getInputStream(zip.getEntry("resources/before@call@2.png")).readBytes())
    }
  }

  @Test
  fun `closing a trace collects finished screenshots and skips unfinished requests`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    for (finished in listOf(true, false)) {
      val late = CompletableFuture<Path?>()
      val trace = PlaywrightTrace(dir, "test", timeout = Duration.ZERO) { late }
      trace.use {
        trace.step("open") {}
        if (finished) late.complete(screen)
      }
      ZipFile(trace.archive.toFile()).use { zip ->
        assertEquals(finished, zip.events().any { it.contains("\"beforeSnapshot\":\"before@call@1\"") })
      }
    }
  }

  @Test
  fun `Starter records only enabled contexts in the current report directory`(@TempDir dir: Path) {
    val context = IDERunContext(createDummyTestContext("trace", dir))
    var screenshots = 0
    val fake = FakeDriver(screenshot = {
      screenshots++
      null
    })
    val driver = DriverWithDetailedLogging(fake.proxy, logUiHierarchy = false)
    val process = object : IDEHandle {
      override val id: String = "42"
      override val isAlive: Boolean = true
      override fun kill() {}
    }
    EventsBus.postAndWaitProcessing(IdeLaunchEvent(context, process))
    val archive = context.lastIdeReportingData.reportsDir.resolve("trace.zip")
    val previous = ConfigurationStorage.driverTraceEnabled()
    assertEquals(System.getenv("DRIVER_TRACE_ENABLED")?.toBoolean() ?: true, previous)
    try {
      ConfigurationStorage.driverTraceEnabled(false)
      driver.withContext { step("disabled") {} }
      assertFalse(archive.exists())
      assertEquals(0, screenshots)

      ConfigurationStorage.driverTraceEnabled(true)
      driver.withContext { step("enabled") {} }
      assertTrue(screenshots > 0)
      ZipFile(archive.toFile()).use { zip ->
        assertTrue(zip.events().any { it.contains("\"title\":\"enabled\"") })
      }
    }
    finally {
      ConfigurationStorage.driverTraceEnabled(previous)
    }
  }

  @Test
  fun `the trace identifies the component and preserves failures of mouse gestures`(@TempDir dir: Path) {
    val failure = IllegalStateException("No robot")
    var calls = 0
    val driver = object : Driver by FakeDriver(screenshot = { null }).proxy {
      override fun <T : Any> service(clazz: KClass<T>, rdTarget: RdTarget): T {
        calls++
        throw failure
      }
    }
    val search = SearchService(driver.utility(SwingHierarchyService::class), driver)
    val button = driver.utility(Component::class)
    val data = ComponentData("//button", driver, search, RobotProvider(driver), DefaultSearchContext(search), button)
    val component = UiComponent(data)

    driver.withDriverTrace(dir, "test") {
      assertSame(failure, assertThrows(IllegalStateException::class.java) { component.click() })
      assertSame(failure, assertThrows(IllegalStateException::class.java) { component.mousePressMoveRelease(Point(1, 2), Point(3, 4)) })
    }

    assertEquals(2, calls)
    ZipFile(dir.resolve("trace.zip").toFile()).use { zip ->
      val events = zip.events()
      assertTrue(events.any { it.contains("Click at UiComponent[xpath=//button]") })
      assertTrue(events.any { it.contains("Drag UiComponent[xpath=//button] from") })
      assertEquals(2, events.count { it.contains("\"message\":\"No robot\"") })
    }
  }

  @Test
  fun `trace links nested steps and their screenshots`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    val image = BufferedImage(32, 16, BufferedImage.TYPE_INT_RGB)
    ImageIO.write(image, "png", screen.toFile())
    val before = screen.readBytes()
    val driver = FakeDriver(screenshot = { screen.toString() }).proxy

    val result = driver.withDriverTrace(dir, "test") {
      step("open") {
        plainStep {
          image.setRGB(0, 0, 0xFFFFFF)
          ImageIO.write(image, "png", screen.toFile())
        }
      }
    }

    assertEquals(42, result)
    ZipFile(dir.resolve("trace.zip").toFile()).use { zip ->
      val events = zip.events()
      assertTrue(events.first().contains("\"type\":\"context-options\""))
      val starts = events.filter { it.contains("\"type\":\"before\"") }
      assertEquals(3, starts.size)
      assertTrue(starts[1].contains("\"title\":\"open\""))
      assertTrue(starts[1].contains("\"parentId\":\"call@1\""))
      assertTrue(starts[2].contains("\"title\":\"check \\\"text\\\"\\nnext line\""))
      assertTrue(starts[2].contains("\"parentId\":\"call@2\""))
      val ends = events.filter { it.contains("\"type\":\"after\"") }
      assertEquals(3, ends.size)
      assertTrue(ends.first().contains("\"callId\":\"call@3\""))
      assertTrue(ends.last().contains("\"callId\":\"call@1\""))
      assertFalse(ends.any { it.contains("\"error\"") })
      assertEquals(6, events.count { it.contains("\"type\":\"screencast-frame\"") })
      val network = zip.getInputStream(zip.getEntry("trace.network")).bufferedReader().readLines()
      for (phase in listOf("before", "after")) {
        val name = if (phase == "before") "before@call@1" else "after@call@3"
        val snapshot = events.single { it.contains("\"snapshotName\":\"$name\"") }
        assertTrue(snapshot.contains("\"width\":32"))
        assertTrue(snapshot.contains("\"height\":16"))
        val url = snapshot.substringAfter("\"src\":\"").substringBefore('"')
        assertTrue(url.startsWith("https://driver.invalid/") && url.endsWith("/$name.png"))
        val resource = network.single { it.contains("\"url\":\"$url\"") }
        assertTrue(resource.contains("\"_sha1\":\"$name.png\""))
        val expected = if (phase == "before") before else screen.readBytes()
        assertArrayEquals(expected, zip.getInputStream(zip.getEntry("resources/$name.png")).readBytes())
      }
    }
  }

  @Test
  fun `nested steps share only adjacent starts and finishes`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    var captures = 0
    val trace = PlaywrightTrace(dir, "test", frameClock = TestTimeSource()) {
      captures++
      CompletableFuture.completedFuture(screen)
    }
    trace.use {
      trace.step("context") {
        trace.step("outer") {
          trace.step("click") { assertEquals(1, captures) }
          assertEquals(2, captures)
          trace.step("another click") { assertEquals(3, captures) }
        }
      }
    }
    assertEquals(4, captures)
    ZipFile(trace.archive.toFile()).use { zip ->
      val events = zip.events()
      assertEquals(8, events.count { "\"type\":\"screencast-frame\"" in it })
      assertEquals(4, zip.entries().asSequence().count { it.name.endsWith(".png") })
      val frames = events.filter { "\"type\":\"frame-snapshot\"" in it }
      assertEquals(8, frames.size)
      assertEquals(3, frames.count { "before@call@1.png" in it })
      assertEquals(3, frames.count { "after@call@4.png" in it })
    }
  }

  @Test
  fun `delayed steps and failures get fresh screenshots`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    val clock = TestTimeSource()
    var captures = 0
    val trace = PlaywrightTrace(dir, "test", frameClock = clock) {
      captures++
      CompletableFuture.completedFuture(screen)
    }
    trace.use {
      assertThrows(IllegalStateException::class.java) {
        trace.step("outer") {
          clock += 50.milliseconds
          trace.step("inner") { assertEquals(2, captures) }
          assertEquals(3, captures)
          error("failed after the inner step")
        }
      }
    }
    assertEquals(4, captures)
    ZipFile(trace.archive.toFile()).use { zip ->
      assertTrue(zip.events().any { "\"sha1\":\"after@call@1.png\"" in it })
    }
  }

  @Test
  fun `the viewer cannot reuse a cached screenshot from a different trace`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    val driver = FakeDriver(screenshot = { screen.toString() }).proxy
    repeat(2) { driver.withDriverTrace(dir, "test") {} }

    val urls = listOf("trace.zip", "trace-2.zip").flatMap { name ->
      ZipFile(dir.resolve(name).toFile()).use { zip ->
        zip.events().filter { it.contains("\"snapshotName\"") }.map { it.substringAfter("\"src\":\"").substringBefore('"') }
      }
    }
    assertEquals(4, urls.toSet().size)
  }

  private fun plainStep(action: () -> Unit): Int = step("check \"text\"\nnext line") {
    action()
    42
  }

  @Test
  fun `an unavailable report directory preserves the test failure`(@TempDir dir: Path) {
    val failure = AssertionError("missing button")
    val thrown = assertThrows(AssertionError::class.java) {
      FakeDriver().proxy.withDriverTrace(dir.resolve("missing"), "test") { throw failure }
    }
    assertSame(failure, thrown)
  }

  @Test
  fun `failure closes the trace and the next context gets a separate archive`(@TempDir dir: Path) {
    val driver = FakeDriver(screenshot = { null }).proxy
    val failure = AssertionError("missing button")
    val thrown = assertThrows(AssertionError::class.java) {
      driver.withDriverTrace(dir, "first") { step("click") { throw failure } }
    }
    assertSame(failure, thrown)

    driver.withDriverTrace(dir, "second") { step("retry") {} }

    ZipFile(dir.resolve("trace.zip").toFile()).use { zip ->
      val events = zip.events()
      assertTrue(events.any { it.contains("\"callId\":\"call@2\"") && it.contains("\"message\":\"missing button\"") })
      assertFalse(events.any { it.contains("Snapshot") })
    }
    ZipFile(dir.resolve("trace-2.zip").toFile()).use { zip ->
      val events = zip.events()
      assertTrue(events.any { it.contains("\"title\":\"retry\"") })
      assertFalse(events.any { it.contains("missing button") })
    }
  }

  @Test
  fun `a capture error cannot repeat or fail the action`(@TempDir dir: Path) {
    val driver = FakeDriver(screenshot = { error("IDE closed") }).proxy
    var calls = 0
    val result = driver.withDriverTrace(dir, "test") { step("run") { ++calls } }
    assertEquals(1, result)
    assertEquals(1, calls)
    ZipFile(dir.resolve("trace.zip").toFile()).use { zip ->
      assertTrue(zip.events().any { it.contains("\"title\":\"run\"") })
    }
  }

  @Test
  fun `the trace captures the screen again after a failed screenshot`(@TempDir dir: Path) {
    val screen = dir.resolve("screen.png")
    ImageIO.write(BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB), "png", screen.toFile())
    val late = CompletableFuture<Path?>()
    var requests = 0
    val trace = PlaywrightTrace(dir, "test", timeout = Duration.ZERO) {
      when (++requests) {
        1 -> error("No connection")
        2 -> CompletableFuture.failedFuture(IllegalStateException("No connection"))
        3 -> late
        else -> CompletableFuture.completedFuture(screen)
      }
    }
    trace.use {
      trace.step("failed") {}
      trace.step("late") { late.completeExceptionally(IllegalStateException("No connection")) }
    }

    ZipFile(trace.archive.toFile()).use { zip ->
      val snapshots = zip.events().filter { it.contains("\"type\":\"frame-snapshot\"") }
      assertEquals(listOf("after@call@2"), snapshots.map { it.substringAfter("\"snapshotName\":\"").substringBefore('"') })
    }
  }

  @Test
  fun `a nested context of a different IDE gets its own trace`(@TempDir dir: Path) {
    var firstScreenshots = 0
    var secondScreenshots = 0
    val first = FakeDriver(screenshot = { firstScreenshots++; null }).proxy
    val second = FakeDriver(screenshot = { secondScreenshots++; null }).proxy
    val firstDir = dir.resolve("first").createDirectories()
    val secondDir = dir.resolve("second").createDirectories()

    first.withDriverTrace(firstDir, "first") {
      val before = firstScreenshots
      second.withDriverTrace(secondDir, "second") { step("in second") {} }
      second.withDriverTrace(dir.resolve("missing"), "second") { step("not recorded") {} }
      assertEquals(before, firstScreenshots)
      assertEquals(4, secondScreenshots)
      first.withDriverTrace(firstDir, "first") { step("in first") {} }
    }

    assertEquals(listOf("first", "in first"), titles(firstDir.resolve("trace.zip")))
    assertEquals(listOf("second", "in second"), titles(secondDir.resolve("trace.zip")))
    assertFalse(firstDir.resolve("trace-2.zip").exists())
  }

  private fun titles(archive: Path): List<String> = ZipFile(archive.toFile()).use { zip ->
    zip.events().filter { it.contains("\"type\":\"before\"") }.map { it.substringAfter("\"title\":\"").substringBefore('"') }
  }

  @Test
  fun `an unreadable log does not stop the other attachments`(@TempDir dir: Path) {
    dir.resolve("idea.log").createDirectories()
    withAllureResult(dir, tracing = false) { result ->
      AllureHelper.attachIdeDiagnostics(dir)
      assertTrue(result.attachments.isEmpty())
    }
  }

  private fun ZipFile.events(): List<String> {
    val events = getInputStream(getEntry("trace.trace")).bufferedReader().readLines()
    val declared = mutableSetOf<String>()
    for (event in events) {
      if (event.contains("\"type\":\"frame-snapshot\"")) {
        val name = event.substringAfter("\"snapshotName\":\"").substringBefore('"')
        assertTrue(declared.remove(name), "The action must declare $name before the frame")
      }
      else if (event.contains("Snapshot\":\"")) {
        declared.add(event.substringAfter("Snapshot\":\"").substringBefore('"'))
      }
    }
    assertTrue(declared.isEmpty(), "Missing frames for $declared")
    return events
  }
}
