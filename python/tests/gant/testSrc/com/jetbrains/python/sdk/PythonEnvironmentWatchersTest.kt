// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.python.sdk.backend.PythonEnvironmentContext
import com.intellij.python.sdk.backend.PythonEnvironmentFacts
import com.intellij.python.sdk.backend.PythonEnvironmentKey
import com.intellij.python.sdk.backend.PythonEnvironmentStep
import com.intellij.python.sdk.backend.PythonEnvironmentWatchers
import com.intellij.python.sdk.backend.PythonEnvironments
import com.intellij.python.sdk.backend.buildInterpreterForTests
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.getOrThrow
import com.jetbrains.python.tools.sdkTools.PythonMockSdk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.pathString
import kotlin.time.Duration.Companion.seconds

/**
 * [PY-94897](https://youtrack.jetbrains.com/issue/PY-94897): a Linux virtual environment has the link `lib64 -> lib`. The
 * file watcher of WSL can report a package that `uv add` installs with its path through `lib64`, so the VFS refreshes
 * only that alias. The watch of the environment then refreshes the `sys.path` root under `lib` itself.
 */
@TestApplication
@Subsystems.Interpreters
@Layers.Functional
@DisabledOnOs(OS.WINDOWS, disabledReason = "A Windows virtual environment has no lib64 link")
internal class PythonEnvironmentWatchersTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val projectFixture = projectFixture()

  @Test
  fun `a package installed through the lib64 alias reaches the watch`(@TempDir env: Path): Unit = timeoutRunBlocking {
    val sitePackages = env.resolve("lib").resolve("python3.12").resolve("site-packages").createDirectories()
    val aliasSitePackages = env.resolve("lib64").resolve("python3.12").resolve("site-packages")
    Files.createSymbolicLink(env.resolve("lib64"), Path.of("lib"))
    val interpreter = PythonMockSdk.create().buildInterpreterForTests(projectFixture.get()).getOrThrow()
    withSysPath(sitePackages)
    PythonEnvironments.getInstance().update(interpreter).getOrThrow()
    val key = checkNotNull(PythonEnvironmentKey.of(interpreter))

    // Both forms are in the VFS with their children, as the indexing of the project and the watcher of WSL make them.
    val root = loaded(sitePackages)
    val alias = loaded(aliasSitePackages)

    val changed = CompletableDeferred<Unit>()
    PythonEnvironmentWatchers.getInstance().watch(key, disposable) { changed.complete(Unit) }

    // The watch runs before the VFS applies the events, so the test waits for the applied event of the root itself.
    val rootKnowsPackage = CompletableDeferred<Unit>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        if (events.any { it is VFileCreateEvent && it.parent == root && it.childName == "requests" }) rootKnowsPackage.complete(Unit)
      }
    })

    // The watcher of WSL reports the new package with the path through the alias, so the VFS refreshes the alias only.
    withContext(Dispatchers.IO) { aliasSitePackages.resolve("requests").createDirectory() }
    VfsUtil.markDirtyAndRefresh(false, false, true, alias)

    assertThat(withTimeoutOrNull(5.seconds) { changed.await() })
      .describedAs("the change through lib64 must reach the watch of the environment")
      .isNotNull()
    assertThat(withTimeoutOrNull(5.seconds) { rootKnowsPackage.await() })
      .describedAs("the sys.path root under lib must know the new package without Reload All from Disk")
      .isNotNull()
    assertThat(root.findChild("requests")).isNotNull()
  }

  @Test
  fun `an environment that a tool builds again on another Python reaches the watch`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    val env = dir.resolve(".venv")
    val sitePackages = env.resolve("lib").resolve("python3.14").resolve("site-packages").createDirectories()
    val interpreter = PythonMockSdk.create().buildInterpreterForTests(projectFixture.get()).getOrThrow()
    withSysPath(sitePackages)
    PythonEnvironments.getInstance().update(interpreter).getOrThrow()
    val key = checkNotNull(PythonEnvironmentKey.of(interpreter))
    loaded(sitePackages)
    val parent = loaded(dir)

    withContext(Dispatchers.IO) { env.toFile().deleteRecursively() }
    VfsUtil.markDirtyAndRefresh(false, true, true, parent)

    val changed = CompletableDeferred<Unit>()
    PythonEnvironmentWatchers.getInstance().watch(key, disposable) { changed.complete(Unit) }
    withContext(Dispatchers.IO) { env.resolve("lib").resolve("python3.12").resolve("site-packages").createDirectories() }
    VfsUtil.markDirtyAndRefresh(false, true, true, parent)

    assertThat(withTimeoutOrNull(5.seconds) { changed.await() })
      .describedAs("the new environment has no directory of the old sys.path, and it must reach the watch")
      .isNotNull()
  }

  /** Lets only a step that gives the environment the `sys.path` [root], so no real probe runs for the mock SDK. */
  private fun withSysPath(root: Path) {
    val step = object : PythonEnvironmentStep {
      override val awaited: Boolean get() = true

      override suspend fun update(context: PythonEnvironmentContext, facts: PythonEnvironmentFacts): PythonEnvironmentFacts =
        facts.copy(sysPath = listOf(root.pathString))
    }
    (PythonEnvironmentStep.EP_NAME.point as ExtensionPointImpl<PythonEnvironmentStep>).maskAll(listOf(step), disposable, false)
  }

  private suspend fun loaded(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "No $path in the VFS" }
    file.children
    file
  }
}
