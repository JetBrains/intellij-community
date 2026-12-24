// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionPoint
import com.intellij.psi.util.CachedValueProvider
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Checks how [PolyContext.get] uses the methods of a [PolyContextProvider] registered without a name,
 * and of a provider with the deprecated name.
 * It also checks the rescan of the project after a change of a context file,
 * and that [PolyContext.get] takes a read action itself.
 */
@TestApplication
class PolyContextProviderTest(testInfo: TestInfo) {
  /**
   * Each test has its own context kind. The extension collector of the first test application caches the providers of a kind.
   * So a provider that a test registers must use a kind that no earlier test read.
   */
  private val kind = "test-kind-${testInfo.testMethod.get().name.replace(' ', '-')}"

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val fileFixture = sourceRootFixture.psiFileFixture("file.txt", "text")
  private val directoryOutsideProjectFixture = tempPathFixture()
  private val disposableFixture = disposableFixture()

  private val project: Project get() = projectFixture.get()
  private val virtualFile: VirtualFile get() = fileFixture.get().virtualFile

  @Test
  fun `the provider gives the name of a file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    assertEquals("file-name", getContext())
  }

  @Test
  fun `the provider gives no name to another file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name", fileName = "other.txt"))
    assertNull(getContext())
  }

  @Test
  fun `the provider gives the name of a file in memory`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    assertEquals("file-name", getContext(LightVirtualFile("file.txt", "text")))
  }

  @Test
  fun `the context of a file is available without a read action on a background thread`() = timeoutRunBlocking {
    registerProvider(readAccessCheckingProvider("directory-name"))
    assertEquals("directory-name", withContext(Dispatchers.Default) { getContextWithoutReadAction() })
  }

  @Test
  fun `the name with the lowest proximity in the directory wins`() = timeoutRunBlocking {
    registerProvider(directoryProvider("far" to 2, "near" to 1))
    registerProvider(directoryProvider("far" to 0))
    assertEquals("far", getContext())
  }

  @Test
  fun `the name of the file wins over a context file`() = timeoutRunBlocking {
    registerProvider(fileProvider("file-name"))
    writeContextFile("context-file")
    assertEquals("file-name", getContext())
  }

  @Test
  fun `a context file wins over the name of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    writeContextFile("context-file")
    assertEquals("context-file", getContext())
  }

  @Test
  fun `a context file with the legacy name wins over the name of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    writeContextFile("legacy", LEGACY_CONTEXT_FILE)
    assertEquals("legacy", getContext())
  }

  @Test
  fun `a context file wins over a context file with the legacy name in the same directory`() = timeoutRunBlocking {
    val legacyFile = writeContextFile("legacy", LEGACY_CONTEXT_FILE)
    assertEquals("legacy", getContext())
    val contextFile = writeContextFile("context-file")
    assertEquals("context-file", getContext())
    edtWriteAction { contextFile.delete(this) }
    assertEquals("legacy", getContext())
    edtWriteAction { legacyFile.delete(this) }
    assertNull(getContext())
  }

  @Test
  fun `a context file with the legacy name in a subdirectory wins over a context file of the parent directory`() = timeoutRunBlocking {
    writeContextFile("parent")
    val subdirectory = edtWriteAction { sourceRootFixture.get().virtualFile.createChildDirectory(this, "sub") }
    val file = edtWriteAction { subdirectory.createChildData(this, "file.txt") }
    edtWriteAction {
      subdirectory.createChildData(this, LEGACY_CONTEXT_FILE).setBinaryContent("""{ "$kind": "legacy" }""".toByteArray())
    }
    assertEquals("legacy", getContext(file))
    assertEquals("parent", getContext())
  }

  /**
   * A background scan lists the files of a directory. It can find a new file on the disk before the VFS applies the creation event.
   * The VFS then does not count the creation as a change of the structure.
   */
  @Test
  fun `a context file applies also when a scan finds it before the creation event`() = timeoutRunBlocking {
    // The VFS lists the files of a directory only one time. No scan lists a directory outside the project before the test does it.
    val path = directoryOutsideProjectFixture.get()
    path.resolve("file.txt").writeText("text")
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path.resolve("file.txt"))!!
    assertNull(getContext(file))
    application.messageBus.connect(disposableFixture.get()).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun before(events: List<VFileEvent>) {
        events.filterIsInstance<VFileCreateEvent>().forEach { it.parent.children }
      }
    })
    writeContextFile("context-file", directory = file.parent)
    assertEquals("context-file", getContext(file))
  }

  @Test
  fun `a new context file rescans the project when it changes the context of a queried file`() = timeoutRunBlocking {
    assertNull(getContext())
    val rescan = expectRescan()
    writeContextFile("context-file")
    withTimeout(10.seconds) { rescan.await() }
  }

  @Test
  fun `a new context file of the base directory rescans the project when it changes the context of a file in memory`() = timeoutRunBlocking {
    val file = LightVirtualFile("file.txt", "text")
    assertNull(getContext(file))
    val rescan = expectRescan()
    @Suppress("DEPRECATION")
    writeContextFile("context-file", directory = project.baseDir)
    withTimeout(10.seconds) { rescan.await() }
    assertEquals("context-file", getContext(file))
  }

  @Test
  fun `a new context file of another directory does not rescan the project`() = timeoutRunBlocking {
    assertNull(getContext())
    val subdirectory = edtWriteAction { sourceRootFixture.get().virtualFile.createChildDirectory(this, "sub") }
    val changes = subscribeToChanges()
    val rescan = expectRescan()
    edtWriteAction {
      subdirectory.createChildData(this, PolyContext.POLY_CONTEXT_FILE).setBinaryContent("""{ "$kind": "sub" }""".toByteArray())
    }
    withTimeout(10.seconds) { changes.receive() }
    // A rescan starts from an EDT event, which runs before this one.
    withContext(Dispatchers.EDT) {}
    assertFalse(rescan.isCompleted, "A context file must not rescan the project for a file outside its directory")
  }

  @Test
  fun `a provider without a name forbids the names of the directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0, "b" to 1))
    registerProvider(object : PolyContextProvider {
      override fun getForbiddenNames(contextFile: VirtualFile, project: Project): Set<String> = setOf("a", "b")
    })
    assertNull(getContext())
  }

  @Test
  fun `the next closest name applies when a provider forbids the closest name`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0, "b" to 1, "c" to 2))
    registerProvider(object : PolyContextProvider {
      override fun getForbiddenNames(contextFile: VirtualFile, project: Project): Set<String> = setOf("a")
    })
    assertEquals("b", getContext())
  }

  @Test
  fun `a provider without a name does not forbid the name of a file provider`() = timeoutRunBlocking {
    registerProvider(fileProvider("file"))
    registerProvider(directoryProvider("directory" to 0))
    registerProvider(object : PolyContextProvider {
      override fun getForbiddenNames(contextFile: VirtualFile, project: Project): Set<String> = setOf("file", "directory")
    })
    assertEquals("file", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `the platform does not call isForbidden of a provider without a name`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    registerProvider(object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("directory", getContext())
  }

  @Test
  fun `a file in memory gets the names of the project directory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    assertEquals("directory", getContext(LightVirtualFile("file.txt", "text")))
  }

  @Test
  fun `a provider without a name can forbid the names of the directory for a file in memory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("directory" to 0))
    registerProvider(object : PolyContextProvider {
      override fun getForbiddenNames(contextFile: VirtualFile, project: Project): Set<String> =
        if (contextFile.isInLocalFileSystem) emptySet() else setOf("directory")
    })
    assertNull(getContext(LightVirtualFile("file.txt", "text")))
    assertEquals("directory", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name gives this name`() = timeoutRunBlocking {
    registerNamedProvider("named", object : PolyContextProvider {
      override fun isEnabled(file: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("named", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name gets no file in memory`() = timeoutRunBlocking {
    registerNamedProvider("named", object : PolyContextProvider {
      override fun isEnabled(file: VirtualFile, project: Project): Boolean = true
    })
    assertNull(getContext(LightVirtualFile("file.txt", "text")))
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name forbids only this name`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0, "b" to 1))
    registerNamedProvider("a", object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("b", getContext())
  }

  @Suppress("DEPRECATION")
  @Test
  fun `a provider with a name forbids nothing for a file in memory`() = timeoutRunBlocking {
    registerProvider(directoryProvider("a" to 0))
    registerNamedProvider("a", object : PolyContextProvider {
      override fun isForbidden(contextFile: VirtualFile, project: Project): Boolean = true
    })
    assertEquals("a", getContext(LightVirtualFile("file.txt", "text")))
  }

  private fun fileProvider(name: String, fileName: String = "file.txt"): PolyContextProvider =
    object : PolyContextProvider {
      override fun getContextName(project: Project, file: VirtualFile): String? =
        name.takeIf { file.name == fileName }
    }

  private fun directoryProvider(vararg proximity: Pair<String, Int>): PolyContextProvider =
    object : PolyContextProvider {
      override fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<String, Int>> =
        CachedValueProvider.Result(mapOf(*proximity), ModificationTracker.NEVER_CHANGED)
    }

  /**
   * Gives [name] to each directory, and fails without read access.
   */
  private fun readAccessCheckingProvider(name: String): PolyContextProvider =
    object : PolyContextProvider {
      override fun getContextNames(project: Project, directory: VirtualFile): CachedValueProvider.Result<Map<String, Int>> {
        ThreadingAssertions.assertReadAccess()
        return CachedValueProvider.Result(mapOf(name to 1), ModificationTracker.NEVER_CHANGED)
      }
    }

  private suspend fun writeContextFile(
    name: String,
    fileName: String = PolyContext.POLY_CONTEXT_FILE,
    directory: VirtualFile = sourceRootFixture.get().virtualFile,
  ): VirtualFile =
    edtWriteAction {
      directory
        .createChildData(this, fileName)
        .also { it.setBinaryContent("""{ "$kind": "$name" }""".toByteArray()) }
    }

  private fun subscribeToChanges(): Channel<Unit> {
    val changes = Channel<Unit>(Channel.UNLIMITED)
    project.messageBus.connect(disposableFixture.get()).subscribe(PolyContextChangeListener.TOPIC, PolyContextChangeListener {
      changes.trySend(Unit)
    })
    return changes
  }

  private fun expectRescan(): CompletableDeferred<Unit> {
    val rescan = CompletableDeferred<Unit>()
    project.messageBus.connect(disposableFixture.get()).subscribe(ModuleRootListener.TOPIC, object : ModuleRootListener {
      override fun rootsChanged(event: ModuleRootEvent) {
        rescan.complete(Unit)
      }
    })
    return rescan
  }

  private suspend fun getContext(file: VirtualFile = virtualFile): String? =
    readAction { PolyContext.get(kind, file, project) }

  /**
   * Calls [PolyContext.get] again while a write action is pending, for example one of the scan after the project opens.
   */
  private suspend fun getContextWithoutReadAction(): String? {
    while (true) {
      try {
        return PolyContext.get(kind, virtualFile, project)
      }
      catch (_: ReadAction.CannotReadException) {
        delay(10.milliseconds)
      }
    }
  }

  private fun registerProvider(provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, provider), disposableFixture.get())
  }

  @Suppress("DEPRECATION")
  private fun registerNamedProvider(name: String, provider: PolyContextProvider) {
    PolyContext.POLY_SYMBOLS_CONTEXT_EP.point!!
      .registerExtension(PolyContextProviderExtensionPoint(kind, name, provider), disposableFixture.get())
  }
}

@Suppress("DEPRECATION")
private val LEGACY_CONTEXT_FILE: String = PolyContext.POLY_SYMBOLS_CONTEXT_FILE
