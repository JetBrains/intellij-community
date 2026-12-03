// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration

import com.intellij.history.core.HistoryPathFilter
import com.intellij.history.core.LocalHistoryFacade
import com.intellij.history.core.LocalHistoryTestUtil
import com.intellij.history.core.Paths
import com.intellij.history.core.changes.ChangeSet
import com.intellij.history.core.processContents
import com.intellij.history.core.tree.Entry
import com.intellij.history.core.tree.RootEntry
import com.intellij.ide.highlighter.ModuleFileType
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Clock
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileListener
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.lvcs.impl.RevisionId
import com.intellij.project.stateStore
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.ThrowableRunnable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

/**
 * The setup step that [integrationFixture] runs in the write action after it creates [IntegrationFixture.root].
 */
@TestOnly
fun interface IntegrationSetUp {
  @Throws(Exception::class)
  fun setUp(fixture: IntegrationFixture)
}

/**
 * Creates the fixture of the Local History integration tests. Each test gets a new opened project with one module.
 * The module has [IntegrationFixture.root] as its content root. The test class needs `@TestApplication`.
 *
 * The fixture loads the children of the temp directory before [LocalHistoryImpl.cleanupForNextTest].
 * Thus, Local History records the creation of the temp root as an external change.
 * In one write action, the fixture sets the [Clock] to [clockTime] when it is not `null`, creates [IntegrationFixture.root],
 * and then runs [setUpInWriteAction].
 * The teardown resets the [Clock] and the case sensitivity of [Paths].
 */
@JvmOverloads
@TestOnly
fun integrationFixture(setUpInWriteAction: IntegrationSetUp? = null, clockTime: Long? = null): TestFixture<IntegrationFixture> {
  val tempDirFixture = tempPathFixture()
  @Suppress("DEPRECATION")
  val projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), openAfterCreation = true)
  val moduleFixture = projectFixture.moduleFixture()
  return testFixture("integration") {
    val tempDir = tempDirFixture.init()
    val project = projectFixture.init()
    val module = moduleFixture.init()
    val fixture = withContext(Dispatchers.IO) {
      IndexingTestUtil.waitUntilIndexesAreReady(project)
      VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempDir)!!.children

      LocalHistoryImpl.getInstanceImpl().cleanupForNextTest()

      Clock.reset()
      Paths.useSystemCaseSensitivity()

      val fixture = IntegrationFixture(project, module, tempDir)
      WriteAction.runAndWait<Exception> {
        if (clockTime != null) {
          Clock.setTime(clockTime)
        }
        fixture.root = fixture.createTempVirtualDir()
        PsiTestUtil.addContentRoot(module, fixture.root)
        setUpInWriteAction?.setUp(fixture)
      }
      fixture
    }
    initialized(fixture) {
      Clock.reset()
      Paths.useSystemCaseSensitivity()
    }
  }
}

/**
 * The project, the module and the helpers of a Local History integration test. Create it with [integrationFixture].
 */
@TestOnly
class IntegrationFixture internal constructor(
  val project: Project,
  val module: Module,
  private val tempDir: Path,
) {
  /**
   * The content root of [module]. It is a directory in the temp root of the test.
   */
  lateinit var root: VirtualFile
    internal set

  /**
   * The gateway of the helpers. A test can replace it.
   */
  var gateway: IdeaGateway = IdeaGateway()

  private var tempRoot: VirtualFile? = null

  val vcs: LocalHistoryFacade
    get() = LocalHistoryImpl.getInstanceImpl().facade!!

  val rootEntry: RootEntry
    get() = ReadAction.compute<RootEntry, RuntimeException> { gateway.createTransientRootEntryForPath(gateway.getPathOrUrl(root), true) }

  /**
   * Returns a path in the temp root of the test. The path is outside [root], and nothing is created at it.
   */
  fun newTempPath(name: String): Path = tempRootPath.resolve(name)

  /**
   * Creates a new directory in the temp root of the test through the VFS. The directory is outside [root].
   * The first call creates the temp root on disk and finds it with a refresh, as the temp directory of `HeavyPlatformTestCase` did.
   * Local History records the temp root as an external change.
   */
  @Throws(IOException::class)
  fun createTempVirtualDir(): VirtualFile {
    val tempRoot = tempRoot ?: VirtualFileManager.getInstance().refreshAndFindFileByNioPath(Files.createDirectories(tempRootPath))!!
      .also { tempRoot = it }
    return WriteAction.computeAndWait<VirtualFile, IOException> {
      tempRoot.createChildDirectory(IntegrationFixture::class.java, "dir" + tempRoot.children.size)
    }
  }

  private val tempRootPath: Path
    get() = tempDir.resolve("root")

  @Throws(IOException::class)
  fun createFile(name: String): VirtualFile = createFile(name, null)

  /**
   * Creates the file on disk and finds it with a refresh. The tests fail when the file is created through the VFS.
   */
  @Throws(IOException::class)
  fun createFile(name: String, content: String?): VirtualFile {
    val file = root.toNioPath().resolve(name)
    if (content == null) {
      Files.createFile(NioFiles.createParentDirectories(file))
    }
    else {
      Files.writeString(NioFiles.createParentDirectories(file), content)
    }
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)!!
  }

  fun createDirectory(name: String): VirtualFile = VfsTestUtil.createDir(root, name)

  fun setContent(f: VirtualFile, content: String) {
    setContent(f, content, f.timeStamp + TIMESTAMP_INCREMENT)
  }

  fun setContent(f: VirtualFile, content: Int) {
    setContent(f, content.toByte())
  }

  fun setContent(f: VirtualFile, content: Byte) {
    setBinaryContent(f, byteArrayOf(content), -1, f.timeStamp + TIMESTAMP_INCREMENT, this)
  }

  fun setContent(f: VirtualFile, content: String, timestamp: Long) {
    setBinaryContent(f, content.toByteArray(StandardCharsets.UTF_8), -1, timestamp, this)
  }

  @Throws(IOException::class)
  fun createFileExternally(name: String): String {
    val file = root.toNioPath().resolve(name)
    Files.createFile(NioFiles.createParentDirectories(file))
    return file.toString().replace(File.separatorChar, '/')
  }

  fun createDirectoryExternally(name: String): String {
    val f = File(root.path, name)
    assertTrue(f.mkdirs() || f.isDirectory, f.path)
    return FileUtil.toSystemIndependentName(f.path)
  }

  /**
   * Includes revisions for all ChangeSets plus a current revision.
   */
  fun getRevisionIdsFor(f: VirtualFile): List<RevisionId> {
    return listOf(RevisionId.Current) + getChangesFor(f).map { RevisionId.ChangeSet(it.id) }
  }

  @JvmOverloads
  fun getChangesFor(f: VirtualFile, pattern: String? = null): List<ChangeSet> {
    return LocalHistoryTestUtil.collectChanges(vcs, f.path, project.locationHash, HistoryPathFilter.create(pattern, project))
  }

  fun getEntryFor(changeSet: ChangeSet, f: VirtualFile): Entry? = getEntryFor(RevisionId.ChangeSet(changeSet.id), f)

  fun getCurrentEntry(f: VirtualFile): Entry? = getEntryFor(RevisionId.Current, f)

  fun getEntryFor(revisionId: RevisionId, f: VirtualFile): Entry? {
    return LocalHistoryTestUtil.getEntryFor(vcs, rootEntry, revisionId, f.path)
  }

  /**
   * Creates a module with a module file in the project directory, as `HeavyPlatformTestCase` did.
   */
  fun createModule(moduleName: String): Module = createModule(project, moduleName)

  fun addContentRoot(path: String) {
    addContentRoot(module, path)
  }

  fun addExcludedDir(path: String) {
    WriteAction.runAndWait<RuntimeException> {
      val m = ModuleRootManager.getInstance(module).modifiableModel
      for (e in m.contentEntries) {
        if (e.file != root) continue
        e.addExcludeFolder(VfsUtilCore.pathToUrl(path))
      }
      m.commit()
    }
  }

  fun getContentFor(file: VirtualFile, changeSets: Set<Long>): List<String> {
    val result = ArrayList<String>()
    vcs.processContents(gateway, rootEntry, gateway.getPathOrUrl(file), changeSets, true) { _, content ->
      if (content != null) result.add(content)
      true
    }
    return result
  }

  companion object {
    const val TIMESTAMP_INCREMENT: Int = 3000
    const val FILTERED_DIR_NAME: String = "CVS"

    /**
     * Loads the content, as if someone (for example, the indexing in the dumb mode) did it. Then the content is available to Local History.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun loadContent(f: VirtualFile) {
      f.contentsToByteArray()
    }

    @JvmStatic
    @Throws(IOException::class)
    fun setContentExternally(path: String, content: String) {
      val f = Path.of(path)
      Files.writeString(f, content)
      Files.setLastModifiedTime(f, FileTime.fromMillis(Files.getLastModifiedTime(f).toMillis() + 2000))
    }

    @JvmStatic
    fun setDocumentTextFor(f: VirtualFile, text: String) {
      WriteAction.runAndWait<RuntimeException> {
        val document = FileDocumentManager.getInstance().getDocument(f)
        assertNotNull(document, f.path)
        document!!.setText(text)
      }
    }

    @JvmStatic
    fun createModule(project: Project, moduleName: String): Module {
      val moduleFile = project.stateStore.projectBasePath.resolve(moduleName + ModuleFileType.DOT_DEFAULT_EXTENSION)
      val module = WriteAction.computeAndWait<Module, RuntimeException> {
        ModuleManager.getInstance(project).newModule(moduleFile, ModuleType.EMPTY.id)
      }
      IndexingTestUtil.waitUntilIndexesAreReady(project)
      return module
    }

    @JvmStatic
    fun addContentRoot(module: Module, path: String) {
      WriteAction.runAndWait<RuntimeException> { ModuleRootModificationUtil.addContentRoot(module, FileUtil.toSystemIndependentName(path)) }
    }

    @JvmStatic
    fun addFileListenerDuring(l: VirtualFileListener, r: Runnable) {
      VirtualFileManager.getInstance().addVirtualFileListener(l)
      try {
        r.run()
      }
      finally {
        VirtualFileManager.getInstance().removeVirtualFileListener(l)
      }
    }

    @JvmStatic
    fun assertContent(expected: String?, e: Entry) {
      assertEquals(expected, getContentAsString(e))
    }

    @JvmStatic
    fun getContentAsString(e: Entry): String = String(e.content.bytes, StandardCharsets.UTF_8)

    @JvmStatic
    fun createChildData(dir: VirtualFile, name: String): VirtualFile = rethrowIO {
      WriteAction.computeAndWait<VirtualFile, IOException> { dir.createChildData(dir, name) }
    }

    @JvmStatic
    fun createChildDirectory(dir: VirtualFile, name: String): VirtualFile = rethrowIO {
      WriteAction.computeAndWait<VirtualFile, IOException> { dir.createChildDirectory(dir, name) }
    }

    @JvmStatic
    fun rename(file: VirtualFile, newName: String) {
      rethrowIO { WriteCommandAction.writeCommandAction(null).run(ThrowableRunnable<IOException> { file.rename(file, newName) }) }
    }

    @JvmStatic
    fun move(file: VirtualFile, newParent: VirtualFile) {
      rethrowIO { WriteCommandAction.writeCommandAction(null).run(ThrowableRunnable<IOException> { file.move(file, newParent) }) }
    }

    @JvmStatic
    fun copy(file: VirtualFile, newParent: VirtualFile, copyName: String): VirtualFile = rethrowIO {
      WriteCommandAction.writeCommandAction(null).compute<VirtualFile, IOException> { file.copy(file, newParent, copyName) }
    }

    @JvmStatic
    fun delete(file: VirtualFile) {
      VfsTestUtil.deleteFile(file)
    }

    @JvmStatic
    fun setFileText(file: VirtualFile, text: String) {
      rethrowIO { WriteAction.runAndWait<IOException> { LoadTextUtil.write(null, file, file, text, -1) } }
    }

    @JvmStatic
    fun setBinaryContent(file: VirtualFile, content: ByteArray) {
      rethrowIO { WriteAction.runAndWait<IOException> { file.setBinaryContent(content) } }
    }

    @JvmStatic
    fun setBinaryContent(file: VirtualFile, content: ByteArray, newModificationStamp: Long, newTimeStamp: Long, requestor: Any?) {
      rethrowIO { WriteAction.runAndWait<IOException> { file.setBinaryContent(content, newModificationStamp, newTimeStamp, requestor) } }
    }

    private inline fun <T> rethrowIO(action: () -> T): T {
      try {
        return action()
      }
      catch (e: IOException) {
        throw UncheckedIOException(e)
      }
    }
  }
}
