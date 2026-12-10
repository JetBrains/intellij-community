// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.gradle.xdl.sync

import com.intellij.gradle.xdl.settings.XdlSettings
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/**
 * Integration coverage for the sync service against a real project, with the `xdl-gradle-sync` process itself
 * replaced by a seam. Verifies the state machine the editor notification depends on: a build is stale until a
 * sync succeeds, and becomes stale again when a snapshotted input changes.
 */
@TestApplication
class XdlSyncServiceTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  private lateinit var buildRoot: Path
  private lateinit var toolkitHome: Path

  @BeforeEach
  fun setUp() {
    // The light project — and therefore the sync service and its settings — is shared across test classes.
    XdlSettings.getInstance(project).resetForTests()
    XdlSyncService.getInstance(project).resetForTests()
    val tmp = Files.createTempDirectory("xdl-sync-test")
    buildRoot = tmp.resolve("build").createDirectories()
    buildRoot.resolve("settings.gradle.xdl").writeText("settings { include [\"app\"] }")

    // A toolkit home whose bin/ holds a file named like the CLI, so resolution succeeds without PATH.
    toolkitHome = tmp.resolve("toolkit").createDirectories()
    val bin = toolkitHome.resolve("bin").createDirectories()
    val executable = bin.resolve(if (isWindows()) "xdl-gradle-sync.bat" else "xdl-gradle-sync")
    executable.writeText("")
    executable.toFile().setExecutable(true)

    XdlSettings.getInstance(project).toolkitHome = toolkitHome.toString()
  }

  private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

  private fun service() = XdlSyncService.getInstance(project)

  /** Runs [block] off the EDT, because a sync must never block the UI thread. */
  private fun <T> offEdt(block: () -> T): T {
    var result: Result<T>? = null
    val future = ApplicationManager.getApplication().executeOnPooledThread {
      result = runCatching(block)
    }
    future.get(60, TimeUnit.SECONDS)
    return result!!.getOrThrow()
  }

  @Test
  fun `test a never-synced build is stale`() {
    assertFalse(XdlBuildLayout.hasManifest(buildRoot))
    assertTrue(service().isStale(buildRoot))
  }

  @Test
  fun `test a successful sync clears staleness and records the fingerprint`() {
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    assertTrue(result is XdlSyncResult.Success, "expected success but got $result")
    assertEquals(1, runner.invocations.size)
    assertEquals(buildRoot, runner.invocations.single().buildRoot)
    assertEquals(XdlManifestFingerprint.of(buildRoot), service().recordedFingerprint(buildRoot))
    assertFalse(service().isStale(buildRoot))
  }

  @Test
  fun `test the build root passed to the CLI is the settings script directory`() {
    // The documented failure mode is a mis-inferred root; the service must always pass the real build root.
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)

    offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    val passed = runner.invocations.single().buildRoot
    assertTrue(XdlBuildLayout.isXdlBuild(passed))
    assertEquals(buildRoot.resolve("settings.gradle.xdl"), passed.resolve("settings.gradle.xdl"))
  }

  @Test
  fun `test editing the settings script makes a synced build stale again`() {
    service().setProcessRunnerForTests(RecordingRunner { _, root -> writeManifest(root, generation = 1) })
    offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }
    assertFalse(service().isStale(buildRoot))

    buildRoot.resolve("settings.gradle.xdl").writeText("settings { include [\"app\", \"lib\"] }")

    assertTrue(service().isStale(buildRoot))
  }

  @Test
  fun `test editing a schema source leaves a synced build fresh`() {
    service().setProcessRunnerForTests(RecordingRunner { _, root -> writeManifest(root, generation = 1) })
    offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    val schema = buildRoot.resolve("src/main/xdl/demo.xdls")
    schema.parent.createDirectories()
    schema.writeText("root Demo { demo { x: Int } }")

    assertFalse(service().isStale(buildRoot), "A schema edit is picked up by live selectors and needs no re-sync")
  }

  @Test
  fun `test a failed sync does not record a fingerprint and stays stale`() {
    service().setProcessRunnerForTests(
      RecordingRunner { _, _ -> throw AssertionError("unused") }.failing(listOf("boom"))
    )

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    assertTrue(result is XdlSyncResult.Failed)
    assertNull(service().recordedFingerprint(buildRoot))
    assertTrue(service().isStale(buildRoot))
  }

  @Test
  fun `test a non-XDL build is skipped without invoking the CLI`() {
    val plainBuild = Files.createTempDirectory("plain-build")
    plainBuild.resolve("settings.gradle").writeText("rootProject.name = 'plain'")
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)

    val result = offEdt { service().syncAndWait(plainBuild, XdlSyncReason.GRADLE_IMPORT) }

    assertEquals(XdlSyncResult.NotAnXdlBuild, result)
    assertTrue(runner.invocations.isEmpty(), "The CLI must not run for a Groovy build")
  }

  @Test
  fun `test an untrusted project does not run the CLI`() {
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)

    // The headless run trusts every project implicitly, which would mask the gate under test.
    TrustedProjectsTestUtil.withTrustedProjectsCheckEnabled {
      TrustedProjects.setProjectTrusted(project, false)
      try {
        val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

        assertEquals(XdlSyncResult.ProjectNotTrusted, result)
        assertTrue(runner.invocations.isEmpty(), "The CLI must not run for an untrusted project")
        assertTrue(service().isStale(buildRoot))
      }
      finally {
        // An explicit `false` outlives the scope in the application-level state; record `true` back.
        TrustedProjects.setProjectTrusted(project, true)
      }
    }
  }

  @Test
  fun `test a missing toolkit is reported rather than failing`() {
    XdlSettings.getInstance(project).toolkitHome = Files.createTempDirectory("empty-toolkit").toString()

    val result = offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }

    assertEquals(XdlSyncResult.ToolkitMissing, result)
  }

  @Test
  fun `test an input change runs an automatic sync after the quiet period`() {
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)
    service().setAutoSyncQuietPeriodForTests(100)

    service().inputsChanged(buildRoot)

    assertTrue(service().isAutoSyncScheduled(buildRoot))
    timeoutRunBlocking(30.seconds) {
      withContext(Dispatchers.EDT) {
        PlatformTestUtil.waitWithEventsDispatching(
          "The automatic sync did not finish",
          { !service().isAutoSyncScheduled(buildRoot) },
          15,
        )
      }
    }
    assertEquals(1, runner.invocations.size)
    assertFalse(service().isStale(buildRoot))
  }

  @Test
  fun `test a burst of input changes runs one sync`() {
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)
    service().setAutoSyncQuietPeriodForTests(200)

    repeat(5) { service().inputsChanged(buildRoot) }

    timeoutRunBlocking(30.seconds) {
      withContext(Dispatchers.EDT) {
        PlatformTestUtil.waitWithEventsDispatching(
          "The automatic sync did not finish",
          { !service().isAutoSyncScheduled(buildRoot) },
          15,
        )
      }
    }
    assertEquals(1, runner.invocations.size, "A burst inside the quiet period must coalesce into one sync")
  }

  @Test
  fun `test no automatic sync when the setting is off`() {
    XdlSettings.getInstance(project).autoSyncOnStale = false
    val runner = RecordingRunner { _, root -> writeManifest(root, generation = 1) }
    service().setProcessRunnerForTests(runner)
    service().setAutoSyncQuietPeriodForTests(100)

    service().inputsChanged(buildRoot)

    assertFalse(service().isAutoSyncScheduled(buildRoot))
    // Give a wrongly scheduled sync enough time to fire before checking that nothing ran.
    repeat(6) {
      Thread.sleep(50)
      timeoutRunBlocking(context = Dispatchers.EDT) {
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
      }
    }
    assertTrue(runner.invocations.isEmpty(), "The CLI must not run when auto-sync is off")
    assertTrue(service().isStale(buildRoot))
  }

  @Test
  fun `test markStale forces a re-sync offer`() {
    service().setProcessRunnerForTests(RecordingRunner { _, root -> writeManifest(root, generation = 1) })
    offEdt { service().syncAndWait(buildRoot, XdlSyncReason.MANUAL) }
    assertFalse(service().isStale(buildRoot))

    service().markStale(buildRoot)

    assertTrue(service().isStale(buildRoot))
  }

  private fun writeManifest(root: Path, generation: Int): XdlSyncResult {
    val lspDir = XdlBuildLayout.lspDir(root).createDirectories()
    lspDir.resolve(XdlBuildLayout.manifestFileName(generation)).writeText("0123456789abcdef\n")
    return XdlSyncResult.Success("wrote multiverse-v$generation.manifest (1 universes across 1 builds)")
  }

  private class RecordingRunner(
    private val behavior: (Path, Path) -> XdlSyncResult,
  ) : XdlSyncProcessRunner {
    data class Invocation(val executable: Path, val buildRoot: Path)

    val invocations: MutableList<Invocation> = CopyOnWriteArrayList()
    private var failure: List<String>? = null

    fun failing(messages: List<String>): RecordingRunner = apply { failure = messages }

    override suspend fun run(executable: Path, buildRoot: Path): XdlSyncResult {
      invocations.add(Invocation(executable, buildRoot))
      failure?.let { return XdlSyncResult.Failed(it) }
      return behavior(executable, buildRoot)
    }
  }
}
