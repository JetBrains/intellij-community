// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.platform.settings.v2.impl.FileSettingsContext
import com.intellij.testFramework.closeProjectAsync
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Pins the readiness before the first reload of a project (ADR 00RW6Y). A project context is not ready until the first
 * reload of its project installs the project bucket, or fails, or is cancelled. The file bucket does not hold it.
 *
 * Each test masks the providers with [GatedKindLayerProvider]s of one key. It opens its own projects with no startup
 * activities, so `ProjectSettingsLoadActivity` does not reload them, and the test runs the first reload itself.
 */
@TestApplication
class SettingsFirstReloadReadinessTest {
  companion object {
    private val projectsPathFixture = tempPathFixture()

    private val key = SettingsKey("test.firstReload.value", default = "def")

    /** Holds how long a test waits to see that something does not happen. */
    private val QUIET_PERIOD = 200.milliseconds
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val vault get() = SettingsVault.getInstance()

  private val appProvider = GatedKindLayerProvider(APPLICATION_KINDS, key)
  private val projectProvider = GatedKindLayerProvider(PROJECT_KINDS, key)
  private val fileProvider = GatedKindLayerProvider(FILE_KINDS, key)

  @Test
  fun `a held first project reload holds awaitReady and a write until the project bucket installs`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("held-first-reload") { project ->
      val projectContext = SettingsContext.project(project)
      projectProvider.values[projectContext] = "project value"
      val projectGate = projectProvider.closeGate()
      val fileGate = fileProvider.closeGate()
      try {
        val readyJob = launchHeldAwaitReady(projectContext)
        val writeJob = launch { key[projectContext] = "written" }
        delay(QUIET_PERIOD)
        assertTrue(writeJob.isActive)  // no reload has started yet

        val reloadJob = launch { vault.reload(projectContext) }
        projectProvider.awaitRequests(2)
        fileProvider.awaitRequests(2)
        delay(QUIET_PERIOD)

        assertFalse(projectContext.isReady())
        assertTrue(readyJob.isActive)
        assertTrue(writeJob.isActive)

        projectGate.complete(Unit)
        withTimeout(10.seconds) {
          readyJob.join()
          writeJob.join()
        }
        assertEquals("written", key[projectContext])
        assertFalse(fileContextOf(project).isReady())  // the file bucket still waits for its gate
        assertTrue(reloadJob.isActive)

        fileGate.complete(Unit)
        reloadJob.join()
        assertTrue(fileContextOf(project).isReady())
      }
      finally {
        projectGate.complete(Unit)
        fileGate.complete(Unit)
      }
    }
  }

  @Test
  fun `a first project reload whose project provider fails ends the wait`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("failed-first-reload") { project ->
      val projectContext = SettingsContext.project(project)
      projectProvider.failure = IllegalStateException("the load fails")
      val projectGate = projectProvider.closeGate()
      try {
        val readyJob = launchHeldAwaitReady(projectContext)
        val reloadJob = launch { vault.reload(projectContext) }
        projectProvider.awaitRequests(2)

        val (_, loggedErrors) = collectingErrors {
          projectGate.complete(Unit)
          withTimeout(10.seconds) { readyJob.join() }
          reloadJob.join()
        }

        assertTrue(loggedErrors.any { "Failed to load settings" in it }, "the failure is logged: $loggedErrors")
        assertTrue(projectContext.isReady())
      }
      finally {
        projectGate.complete(Unit)
      }
    }
  }

  @Test
  fun `a cancelled first project reload ends the wait`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("cancelled-first-reload") { project ->
      val projectContext = SettingsContext.project(project)
      val projectGate = projectProvider.closeGate()
      try {
        val readyJob = launchHeldAwaitReady(projectContext)
        val reloadJob = launch { vault.reload(projectContext) }
        projectProvider.awaitRequests(2)

        reloadJob.cancelAndJoin()

        withTimeout(10.seconds) { readyJob.join() }
        assertTrue(projectContext.isReady())
      }
      finally {
        projectGate.complete(Unit)
      }
    }
  }

  @Test
  fun `a write that waits while its project closes is dropped with a warning`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("closes-while-a-write-waits") { project ->
      val projectContext = SettingsContext.project(project)
      vault.reload(projectContext)
      val projectGate = projectProvider.closeGate()
      try {
        val reloadJob = launch { vault.reload(projectContext) }
        projectProvider.awaitRequests(3)
        val (_, warnings) = collectingWarnings {
          val writeJob = launch { key[projectContext] = "late write" }
          delay(QUIET_PERIOD)
          assertTrue(writeJob.isActive)  // the second reload keeps the project context dirty

          project.closeProjectAsync()

          withTimeout(10.seconds) { writeJob.join() }
        }
        assertTrue(warnings.any { "its project is not open" in it }) { "the drop is logged: $warnings" }
        projectGate.complete(Unit)
        reloadJob.join()
        assertFalse(projectContext.isReady())  // the reload of the closed project does not count as its first reload

        vault.setAsync(SettingsContext.app(), key, "after the drop")
        withTimeout(10.seconds) { vault.flush(SettingsContext.app()) }  // the drop holds no later write and no flush
        assertEquals("after the drop", key[SettingsContext.app()])
      }
      finally {
        projectGate.complete(Unit)
      }
    }
  }

  @Test
  fun `the first reload of one project does not hold a context of another project`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("loaded-project") { loadedProject ->
      withUnloadedProject("loading-project") { loadingProject ->
        val loadedContext = SettingsContext.project(loadedProject)
        val loadingContext = SettingsContext.project(loadingProject)
        vault.reload(loadedContext)
        val projectGate = projectProvider.closeGate()
        try {
          val reloadJob = launch { vault.reload(loadingContext) }
          projectProvider.awaitRequests(3)

          assertFalse(loadingContext.isReady())
          assertTrue(loadedContext.isReady())
          withTimeout(10.seconds) { key[loadedContext] = "written" }
          assertEquals("written", key[loadedContext])

          projectGate.complete(Unit)
          reloadJob.join()
          assertTrue(loadingContext.isReady())
        }
        finally {
          projectGate.complete(Unit)
        }
      }
    }
  }

  @Test
  fun `a project context that has not passed its own first reload is not ready, also after an application reload`(): Unit = runBlocking {
    withUnloadedProject("never-reloaded") { project ->
      val projectContext = SettingsContext.project(project)
      val readyJob = launchHeldAwaitReady(projectContext)

      withTimeout(10.seconds) { SettingsContext.app().awaitReady() }
      vault.reload(SettingsContext.app())  // the application reload covers the project, but it is not its own first reload
      assertFalse(projectContext.isReady())
      assertFalse(fileContextOf(project).isReady())
      readyJob.cancelAndJoin()
    }
  }

  @Test
  fun `a project that closes loses its first reload, and the project that opens again waits for its own`(): Unit = runBlocking {
    val path = projectPath("reopened")
    val closedProject = openUnloadedProject(path)
    val closedContext = SettingsContext.project(closedProject)
    try {
      vault.reload(closedContext)
      assertTrue(closedContext.isReady())
    }
    finally {
      closedProject.closeProjectAsync()
    }
    assertFalse(closedContext.isReady())

    val reopenedProject = openUnloadedProject(path)
    try {
      val reopenedContext = SettingsContext.project(reopenedProject)
      assertEquals(closedContext.identity, reopenedContext.identity)
      assertFalse(reopenedContext.isReady())

      vault.reload(reopenedContext)
      assertTrue(reopenedContext.isReady())
    }
    finally {
      reopenedProject.closeProjectAsync()
    }
  }

  @Test
  fun `a held push and a queued notification wait for the first project reload, not for an application reload`(): Unit = runBlocking {
    maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
    withUnloadedProject("held-before-first-reload") { project ->
      val projectContext = SettingsContext.project(project)
      projectProvider.values[projectContext] = "reloaded"
      val firedValues = CopyOnWriteArrayList<String>()
      key.addListener(disposable, projectContext) { _, _ -> firedValues.add(key[projectContext]) }
      vault.push(projectProvider.layer(projectContext, "pushed"))
      awaitPushesTaken()
      assertEquals("fenced", key[projectContext])  // the push is held

      vault.reload(SettingsContext.app())
      assertEquals("reloaded", key[projectContext])  // the application reload installs the project layer, but holds the push
      assertEquals(emptyList<String>(), firedValues)

      vault.reload(projectContext)
      assertEquals("pushed", key[projectContext])  // the push applies after the install of the project bucket
      assertEquals(listOf("pushed"), firedValues)  // the listener fires once, after the push applies
    }
  }

  @Test
  fun `a push held under a project that closed during its reload is dropped, and the reopened project does not get it`(): Unit =
    runBlocking {
      maskWithGatedProviders(disposable, appProvider, projectProvider, fileProvider)
      val path = projectPath("held-push-of-a-closed-project")
      val closedProject = openUnloadedProject(path)
      val closedContext = SettingsContext.project(closedProject)
      val projectGate = projectProvider.closeGate()
      try {
        val reloadJob = launch { vault.reload(closedContext) }
        projectProvider.awaitRequests(2)
        vault.push(projectProvider.layer(closedContext, "pushed"))
        awaitPushesTaken()
        assertEquals("fenced", key[closedContext])  // the push is held

        closedProject.closeProjectAsync()
        projectGate.complete(Unit)
        reloadJob.join()
      }
      finally {
        projectGate.complete(Unit)
        closedProject.closeProjectAsync()
      }

      val reopenedProject = openUnloadedProject(path)
      try {
        val reopenedContext = SettingsContext.project(reopenedProject)
        vault.reload(reopenedContext)
        assertEquals("fenced", key[reopenedContext])  // the held push of the closed project is gone
      }
      finally {
        reopenedProject.closeProjectAsync()
      }
    }

  @Test
  fun `a context of the default project is not ready`(): Unit = runBlocking {
    withTimeout(10.seconds) { SettingsContext.app().awaitReady() }
    val defaultProjectContext = SettingsContext.project(ProjectManager.getInstance().defaultProject)

    assertFalse(defaultProjectContext.isReady())
  }

  /**
   * Opens a new project [name] with no startup activities, so no reload covers it, and runs [test]. Closes the project
   * when [test] ends.
   */
  private suspend fun withUnloadedProject(name: String, test: suspend (Project) -> Unit) {
    val project = openUnloadedProject(projectPath(name))
    try {
      test(project)
    }
    finally {
      project.closeProjectAsync()
    }
  }

  /** Returns the directory of the project [name], and creates it when it is missing. */
  private fun projectPath(name: String): Path = Files.createDirectories(projectsPathFixture.get().resolve(name))

  /** Opens the project at [path] with no startup activities, so no reload covers it. */
  private suspend fun openUnloadedProject(path: Path): Project =
    ProjectManagerEx.getInstanceEx().openProjectAsync(path, createTestOpenProjectOptions(runPostStartUpActivities = false))!!

  /**
   * Waits until the vault has taken every push sent before. The vault takes the pushes in order. A fence push at the
   * application context applies at once, because the application context is ready.
   */
  private suspend fun awaitPushesTaken() {
    withTimeout(10.seconds) { SettingsContext.app().awaitReady() }
    vault.push(appProvider.layer(SettingsContext.app(), "fenced"))
    awaitEquals("fenced") { key[SettingsContext.app()] }
  }

  /** Launches an [awaitReady][SettingsContext.awaitReady] at [context], and checks that it stays suspended for a while. */
  private suspend fun CoroutineScope.launchHeldAwaitReady(context: SettingsContext): Job {
    val readyJob = launch { context.awaitReady() }
    delay(QUIET_PERIOD)
    assertTrue(readyJob.isActive)
    return readyJob
  }

  /** Returns the context of a directory of [project]. It needs no content root, because it derives from strings only. */
  private fun fileContextOf(project: Project): SettingsContext = FileSettingsContext(project.locationHash, "file:///root", "dir")
}
