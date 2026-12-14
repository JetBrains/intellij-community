// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.PythonSdkType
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
import kotlin.time.Duration.Companion.seconds

/**
 * [PY-94897](https://youtrack.jetbrains.com/issue/PY-94897): a Linux virtual environment has the link `lib64 -> lib`. The
 * file watcher of WSL can report a package that `uv add` installs with its path through `lib64`, so the VFS refreshes
 * only that alias. The watch of the interpreter paths then refreshes the class root under `lib` itself.
 */
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
@DisabledOnOs(OS.WINDOWS, disabledReason = "A Windows virtual environment has no lib64 link")
internal class PyPackageUtilLib64WatchTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `a package installed through the lib64 alias reaches the watch`(@TempDir env: Path): Unit = timeoutRunBlocking {
    val sitePackages = env.resolve("lib").resolve("python3.12").resolve("site-packages").createDirectories()
    val aliasSitePackages = env.resolve("lib64").resolve("python3.12").resolve("site-packages")
    Files.createSymbolicLink(env.resolve("lib64"), Path.of("lib"))

    // Both forms are in the VFS with their children, as the indexing of the project and the watcher of WSL make them.
    val root = loaded(sitePackages)
    val alias = loaded(aliasSitePackages)

    val sdk = ProjectJdkTable.getInstance().createSdk("lib64 watch", PythonSdkType.getInstance())
    Disposer.register(disposable, sdk as Disposable)
    edtWriteAction {
      val modificator = sdk.sdkModificator
      modificator.homePath = env.resolve("bin").resolve("python").toString()
      modificator.addRoot(root, OrderRootType.CLASSES)
      modificator.commitChanges()
    }
    val changed = CompletableDeferred<Unit>()
    PyPackageUtil.runOnChangeUnderInterpreterPaths(sdk, sdk) { changed.complete(Unit) }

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
      .describedAs("the change through lib64 must reach the watch of the interpreter paths")
      .isNotNull()
    assertThat(withTimeoutOrNull(5.seconds) { rootKnowsPackage.await() })
      .describedAs("the class root under lib must know the new package without Reload All from Disk")
      .isNotNull()
    assertThat(root.findChild("requests")).isNotNull()
  }

  private suspend fun loaded(path: Path): VirtualFile = withContext(Dispatchers.IO) {
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "No $path in the VFS" }
    file.children
    file
  }
}
