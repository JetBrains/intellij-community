// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.AccessToken
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.command.undo.DocumentReferenceManager
import com.intellij.openapi.command.undo.DocumentReferenceProvider
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.LineStatusTrackerTestUtil.parseInput
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListManagerGate
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.changes.ChangeProvider
import com.intellij.openapi.vcs.changes.ChangelistBuilder
import com.intellij.openapi.vcs.changes.ContentRevision
import com.intellij.openapi.vcs.changes.CurrentContentRevision
import com.intellij.openapi.vcs.changes.LocalChangeList
import com.intellij.openapi.vcs.changes.SimpleContentRevision
import com.intellij.openapi.vcs.changes.VcsDirtyScope
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManagerImpl
import com.intellij.openapi.vcs.changes.VcsFreezingProcess
import com.intellij.openapi.vcs.changes.committed.MockAbstractVcs
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vcs.impl.projectlevelman.AllVcsesI
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.vcs.changes.ChangesUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestApplicationManager
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.io.createDirectories
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.nio.file.Paths
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * Creates a [ChangeListsTestFixture] for one test in the project of [projectFixture].
 * Declare it as an instance field, and declare the project fixture in the companion, with `openAfterCreation = true`.
 */
@TestOnly
fun changeListsFixture(projectFixture: TestFixture<Project>): TestFixture<ChangeListsTestFixture> =
  changeListsFixture(projectFixture, ::ChangeListsTestFixture)

/**
 * Creates the fixture that [create] returns, and runs its setup and its teardown on the EDT.
 *
 * The fixture registers a mock VCS for a test root directory in the project directory.
 * The name of the directory is the name of the test method without the `test` prefix.
 * After the test, the fixture deletes the directory,
 * cleans the project with [TestApplicationManager.cleanUpProjectForNextTest],
 * and disposes [ChangeListsTestFixture.testRootDisposable], as a JUnit 3 light test does.
 */
@TestOnly
fun <F : ChangeListsTestFixture> changeListsFixture(
  projectFixture: TestFixture<Project>,
  create: (project: Project, testRootDisposable: Disposable, testName: String) -> F,
): TestFixture<F> = testFixture { context ->
  val project = projectFixture.init()
  val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, true)
  val disposable = Disposer.newCheckedDisposable(context.uniqueId)
  val fixture = create(project, disposable, testName)
  withContext(Dispatchers.EDT) {
    try {
      fixture.setUp()
    }
    catch (e: Throwable) {
      runCatching { fixture.tearDown() }.exceptionOrNull()?.let(e::addSuppressed)
      throw e
    }
  }
  initialized(fixture) {
    withContext(Dispatchers.EDT) {
      fixture.tearDown()
    }
  }
}

/**
 * Runs [task] with the fixture as the receiver on the EDT.
 * The change list manager, the line status trackers and the undo manager need the EDT and the write-intent lock.
 */
@TestOnly
fun <F : ChangeListsTestFixture> F.runTest(task: F.() -> Unit) {
  timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      task(this@runTest)
    }
  }
}

/**
 * A mock VCS with a [MyMockChangeProvider] for the [testRoot] directory, and the helpers to change the files and the change lists.
 */
@TestOnly
open class ChangeListsTestFixture(
  val project: Project,
  val testRootDisposable: Disposable,
  private val testName: String,
) {
  companion object {
    val DEFAULT: String = LocalChangeList.getDefaultName()

    @JvmStatic
    fun createMockFileEditor(document: Document): FileEditor {
      val editor = mock<FileEditor>(extraInterfaces = arrayOf(DocumentReferenceProvider::class))
      val references = listOf(DocumentReferenceManager.getInstance().create(document))
      whenever((editor as DocumentReferenceProvider).documentReferences).thenReturn(references)
      return editor
    }
  }

  lateinit var vcs: MyMockVcs
  lateinit var changeProvider: MyMockChangeProvider

  lateinit var clm: ChangeListManagerImpl
  lateinit var dirtyScopeManager: VcsDirtyScopeManagerImpl

  lateinit var testRoot: VirtualFile

  private lateinit var vcsManager: ProjectLevelVcsManagerImpl

  var arePartialChangelistsSupported: Boolean = true

  internal open fun setUp() {
    val testRootPath = Paths.get(project.basePath!!).resolve(testName).createDirectories()
    testRoot = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(testRootPath)!!

    vcs = MyMockVcs(project)
    changeProvider = MyMockChangeProvider()
    vcs.changeProvider = changeProvider

    clm = ChangeListManagerImpl.getInstanceImpl(project)
    dirtyScopeManager = VcsDirtyScopeManager.getInstance(project) as VcsDirtyScopeManagerImpl

    vcsManager = ProjectLevelVcsManager.getInstance(project) as ProjectLevelVcsManagerImpl
    vcsManager.registerVcs(vcs)
    vcsManager.directoryMappings = listOf(VcsDirectoryMapping(testRoot.path, vcs.name))
    vcsManager.waitForInitialized()
    assertTrue(vcsManager.hasActiveVcss())

    resetTestState()
  }

  internal open fun tearDown() {
    runAll(
      { resetSettings() },
      { resetChanges() },
      { resetChangelists() },
      { vcsManager.directoryMappings = emptyList() },
      { project.getServiceIfCreated(AllVcsesI::class.java)?.unregisterManually(vcs) },
      { runWriteAction { testRoot.delete(this) } },
      { TestApplicationManager.cleanUpProjectForNextTest(project) },
      { Disposer.dispose(testRootDisposable) },
    )
  }

  protected open fun resetSettings() {
    arePartialChangelistsSupported = false
  }

  fun resetTestState() {
    resetSettings()
    resetChanges()
    resetChangelists()
    resetTestRootContent()
  }

  private fun resetTestRootContent() {
    VfsUtil.markDirtyAndRefresh(false, true, true, testRoot)
    runWriteAction { testRoot.children.forEach { child -> child.delete(this) } }
  }

  private fun resetChanges() {
    changeProvider.changes.clear()
    changeProvider.files.clear()
    clm.waitUntilRefreshed()
  }

  private fun resetChangelists() {
    clm.addChangeList(LocalChangeList.getDefaultName(), null)
    clm.setDefaultChangeList(LocalChangeList.getDefaultName())
    for (changeListName in clm.changeLists.map { it.name }) {
      if (changeListName != LocalChangeList.getDefaultName()) clm.removeChangeList(changeListName)
    }
    clm.waitUntilRefreshed()
  }


  fun addLocalFile(name: String, content: String, baseContent: String? = null): VirtualFile {
    val file = createLocalFile(name, content)
    assertFalse(changeProvider.files.contains(file))
    changeProvider.files.add(file)

    if (baseContent != null) {
      setBaseVersion(name, baseContent)
    }

    return file
  }

  fun createLocalFile(name: String, content: String): VirtualFile {
    return runWriteAction {
      val file = testRoot.createChildData(this, name)
      VfsUtil.saveText(file, parseInput(content))
      file
    }
  }

  fun removeLocalFile(name: String) {
    val file = runWriteAction {
      val file = VfsUtil.findRelativeFile(testRoot, name)
      file!!.delete(this)
      file
    }

    assertTrue(changeProvider.files.contains(file))
    changeProvider.files.remove(file)
  }

  fun setBaseVersion(name: String, baseContent: String?) {
    setBaseVersion(name, baseContent, name)
  }

  fun setBaseVersion(name: String, baseContent: String?, oldName: String) {
    val contentRevision: ContentRevision? = when (baseContent) {
      null -> null
      else -> SimpleContentRevision(parseInput(baseContent), oldName.toFilePath, baseContent)
    }

    changeProvider.changes[name.toFilePath] = contentRevision
  }

  fun removeBaseVersion(name: String) {
    changeProvider.changes.remove(name.toFilePath)
  }

  fun refreshCLM() {
    dirtyScopeManager.markEverythingDirty()
    clm.waitUntilRefreshed()
    PlatformTestUtil.dispatchAllEventsInIdeEventQueue() // ensure `fileStatusesChanged` events are fired
  }


  val String.toFilePath: FilePath get() = VcsUtil.getFilePath(testRoot, this)
  fun Array<out String>.toFilePaths(): List<FilePath> = this.asList().toFilePaths()
  private fun List<String>.toFilePaths() = this.map { it.toFilePath }
  val VirtualFile.change: Change? get() = clm.getChange(this)
  val VirtualFile.document: Document get() = FileDocumentManager.getInstance().getDocument(this)!!

  fun VirtualFile.assertAffectedChangeLists(vararg expectedNames: String) {
    assertThat(clm.getChangeLists(this).map { it.name }).containsExactlyInAnyOrder(*expectedNames)
  }

  fun FilePath.assertAffectedChangeLists(vararg expectedNames: String) {
    val change = clm.getChange(this)!!
    assertThat(clm.getChangeLists(change).map { it.name }).containsExactlyInAnyOrder(*expectedNames)
  }


  fun String.asListNameToList(): LocalChangeList = clm.changeLists.find { it.name == this }!!
  fun String.asListIdToList(): LocalChangeList = clm.changeLists.find { it.id == this }!!
  fun String.asListNameToId(): String = asListNameToList().id
  fun String.asListIdToName(): String = asListIdToList().name
  fun Iterable<String>.asListNamesToIds(): List<String> = this.map { it.asListNameToId() }
  fun Iterable<String>.asListIdsToNames(): List<String> = this.map { it.asListIdToName() }
  private fun changeListsNames() = clm.changeLists.map { it.name }


  fun runBatchFileChangeOperation(task: () -> Unit) {
    project.messageBus.syncPublisher(VcsFreezingProcess.Listener.TOPIC).onFreeze()
    try {
      task()
    }
    finally {
      project.messageBus.syncPublisher(VcsFreezingProcess.Listener.TOPIC).onUnfreeze()
    }
  }

  fun createChangelist(listName: String) {
    assertThat(changeListsNames()).doesNotContain(listName)
    clm.addChangeList(listName, null)
  }

  fun removeChangeList(listName: String) {
    assertThat(changeListsNames()).contains(listName)
    clm.removeChangeList(listName)
  }

  fun setDefaultChangeList(listName: String) {
    assertThat(changeListsNames()).contains(listName)
    clm.setDefaultChangeList(listName)
  }

  fun VirtualFile.moveChanges(fromListName: String, toListName: String) {
    assertThat(changeListsNames()).contains(fromListName)
    assertThat(changeListsNames()).contains(toListName)
    val listChange = fromListName.asListNameToList().changes.find { it == this.change!! }!!
    clm.moveChangesTo(toListName.asListNameToList(), listChange)
  }

  fun VirtualFile.moveAllChangesTo(toListName: String) {
    assertThat(changeListsNames()).contains(toListName)
    clm.moveChangesTo(toListName.asListNameToList(), this.change!!)
  }


  inner class MyMockChangeProvider : ChangeProvider {
    private val semaphore = Semaphore(1)
    private val markerSemaphore = Semaphore(0)

    val changes: MutableMap<FilePath, ContentRevision?> = mutableMapOf()
    val files: MutableSet<VirtualFile> = mutableSetOf()

    override fun getChanges(
      dirtyScope: VcsDirtyScope,
      builder: ChangelistBuilder,
      progress: ProgressIndicator,
      addGate: ChangeListManagerGate,
    ) {
      markerSemaphore.release()
      semaphore.acquireOrThrow()
      try {
        val changesToProcess = changes.map { (filePath, beforeRevision) ->
          val afterContent: ContentRevision? =
            if (files.find { VcsUtil.getFilePath(it) == filePath } == null)
              null
            else CurrentContentRevision(filePath)
          Change(beforeRevision, afterContent)
        }

        changesToProcess.forEach { change -> builder.processChange(change, MockAbstractVcs.getKey()) }

        for (file in files) {
          val path = VcsUtil.getFilePath(file)
          if (changesToProcess.none { ChangesUtil.matches(it, path) }) {
            builder.processUnversionedFile(path)
          }
        }
      }
      finally {
        semaphore.release()
        markerSemaphore.acquireOrThrow()
      }
    }

    override fun isModifiedDocumentTrackingRequired(): Boolean {
      return false
    }

    override fun doCleanup(files: List<VirtualFile>) {
    }

    fun awaitAndBlockRefresh(): AccessToken {
      semaphore.acquireOrThrow()

      dirtyScopeManager.markEverythingDirty()

      markerSemaphore.acquireOrThrow()
      markerSemaphore.release()

      return object : AccessToken() {
        override fun finish() {
          semaphore.release()
        }
      }
    }

    private fun Semaphore.acquireOrThrow() {
      val success = this.tryAcquire(10000, TimeUnit.MILLISECONDS)
      if (!success) throw IllegalStateException()
    }
  }

  inner class MyMockVcs(project: Project) : MockAbstractVcs(project) {
    override fun arePartialChangelistsSupported(): Boolean = arePartialChangelistsSupported
  }
}
