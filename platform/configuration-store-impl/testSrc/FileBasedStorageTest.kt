// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.facet.FacetManager
import com.intellij.facet.mock.MockFacet
import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.ide.GeneralSettings
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.ProjectBulkFileListener
import com.intellij.openapi.vfs.ProjectBulkFileListenerRegistry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.platform.settings.SettingsController
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.runInLoadComponentStateMode
import com.intellij.testFramework.useProjectAsync
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.RandomAccessFile
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class FileBasedStorageTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  @TempDir
  private lateinit var projectDir: Path

  @Test
  fun `lookup does not resolve a foreign path as a local file`(): Unit = timeoutRunBlocking {
    val localFile = projectDir.resolve("test.xml")
    localFile.writeText("<state />")
    val fileManager = VirtualFileManager.getInstance()
    assertThat(fileManager.refreshAndFindFileByNioPath(localFile)).isNotNull()

    FileSystems.newFileSystem(projectDir.resolve("test.zip"), mapOf("create" to "true")).use { fileSystem ->
      val foreignPath = fileSystem.getPath(localFile.toAbsolutePath().toString())
      assertThat(fileManager.findFileByNioPath(foreignPath)).isNull()
      assertThat(findFileByNioPathRefreshIfNeeded(foreignPath, requestor = null)).isNull()
    }
  }

  @Test
  fun `VFS save uses NIO for files in another file system`(): Unit = timeoutRunBlocking {
    FileSystems.newFileSystem(projectDir.resolve("storage.zip"), mapOf("create" to "true")).use { fileSystem ->
      val file = fileSystem.getPath("/test.xml")
      val storage = createFileStorage(file)

      storage.saveState("saved")
      assertThat(file.readText()).contains("value=\"saved\"")

      storage.saveState(null)
      assertThat(file).doesNotExist()
    }
  }

  @Test
  fun `lookup refreshes new directories with the requestor`(): Unit = timeoutRunBlocking {
    val fileManager = VirtualFileManager.getInstance()
    val root = fileManager.refreshAndFindFileByNioPath(projectDir)!!
    assertThat(root.children).isEmpty()
    val file = projectDir.resolve("new/nested/test.xml")
    file.parent.createDirectories()
    file.writeText("<state />")
    val observed = CopyOnWriteArrayList<VFileEvent>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        observed.addAll(events.filter { it.path.startsWith(projectDir.invariantSeparatorsPathString + "/") })
      }
    })
    val requestor = object : StorageManagerFileWriteRequestor {}

    assertThat(findFileByNioPathRefreshIfNeeded(file, requestor)).isNotNull()
    assertThat(observed).isNotEmpty()
    assertThat(observed).allSatisfy { assertThat(it.requestor).isSameAs(requestor) }

    observed.clear()
    assertThat(findFileByNioPathRefreshIfNeeded(file, requestor)).isEqualTo(fileManager.findFileByNioPath(file))
    assertThat(findFileByNioPathRefreshIfNeeded(file.resolveSibling("missing.xml"), requestor = null)).isNull()
    assertThat(observed).isEmpty()
  }

  @Test
  @RegistryKey(key = "ide.configuration.store.use.legacy.nio.write", value = "true")
  fun `legacy save reports only storage write events`(): Unit = timeoutRunBlocking(timeout = 60.seconds) {
    withProject { project, _, _ ->
      val file = projectDir.resolve(".idea/test.iml")
      val observed = CopyOnWriteArrayList<VFileEvent>()
      ProjectBulkFileListenerRegistry.getInstance(project).addListener(object : ProjectBulkFileListener {
        override fun afterVfsChange(events: List<VFileEvent>, project: Project) {
          observed.addAll(events.filter { it.path == file.invariantSeparatorsPathString || it.path == file.parent.invariantSeparatorsPathString })
        }
      }, disposable)

      val storage = object : FileBasedStorage(file = file, fileSpec = "test.iml", rootElementName = "module", roamingType = RoamingType.DISABLED) {
        override val controller: SettingsController? = null
      }
      val session = storage.createSaveSessionProducer()!!
      session.setState(component = null, componentName = "test", pluginId = PluginManagerCore.CORE_ID,
                       state = Element("state").setAttribute("value", "test"))
      val events = ArrayList<VFileEvent>()
      session.createSaveSession()!!.save(events)

      assertThat(observed).hasSize(1)
      assertThat(observed.single()).isInstanceOf(VFileCreateEvent::class.java)
      assertThat(observed.single().path).isEqualTo(file.parent.invariantSeparatorsPathString)
      assertThat(observed.single().requestor).isSameAs(RELOADING_STORAGE_WRITE_REQUESTOR)
      observed.clear()
      RefreshQueue.getInstance().processEvents(events)
      assertThat(observed).hasSize(1)
      assertThat(observed.single()).isInstanceOf(VFileCreateEvent::class.java)
      assertThat(observed.single().requestor).isInstanceOf(StorageManagerFileWriteRequestor::class.java)
      assertThat(VirtualFileManager.getInstance().findFileByNioPath(file)).isNotNull()
    }
  }

  @Test
  fun `NIO writes wait for all sessions to prepare`(): Unit = timeoutRunBlocking {
    assertNioWriteIsDeferred(collectEvents = false)
  }

  @Test
  @RegistryKey(key = "ide.configuration.store.use.legacy.nio.write", value = "true")
  fun `legacy NIO writes wait for all sessions to prepare`(): Unit = timeoutRunBlocking {
    assertNioWriteIsDeferred(collectEvents = true)
  }

  private suspend fun assertNioWriteIsDeferred(collectEvents: Boolean) {
    val file = projectDir.resolve("test.xml")
    var customSaveRan = false
    val customSession = object : SaveSession {
      override suspend fun save(events: MutableList<VFileEvent>?) {
        customSaveRan = true
      }
    }
    val session = createFileStorage(file).createTestSaveSession("new")
    val check = checkDuringPreparation {
      assertThat(customSaveRan).isFalse()
      assertThat(file).doesNotExist()
    }
    val result = SaveResult()
    saveSessions(listOf(customSession, session, check), result, collectVfsEvents = collectEvents)
    result.rethrow()
    assertThat(customSaveRan).isTrue()
    assertThat(file.readText()).contains("value=\"new\"")
  }

  @Test
  fun `provider writes and deletes wait for VFS sessions to prepare`(): Unit = timeoutRunBlocking {
    assertProviderWritesAreDeferred(collectEvents = true)
  }

  @Test
  fun `provider writes and deletes wait for NIO sessions to prepare`(): Unit = timeoutRunBlocking {
    assertProviderWritesAreDeferred(collectEvents = false)
  }

  private suspend fun assertProviderWritesAreDeferred(collectEvents: Boolean) {
    val writtenFile = projectDir.resolve("provider.xml")
    val fallbackFile = projectDir.resolve("fallback.xml")
    val retainedFile = projectDir.resolve("retained.xml")
    createFileStorage(fallbackFile).saveState("old", collectEvents = false)
    createFileStorage(retainedFile).saveState("old", collectEvents = false)

    val deleteAttempts = ArrayList<String>()
    val provider = object : StreamProvider by DummyStreamProvider {
      override fun write(fileSpec: String, content: ByteArray, roamingType: RoamingType) {
        Files.write(writtenFile, content)
      }

      override fun delete(fileSpec: String, roamingType: RoamingType): Boolean {
        deleteAttempts.add(fileSpec)
        return fileSpec == "retained.xml"
      }
    }
    val sessions = listOf(
      createFileStorage(writtenFile, provider).createTestSaveSession("new"),
      createFileStorage(fallbackFile, provider).createTestSaveSession(null),
      createFileStorage(retainedFile, provider).createTestSaveSession(null),
      checkDuringPreparation {
        assertThat(deleteAttempts).isEmpty()
        assertThat(writtenFile).doesNotExist()
        assertThat(fallbackFile).exists()
        assertThat(retainedFile).exists()
      },
    )
    val result = SaveResult()
    saveSessions(sessions, result, collectVfsEvents = collectEvents)
    result.rethrow()

    assertThat(writtenFile.readText()).contains("value=\"new\"")
    assertThat(deleteAttempts).containsExactly("fallback.xml", "retained.xml")
    assertThat(fallbackFile).doesNotExist()
    assertThat(retainedFile).exists()
  }

  @Test
  fun `cancellation during preparation skips deferred writes`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("test.xml")
    val session = createFileStorage(file).createTestSaveSession("new")
    val cancel = checkDuringPreparation { currentCoroutineContext().cancel() }
    launch {
      saveSessions(listOf(session, cancel), SaveResult(), collectVfsEvents = false)
    }.join()

    assertThat(file).doesNotExist()
  }

  /** Creates a session that runs [check] during preparation without queuing a file operation. */
  private fun checkDuringPreparation(check: suspend () -> Unit): StorageSaveSession = object : StorageSaveSession {
    override suspend fun prepareSave(fileWriter: StorageFileWriter) = check()
  }

  @Test
  fun `VFS save publishes changes without collecting refresh events`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("new/nested/test.iml")
    val storage = createFileStorage(file)
    val observed = CopyOnWriteArrayList<VFileEvent>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        observed.addAll(events.filter { it.path.startsWith(projectDir.invariantSeparatorsPathString + "/") })
      }
    })

    storage.saveState("one")
    assertThat(observed.filterIsInstance<VFileCreateEvent>().map { it.path }).contains(file.invariantSeparatorsPathString)
    assertThat(observed).allSatisfy {
      assertThat(it.requestor).isInstanceOf(StorageManagerFileWriteRequestor::class.java).isNotSameAs(RELOADING_STORAGE_WRITE_REQUESTOR)
    }
    val virtualFile = VirtualFileManager.getInstance().findFileByNioPath(file)!!
    assertThat(virtualFile.contentsToByteArray().decodeToString()).contains("value=\"one\"")

    observed.clear()
    storage.saveState("two")
    assertThat(observed.single()).isInstanceOf(VFileContentChangeEvent::class.java)
    assertThat(virtualFile.contentsToByteArray().decodeToString()).contains("value=\"two\"")

    observed.clear()
    storage.saveState("three", collectEvents = false)
    assertThat(observed).isEmpty()
    assertThat(file.readText()).contains("value=\"three\"")

    storage.saveState(null)
    assertThat(observed.single()).isInstanceOf(VFileDeleteEvent::class.java)
    assertThat(virtualFile.isValid).isFalse()
    assertThat(observed.single().requestor).isInstanceOf(StorageManagerFileWriteRequestor::class.java)
  }

  @Test
  fun `safe write preserves permissions and hard links for a regular file`(): Unit = timeoutRunBlocking {
    assumeTrue("posix" in projectDir.fileSystem.supportedFileAttributeViews())
    val file = projectDir.resolve("test.iml")
    val permissions = PosixFilePermissions.fromString("rw-------")
    Files.createFile(file, PosixFilePermissions.asFileAttribute(permissions))
    val link = Files.createLink(projectDir.resolve("shared.iml"), file)
    val storage = createFileStorage(file)
    storage.preloadStorageData(isEmpty = true)
    val settings = GeneralSettings.getInstance()
    val safeWrite = settings.isUseSafeWrite
    try {
      settings.isUseSafeWrite = true
      storage.saveState("saved")
    }
    finally {
      settings.isUseSafeWrite = safeWrite
    }

    assertThat(Files.getPosixFilePermissions(file)).isEqualTo(permissions)
    assertThat(Files.isSameFile(file, link)).isTrue()
    assertThat(link.readText()).contains("value=\"saved\"")
  }

  @Test
  fun `VFS save updates a regular file above the content limit`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("test.iml")
    RandomAccessFile(file.toFile(), "rw").use { it.setLength(FileSizeLimit.getContentLoadLimit("iml").toLong() + 1) }
    val storage = createFileStorage(file)
    storage.preloadStorageData(isEmpty = true)

    storage.saveState("saved")

    assertThat(file.readText()).contains("value=\"saved\"")
  }

  @Test
  fun `VFS save writes through a symlink to a large file`(): Unit = timeoutRunBlocking {
    assumeTrue(IoTestUtil.isSymLinkCreationSupported)
    val target = projectDir.resolve("shared.iml")
    val contentLimit = FileSizeLimit.getContentLoadLimit("iml").toLong()
    RandomAccessFile(target.toFile(), "rw").use { it.setLength(contentLimit + 1) }
    val file = Files.createSymbolicLink(projectDir.resolve("test.iml"), target.fileName)
    val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)!!
    assertThat(virtualFile.length).isGreaterThan(contentLimit)
    val observed = CopyOnWriteArrayList<VFileContentChangeEvent>()
    ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun after(events: List<VFileEvent>) {
        observed.addAll(events.filterIsInstance<VFileContentChangeEvent>().filter { it.file == virtualFile })
      }
    })

    val storage = createFileStorage(file)
    storage.preloadStorageData(isEmpty = true)
    val settings = GeneralSettings.getInstance()
    val safeWrite = settings.isUseSafeWrite
    try {
      settings.isUseSafeWrite = true
      storage.saveState("saved")
      ManagingFS.getInstance().flushPendingUpdates(virtualFile)
    }
    finally {
      settings.isUseSafeWrite = safeWrite
    }

    assertThat(Files.readSymbolicLink(file)).isEqualTo(target.fileName)
    assertThat(target.readText()).contains("value=\"saved\"")
    assertThat(observed.single().requestor).isInstanceOf(StorageManagerFileWriteRequestor::class.java)
  }

  @Test
  fun `VFS save recreates a cached directory deleted through NIO`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("projects/default/cache-state.xml")
    val storage = createFileStorage(file)
    storage.saveState("old")
    val fileManager = VirtualFileManager.getInstance()
    val cachedFile = checkNotNull(fileManager.findFileByNioPath(file))
    Files.delete(file)
    Files.delete(file.parent)
    assertThat(cachedFile.isValid).isTrue()

    storage.saveState("new")

    assertThat(file.readText()).contains("value=\"new\"")
    val savedFile = checkNotNull(fileManager.findFileByNioPath(file))
    assertThat(savedFile.contentsToByteArray().decodeToString()).isEqualTo(file.readText())
  }

  @Test
  fun `VFS save deletes a file created through NIO before refresh`(): Unit = timeoutRunBlocking {
    val fileManager = VirtualFileManager.getInstance()
    val root = fileManager.refreshAndFindFileByNioPath(projectDir)!!
    assertThat(root.children).isEmpty()
    val file = projectDir.resolve("test.iml")
    val storage = createFileStorage(file)
    storage.saveState("old", collectEvents = false)
    assertThat(fileManager.findFileByNioPath(file)).isNull()

    storage.saveState(null)

    assertThat(file).doesNotExist()
    assertThat(fileManager.findFileByNioPath(file)).isNull()
  }

  @Test
  fun `VFS save can retry a read-only file after saving other files`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("read-only.iml")
    val otherFile = projectDir.resolve("other.iml")
    val storage = createFileStorage(file)
    storage.saveState("old")
    val fileManager = VirtualFileManager.getInstance()
    val virtualFile = fileManager.findFileByNioPath(file)!!
    val manager = SaveSessionProducerManager()
    manager.getProducer(storage)!!.setState(null, "test", PluginManagerCore.CORE_ID, Element("state").setAttribute("value", "new"))
    manager.getProducer(createFileStorage(otherFile))!!.setState(null, "test", PluginManagerCore.CORE_ID, Element("state").setAttribute("value", "saved"))

    val result = SaveResult()
    edtWriteAction { virtualFile.isWritable = false }
    try {
      manager.save(result, collectVfsEvents = true)
      result.rethrow()
      assertThat(result.readonlyFiles.single().file.path).isEqualTo(virtualFile.path)
      assertThat(virtualFile.contentsToByteArray().decodeToString()).contains("value=\"old\"")
      assertThat(fileManager.findFileByNioPath(otherFile)!!.contentsToByteArray().decodeToString()).contains("value=\"saved\"")
    }
    finally {
      edtWriteAction { virtualFile.isWritable = true }
    }

    val retryResult = SaveResult()
    saveSessions(result.readonlyFiles.map { it.session }, retryResult, collectVfsEvents = true)
    retryResult.rethrow()
    assertThat(retryResult.readonlyFiles).isEmpty()
    assertThat(virtualFile.contentsToByteArray().decodeToString()).contains("value=\"new\"")
  }

  @Test
  fun `VFS save follows a path changed by another session`(): Unit = timeoutRunBlocking {
    val file = projectDir.resolve("module.iml")
    val renamedFile = projectDir.resolve("renamed.iml")
    val storage = createFileStorage(file)
    storage.saveState("old")
    val virtualFile = VirtualFileManager.getInstance().findFileByNioPath(file)!!
    val producer = storage.createSaveSessionProducer()!!
    producer.setState(null, "test", PluginManagerCore.CORE_ID, Element("state").setAttribute("value", "new"))

    val rename = object : SaveSession {
      override suspend fun save(events: MutableList<VFileEvent>?) {
        edtWriteAction {
          virtualFile.rename(this, "renamed.iml")
          storage.setFile(virtualFile, renamedFile)
        }
      }
    }
    val result = SaveResult()
    saveSessions(listOf(producer.createSaveSession()!!, rename), result, collectVfsEvents = true)
    result.rethrow()

    assertThat(file).doesNotExist()
    assertThat(virtualFile.contentsToByteArray().decodeToString()).contains("value=\"new\"")
  }

  private fun createFileStorage(file: Path, provider: StreamProvider? = null): FileBasedStorage {
    return object : FileBasedStorage(
      file = file,
      fileSpec = file.fileName.toString(),
      rootElementName = "module",
      roamingType = RoamingType.DISABLED,
      provider = provider,
    ) {
      override val controller: SettingsController? = null
    }
  }

  /** Creates a save session for the test component. A null [value] requests deletion. */
  private fun FileBasedStorage.createTestSaveSession(value: String?): SaveSession {
    val producer = createSaveSessionProducer()!!
    val state = value?.let { Element("state").setAttribute("value", it) }
    producer.setState(component = null, componentName = "test", pluginId = PluginManagerCore.CORE_ID, state = state)
    return producer.createSaveSession()!!
  }

  /** Saves directly and checks that the VFS path adds no synthetic events when [collectEvents] is true. */
  private suspend fun FileBasedStorage.saveState(value: String?, collectEvents: Boolean = true) {
    val events = if (collectEvents) ArrayList<VFileEvent>() else null
    createTestSaveSession(value).save(events)
    if (events != null) {
      assertThat(events).isEmpty()
    }
  }

  @Test
  fun `the first save preserves newer facet configuration and external changes still reload`(): Unit = timeoutRunBlocking(timeout = 60.seconds) {
    registerFacetType(MockFacetType(), disposable)
    withProject { project, module, root ->
      val manager = FacetManager.getInstance(module)
      val facet = MockFacet(module, "test")
      edtWriteAction {
        manager.createModifiableModel().apply {
          addFacet(facet)
          commit()
        }
      }

      val changedDuringSave = AtomicBoolean()
      val directoryPath = projectDir.resolve(".idea").invariantSeparatorsPathString
      ProjectBulkFileListenerRegistry.getInstance(project).addListener(object : ProjectBulkFileListener {
        override fun afterVfsChange(events: List<VFileEvent>, project: Project) {
          if (events.any { it is VFileCreateEvent && it.path == directoryPath } && changedDuringSave.compareAndSet(false, true)) {
            facet.configuration.data = "configured"
            manager.facetConfigurationChanged(facet)
          }
        }
      }, disposable)

      assertThat(saveSettings(project)).isTrue()
      assertThat(changedDuringSave).isTrue()
      val file = projectDir.resolve(".idea/test.iml")
      assertThat(file.readText()).doesNotContain("data=\"configured\"")

      StoreReloadManager.getInstance(project).reloadChangedStorageFiles()
      assertThat(manager.getFacetByType(MockFacetType.ID)!!.configuration.data).isEqualTo("configured")
      assertThat(saveSettings(project)).isTrue()
      assertThat(file.readText()).contains("data=\"configured\"")

      val xml = JDOMUtil.load(file)
      val configuration = xml.getChildren("component").single { it.getAttributeValue("name") == "FacetManager" }
        .getChild("facet").getChild("configuration")
      configuration.setAttribute("data", "external")
      file.writeText(JDOMUtil.write(xml))
      RefreshQueue.getInstance().refresh(recursive = true, files = listOf(root))
      StoreReloadManager.getInstance(project).reloadChangedStorageFiles()
      assertThat(manager.getFacetByType(MockFacetType.ID)!!.configuration.data).isEqualTo("external")
    }
  }

  private suspend fun withProject(action: suspend (Project, Module, VirtualFile) -> Unit) {
    val project = ProjectManagerEx.getInstanceEx().openProjectAsync(projectDir, OpenProjectTask {
      isNewProject = true
      createModule = false
      runConfigurators = false
      useDefaultProjectAsTemplate = false
    })!!
    project.useProjectAsync {
      project.runInLoadComponentStateMode {
        val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectDir)!!
        val module = edtWriteAction {
          ModuleManager.getInstance(project).newModule(projectDir.resolve(".idea/test.iml"), "JAVA_MODULE").also { module ->
            ModuleRootManager.getInstance(module).modifiableModel.apply {
              addContentEntry(root)
              commit()
            }
          }
        }
        assertThat(projectDir.resolve(".idea").exists()).isFalse()
        action(project, module, root)
      }
    }
  }
}
