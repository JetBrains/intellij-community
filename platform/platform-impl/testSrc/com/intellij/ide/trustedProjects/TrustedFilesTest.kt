// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.trustedProjects

import com.intellij.ide.CommandLineProcessor
import com.intellij.ide.TrustedFiles
import com.intellij.ide.impl.TrustedPaths
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.SystemProperty
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ThreeState
import com.intellij.util.application
import com.intellij.util.asDisposable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
@SystemProperty("idea.trust.headless.disabled", "false")
class TrustedFilesTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val tempPath by tempPathFixture()

  @AfterEach
  fun tearDown() {
    // the mark store is application-level and would leak into the next test
    ExternallyOpenedFiles.getInstance().loadState(ExternallyOpenedFiles.State())
  }

  @Test
  fun `a marked outside file is untrusted by default`(): Unit = timeoutRunBlocking {
    // the registry key is on by default, so the test does not touch it
    val project = projectFixture.get()
    val outsideFile = tempPath.resolve("outside.txt")
    Files.writeString(outsideFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))
    TrustedFiles.markExternallyOpened(file)

    assertFalse(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `every file is trusted while the safe mode is off`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(false, asDisposable())
    val project = projectFixture.get()
    val outsideFile = tempPath.resolve("outside.txt")
    Files.writeString(outsideFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))
    TrustedFiles.markExternallyOpened(file)

    assertTrue(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `an unmarked outside file is trusted`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()

    // an IDE-internal file (a scratch, a console, the custom VM options file) is opened
    // without the external-source mark and must keep the full functionality
    val internalFile = tempPath.resolve("internal.txt")
    Files.writeString(internalFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(internalFile))

    assertTrue(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `marking invalidates the cached verdict`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()

    val outsideFile = tempPath.resolve("outside.txt")
    Files.writeString(outsideFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))

    assertTrue(TrustedFiles.isTrusted(file, project))
    TrustedFiles.markExternallyOpened(file)
    assertFalse(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `marking an open file downgrades the verdict and keeps the editor open`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()

      val outsidePath = tempPath.resolve("open-then-mark.txt")
      Files.writeString(outsidePath, "text")
      val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsidePath))

      // the file opens with the full functionality first, e.g. from a console hyperlink
      val fileEditorManager = FileEditorManager.getInstance(project)
      writeIntentReadAction { fileEditorManager.openFile(file, true) }
      assertTrue(TrustedFiles.isTrusted(file, project))

      TrustedFiles.markExternallyOpened(file)
      assertFalse(TrustedFiles.isTrusted(file, project))

      // the downgrade schedules an editor refresh; let it run before the project closes
      withContext(Dispatchers.EDT) { }
      assertTrue(fileEditorManager.isFileOpen(file))
      writeIntentReadAction { fileEditorManager.closeFile(file) }
    }

  @Test
  fun `a file inside a trusted project is trusted regardless of the external mark`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()
      val projectPath = Path.of(project.basePath!!)
      TrustedProjects.setProjectTrusted(projectPath, true)

      val insidePath = projectPath.resolve("inside-trusted.txt")
      Files.writeString(insidePath, "text")
      val file = requireNotNull(writeIntentReadAction {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(insidePath)
      })

      assertTrue(TrustedFiles.isTrusted(file, project))
      TrustedFiles.markExternallyOpened(file)
      assertTrue(TrustedFiles.isTrusted(file, project))
    }

  @Test
  fun `a file inside an untrusted project is untrusted regardless of the external mark`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()
      val projectPath = Path.of(project.basePath!!)
      TrustedProjects.setProjectTrusted(projectPath, false)

      val unmarkedPath = projectPath.resolve("inside-unmarked.txt")
      Files.writeString(unmarkedPath, "text")
      val unmarked = requireNotNull(writeIntentReadAction {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(unmarkedPath)
      })
      assertFalse(TrustedFiles.isTrusted(unmarked, project))

      val markedPath = projectPath.resolve("inside-marked.txt")
      Files.writeString(markedPath, "text")
      val marked = requireNotNull(writeIntentReadAction {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(markedPath)
      })
      TrustedFiles.markExternallyOpened(marked)
      assertFalse(TrustedFiles.isTrusted(marked, project))
    }

  @Test
  fun `an explicitly trusted file inside an untrusted project is trusted`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()
      val projectPath = Path.of(project.basePath!!)
      TrustedProjects.setProjectTrusted(projectPath, false)

      val insidePath = projectPath.resolve("explicitly-trusted.txt")
      Files.writeString(insidePath, "text")
      val file = requireNotNull(writeIntentReadAction {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(insidePath)
      })

      assertFalse(TrustedFiles.isTrusted(file, project))
      TrustedProjects.setProjectTrusted(insidePath, true)
      assertTrue(TrustedFiles.isTrusted(file, project))
    }

  @Test
  fun `marked outside files are untrusted until their location is trusted`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()

      val dir = tempPath.resolve("outside")
      Files.createDirectories(dir)
      val outsideFile = dir.resolve("data.txt")
      val siblingFile = dir.resolve("sibling.txt")
      Files.writeString(outsideFile, "text")
      Files.writeString(siblingFile, "text")
      val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))
      val sibling = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(siblingFile))
      TrustedFiles.markExternallyOpened(file)
      TrustedFiles.markExternallyOpened(sibling)

      assertFalse(TrustedFiles.isTrusted(file, project))
      assertFalse(TrustedFiles.isTrusted(sibling, project))

      // trusting the exact file path covers only that file; the cached verdict is invalidated by the trust event
      TrustedProjects.setProjectTrusted(outsideFile, true)
      assertTrue(TrustedFiles.isTrusted(file, project))
      assertFalse(TrustedFiles.isTrusted(sibling, project))

      // a trusted ancestor directory covers the sibling too
      TrustedProjects.setProjectTrusted(dir, true)
      assertTrue(TrustedFiles.isTrusted(sibling, project))
    }

  @Test
  fun `a revoked trusted location returns a marked file to the safe mode`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()

    val outsideFile = tempPath.resolve("revoked.txt")
    Files.writeString(outsideFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))
    TrustedFiles.markExternallyOpened(file)

    TrustedProjects.setProjectTrusted(outsideFile, true)
    assertTrue(TrustedFiles.isTrusted(file, project))

    // the mark outlives the trust grant, so a revoked location is untrusted again
    val trustedPaths = TrustedPaths.getInstance()
    trustedPaths.setExplicitlyTrustedPaths(trustedPaths.getExplicitlyTrustedPaths() - outsideFile.toString())
    // the settings page fires the trust event itself after it applies the list change
    val locatedFile = TrustedProjectsLocator.locateProject(outsideFile, project = null)
    application.messageBus.syncPublisher(TrustedProjectsListener.TOPIC).onProjectUntrusted(locatedFile)
    assertFalse(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `a verdict computed before a trust revocation is not cached`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()

    val outsideFile = tempPath.resolve("stale.txt")
    Files.writeString(outsideFile, "text")
    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideFile))

    // while armed, the locator holds the trust check open while another thread invalidates the cache
    val armed = AtomicBoolean()
    val entered = CountDownLatch(1)
    val proceed = CountDownLatch(1)
    TrustedProjectsLocator.EP_NAME.point.registerExtension(object : TrustedProjectsLocator {
      override fun getProjectRoots(project: Project): List<Path> {
        if (!armed.get()) {
          return emptyList()
        }
        entered.countDown()
        proceed.await()
        return emptyList()
      }

      override fun getProjectRoots(projectRoot: Path, project: Project?): List<Path> = emptyList()
    }, asDisposable())

    armed.set(true)
    val staleCheck = async(Dispatchers.IO) { TrustedFiles.isTrusted(file, project) }
    withContext(Dispatchers.IO) { entered.await() }
    armed.set(false)

    val locatedProject = TrustedProjectsLocator.locateProject(project)
    application.messageBus.syncPublisher(TrustedProjectsListener.TOPIC).onProjectUntrusted(locatedProject)

    // the check started before the invalidation may still answer with the old verdict, but must not cache it
    proceed.countDown()
    assertTrue(staleCheck.await())
    ExternallyOpenedFiles.getInstance().mark(outsideFile)
    assertFalse(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `a file opened from the command line is marked`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()

    val cliFile = tempPath.resolve("cli.txt")
    Files.writeString(cliFile, "text")

    CommandLineProcessor.processExternalCommandLine(listOf(cliFile.toString()), null)

    val file = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(cliFile))
    assertFalse(TrustedFiles.isTrusted(file, project))
    // let the navigation scheduled by the command line processor finish, then release the editor
    withContext(Dispatchers.EDT) {
      FileEditorManager.getInstance(project).closeFile(file)
    }
  }

  @Test
  fun `the mark list has no size cap`(): Unit = timeoutRunBlocking {
    val store = ExternallyOpenedFiles.getInstance()
    store.loadState(ExternallyOpenedFiles.State())

    // a dropped mark would silently return the full functionality to a file the user never trusted
    val first = tempPath.resolve("file-0.txt")
    for (i in 0 until 1000) {
      store.mark(tempPath.resolve("file-$i.txt"))
    }
    assertTrue(store.isMarked(first))
    assertTrue(store.isMarked(tempPath.resolve("file-999.txt")))
    assertEquals(1000, store.state.paths.size)

    // a repeated mark keeps the single entry
    store.mark(first)
    assertEquals(1000, store.state.paths.size)
  }

  @Test
  fun `a directory is not marked`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val store = ExternallyOpenedFiles.getInstance()
    store.loadState(ExternallyOpenedFiles.State())

    // a dropped directory never opens in an editor, so its mark would only grow the store
    val dirPath = tempPath.resolve("dropped-dir")
    Files.createDirectories(dirPath)
    val dir = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dirPath))
    TrustedFiles.markExternallyOpened(dir)

    assertFalse(store.isMarked(dirPath))
  }

  @Test
  fun `a mark follows the file on a move and returns on the move back`(): Unit =
    timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
      Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
      val project = projectFixture.get()
      val store = ExternallyOpenedFiles.getInstance()

      val sourceDir = Files.createDirectories(tempPath.resolve("source"))
      val targetDir = Files.createDirectories(tempPath.resolve("target"))
      val oldPath = sourceDir.resolve("moved.txt")
      Files.writeString(oldPath, "text")
      val file = requireNotNull(writeIntentReadAction { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(oldPath) })
      val sourceVirtualDir = requireNotNull(file.parent)
      val targetVirtualDir = requireNotNull(writeIntentReadAction { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetDir) })
      TrustedFiles.markExternallyOpened(file)
      assertFalse(TrustedFiles.isTrusted(file, project))

      WriteAction.run<Throwable> { file.move(this, targetVirtualDir) }
      assertFalse(store.isMarked(oldPath))
      assertTrue(store.isMarked(targetDir.resolve("moved.txt")))
      assertTrue(TrustedFiles.isTrustDecidedByFile(file, project))
      assertFalse(TrustedFiles.isTrusted(file, project))

      WriteAction.run<Throwable> { file.move(this, sourceVirtualDir) }
      assertTrue(store.isMarked(oldPath))
      assertFalse(store.isMarked(targetDir.resolve("moved.txt")))
      assertTrue(TrustedFiles.isTrustDecidedByFile(file, project))
    }

  @Test
  fun `a mark follows the file on a move in a background write action`(): Unit = timeoutRunBlocking {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()
    val store = ExternallyOpenedFiles.getInstance()

    val sourceDir = Files.createDirectories(tempPath.resolve("bg-source"))
    val targetDir = Files.createDirectories(tempPath.resolve("bg-target"))
    val oldPath = sourceDir.resolve("moved.txt")
    Files.writeString(oldPath, "text")
    val file = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(oldPath))
    val targetVirtualDir = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetDir))
    TrustedFiles.markExternallyOpened(file)
    assertFalse(TrustedFiles.isTrusted(file, project))

    backgroundWriteAction {
      file.move(this, targetVirtualDir)
    }
    assertFalse(store.isMarked(oldPath))
    assertTrue(store.isMarked(targetDir.resolve("moved.txt")))
    assertTrue(TrustedFiles.isTrustDecidedByFile(file, project))
    assertFalse(TrustedFiles.isTrusted(file, project))
  }

  @Test
  fun `a mark follows the file on a rename`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()
    val store = ExternallyOpenedFiles.getInstance()

    val oldPath = tempPath.resolve("before.txt")
    Files.writeString(oldPath, "text")
    val file = requireNotNull(writeIntentReadAction { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(oldPath) })
    TrustedFiles.markExternallyOpened(file)

    WriteAction.run<Throwable> { file.rename(this, "after.txt") }
    assertFalse(store.isMarked(oldPath))
    assertTrue(store.isMarked(tempPath.resolve("after.txt")))
    assertTrue(TrustedFiles.isTrustDecidedByFile(file, project))
  }

  @Test
  fun `a mark follows a file when its directory moves`(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    Registry.get(TrustedFiles.SAFE_MODE_REGISTRY_KEY).setValue(true, asDisposable())
    val project = projectFixture.get()
    val store = ExternallyOpenedFiles.getInstance()

    val dir = Files.createDirectories(tempPath.resolve("dir"))
    val targetDir = Files.createDirectories(tempPath.resolve("target"))
    val oldPath = dir.resolve("inner.txt")
    Files.writeString(oldPath, "text")
    val file = requireNotNull(writeIntentReadAction { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(oldPath) })
    val virtualDir = requireNotNull(file.parent)
    val targetVirtualDir = requireNotNull(writeIntentReadAction { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetDir) })
    TrustedFiles.markExternallyOpened(file)

    WriteAction.run<Throwable> { virtualDir.move(this, targetVirtualDir) }
    assertFalse(store.isMarked(oldPath))
    assertTrue(store.isMarked(targetDir.resolve("dir").resolve("inner.txt")))
    assertTrue(TrustedFiles.isTrustDecidedByFile(file, project))
  }

  @Test
  fun `a move of an unmarked file keeps the mark list`(): Unit = timeoutRunBlocking {
    val store = ExternallyOpenedFiles.getInstance()
    store.loadState(ExternallyOpenedFiles.State())
    store.mark(tempPath.resolve("marked.txt"))

    assertFalse(store.move(tempPath.resolve("unmarked.txt"), tempPath.resolve("elsewhere.txt")))
    assertEquals(listOf(tempPath.resolve("marked.txt").toString()), store.state.paths)
  }

  @Test
  fun `explicitly trusted paths are listed in the settings and can be revoked`(): Unit = timeoutRunBlocking {
    val trustedFile = tempPath.resolve("listed.txt")
    Files.writeString(trustedFile, "text")

    TrustedProjects.setProjectTrusted(trustedFile, true)
    val trustedPaths = TrustedPaths.getInstance()
    assertTrue(trustedPaths.getExplicitlyTrustedPaths().contains(trustedFile.toString()))

    // removing an entry forgets the decision instead of marking the path untrusted
    trustedPaths.setExplicitlyTrustedPaths(trustedPaths.getExplicitlyTrustedPaths() - trustedFile.toString())
    assertFalse(trustedPaths.getExplicitlyTrustedPaths().contains(trustedFile.toString()))
    assertEquals(ThreeState.UNSURE, TrustedProjects.getProjectTrustedState(trustedFile))
  }
}
