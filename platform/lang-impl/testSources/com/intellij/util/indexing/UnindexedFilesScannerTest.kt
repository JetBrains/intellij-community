// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.google.common.util.concurrent.SettableFuture
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadWriteActionSupport
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runInEdt
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.components.service
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher
import com.intellij.openapi.fileTypes.FileType
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesProvider
import com.intellij.openapi.wm.ex.ProjectFrameCapabilitiesService
import com.intellij.openapi.wm.ex.ProjectFrameCapability
import com.intellij.openapi.wm.ex.ProjectFrameUiPolicy
import com.intellij.openapi.wm.ex.isIndexingActivitiesSuppressedSync
import com.intellij.psi.stubs.StubIndexKey
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerExtension
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ExceptionUtil
import com.intellij.util.application
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.indexing.dependencies.FileIndexingStamp
import com.intellij.util.indexing.dependencies.ProjectIndexingDependenciesService
import com.intellij.util.indexing.diagnostic.ProjectScanningHistory
import com.intellij.util.indexing.diagnostic.ScanningType
import com.intellij.util.indexing.diagnostic.dto.JsonScanningStatistics
import com.intellij.util.indexing.events.FileIndexingRequest
import com.intellij.util.indexing.mocks.ConfigurableFileIndexerBase
import com.intellij.util.indexing.mocks.ConfigurableFiletypeSpecificFileIndexer
import com.intellij.util.indexing.mocks.ConfigurableNoFiletypeFileIndexer
import com.intellij.util.indexing.mocks.ConfigurableTextFileIndexer
import com.intellij.util.indexing.mocks.FakeFileType
import com.intellij.util.indexing.roots.IndexableFilesIterator
import com.intellij.util.indexing.roots.kind.IndexableSetOrigin
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.LockSupport
import java.util.function.BiPredicate

@TestApplication
class UnindexedFilesScannerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    @AfterAll
    @JvmStatic
    fun resetRegisteredIndexes() {
      runInEdtAndWait {
        val tumbler = FileBasedIndexTumbler("UnindexedFilesScannerTest")
        tumbler.turnOff()
        tumbler.turnOn()
      }
    }
  }

  @TempDir
  lateinit var tempDir: Path

  private lateinit var project: Project
  private lateinit var testRootDisposable: CheckedDisposable

  @BeforeEach
  fun setup() {
    project = projectFixture.get()
    IndexingTestUtil.waitUntilIndexesAreReady(project, Duration.ofSeconds(30))
    testRootDisposable = Disposer.newCheckedDisposable("ScanningAndIndexingTest")
  }

  @AfterEach
  fun tearDown() {
    if (!::testRootDisposable.isInitialized) return
    runInEdtAndWait {
      Disposer.dispose(testRootDisposable)
    }
  }


  private fun getTestDataPath() = Paths.get(PlatformTestUtil.getCommunityPath(), "platform/lang-impl/testData/indexing")

  @Test
  fun `test scanning scheduled immediately when writeAccessAllowed=true`() {
    runInEdtAndWait {
      assertThat(application.isWriteIntentLockAcquired).isTrue
      application.runWriteAction {
        // WA is to avoid race: UnindexedFilesScannerExecutorImpl needs WA to change running
        assertThat(UnindexedFilesScannerExecutorImpl.getInstance(project).isRunning.value).isFalse
        UnindexedFilesScanner(project).queue()
        assertThat(UnindexedFilesScannerExecutorImpl.getInstance(project).isRunning.value).isTrue
      }
    }
  }

  fun createSuspendedScanningTask(startTrigger: Future<*>): UnindexedFilesScanner {
    return UnindexedFilesScanner(project, false, true, startTrigger, null, null, false, CompletableDeferred(ScanningIterators("test")))
  }

  @Test
  fun `test dumb mode does not start during RA`() {
    ThreadingAssertions.assertNoReadAccess()
    ThreadingAssertions.assertBackgroundThread()

    runBlocking(Dispatchers.IO) {
      readAction {
        val startTrigger = SettableFuture.create<Unit>()
        try {
          assertThat(application.service<ReadWriteActionSupport>().smartModeConstraint(project).isSatisfied()).isTrue()
          createSuspendedScanningTask(startTrigger).queue()
          repeat(100) {
            LockSupport.parkNanos(100)
            assertThat(application.service<ReadWriteActionSupport>().smartModeConstraint(project).isSatisfied()).isTrue()
          }
        }
        finally {
          startTrigger.set(Unit)
        }
      }
    }
  }

  @Test
  fun `test scanning scheduled asynchronously when writeAccessAllowed=false`() {
    runBlocking {
      assertThat(application.isWriteIntentLockAcquired).isFalse

      val scannerQueuedLatch = CountDownLatch(1)
      val writeActionStartedLatch = CountDownLatch(1)
      runInEdt {
        runWriteAction {
          writeActionStartedLatch.countDown()
          scannerQueuedLatch.await()
        }
      }

      try {
        writeActionStartedLatch.await()
        assertThat(UnindexedFilesScannerExecutorImpl.getInstance(project).isRunning.value).isFalse
        UnindexedFilesScanner(project).queue()
        assertThat(UnindexedFilesScannerExecutorImpl.getInstance(project).isRunning.value).isFalse
      }
      finally {
        scannerQueuedLatch.countDown()
      }
    }
  }

  @Test
  fun `test new files scheduled for indexing`() {
    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    val regularFiles = getRegularFiles(filesAndDirs)

    val (scanningStat, dirtyFiles) = scanFiles(filesAndDirs)

    assertThat(dirtyFiles).containsExactlyInAnyOrder(*regularFiles.toTypedArray())
    assertEquals(regularFiles.size, scanningStat.numberOfFilesForIndexing)
  }


  @Test
  fun `test scanner does not schedule indexed files for indexing again`() {
    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()

    scanAndIndexFiles(filesAndDirs)

    val (scanningStat, dirtyFiles) = scanFiles(filesAndDirs)

    assertThat(dirtyFiles).isEmpty()
    assertEquals(0, scanningStat.numberOfFilesForIndexing)
  }

  @Test
  fun `test forced reindexing bypasses indexing flag fast path`() {
    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    scanAndIndexFiles(filesAndDirs)

    assertThat(scanFiles(filesAndDirs).second)
      .withFailMessage("Indexed files should normally be skipped by scanning")
      .isEmpty()

    val (_, dirtyFiles) = scanFiles(filesAndDirs, BiPredicate { file, _ -> !file.file.isDirectory })

    assertThat(dirtyFiles)
      .withFailMessage("Forced reindexing must be checked before the IndexingFlag fast path")
      .containsExactlyInAnyOrder(*getRegularFiles(filesAndDirs).toTypedArray())
  }

  @Test
  fun `test scanner does not schedule indexed files for indexing again (change contentIndexer_accept return value)`() {
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = true)
    registerIndexers(indexer)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()

    // Index files
    scanAndIndexFiles(filesAndDirs)
    assertThat(indexer.getAndResetIndexedFiles()).isNotEmpty()

    // Unindex files. Note that we don't need to increase indexer version. "Accepts" behavior may change, for example, after
    // user changed the project model (e.g., file is no longe in sources dir)
    indexer.additionalInputFilter = { false }
    scanAndIndexFiles(filesAndDirs)
    assertThat(indexer.getAndResetIndexedFiles())
      .withFailMessage("Indexer should not be invoked to remove previously indexed values")
      .isEmpty()

    // Scan again after "unindexing"
    val (scanningStat, dirtyFiles) = scanFiles(filesAndDirs)
    assertThat(dirtyFiles)
      .withFailMessage("Nothing changed since last indexing. Should detect no files for indexing")
      .isEmpty()
    assertEquals(0, scanningStat.numberOfFilesForIndexing)
  }

  @Test
  fun `test contentless indexes applied only while scanning`() {
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = false)
    registerIndexers(indexer)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()

    scanFiles(filesAndDirs)
    assertThat(indexer.getAndResetIndexedFiles())
      .withFailMessage("Contentless indexes are applied during scanning")
      .isNotEmpty()

    indexFiles()
    captureIndexingResults(indexer).assertNoIndexerIndexedFiles("Contentless indexes are applied during scanning. Avoid double indexing.")
  }

  @Test
  fun `test up-to-date indexes not refreshed (contentless)`() {
    val contentIndexer = ConfigurableTextFileIndexer(dependsOnContent = true)
    val contentlessIndexer = ConfigurableTextFileIndexer(dependsOnContent = false)
    val indexers = listOf(contentIndexer, contentlessIndexer)
    registerIndexers(indexers)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers)
      .assertAllIndexersIndexedFiles()

    // Invalidate content index only
    contentIndexer.additionalInputFilter = { false }
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers)
      .assertNoIndexerIndexedFiles("Indexer should not be invoked to remove previously indexed values")

    // all the text files now dirty because of content indexer. We should refresh only dirty index in this case.
    contentIndexer.additionalInputFilter = { true }
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers)
      .assertOnlySpecificIndexesIndexedFiles("Should refresh only dirty index", contentIndexer)
  }

  @Test
  fun `test scanner does not schedule indexed files for indexing again (change contentlessIndexer_accept return value)`() {
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = false)
    registerIndexers(indexer)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()

    // Index files
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexer).assertAllIndexersIndexedFiles()

    // Unindex files. Note that we don't need to increase indexer version. "Accepts" behavior may change, for example, after
    // user changed the project model (e.g., file is no longe in sources dir)
    indexer.additionalInputFilter = { false }
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexer).assertNoIndexerIndexedFiles("Indexer should not be invoked to remove previously indexed values")

    // Scan again after "unindexing"
    val (scanningStat, _) = scanFiles(filesAndDirs)
    captureIndexingResults(indexer).assertNoIndexerIndexedFiles("Nothing changed since last indexing. Should detect no files for indexing")
    assertEquals(0, scanningStat.numberOfFilesForIndexing)
  }

  @Test
  fun `test indexes for filetype do not delete data by indexes with no filetype`() {
    // setup is the following: we have files with unique filetype (recognized by unique file extension) and exactly one content indexer
    // associated with the filetype, and at least one contentless indexer not associated with any filetype.
    val filetype = FakeFileType()
    registerFiletype(filetype)

    val indexers = listOf(
      ConfigurableFiletypeSpecificFileIndexer(filetype),
      ConfigurableNoFiletypeFileIndexer(dependsOnContent = true)
    )
    registerIndexers(indexers)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing(filetype)

    // We check that file with unique extension is indexed by contentless indexer (during scanning), and then by content indexer
    // (during indexing), and while indexing content, data by contentless indexer is not accidentally erased. This is the first run:
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers).assertAllIndexersIndexedFiles()

    // this is the second run. If data was removed, contentless indexer will be applied during scanning and this will fail the test
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers).assertNoIndexerIndexedFiles()
  }

  @Test
  fun `test indexes for filetype do not delete data by indexes with no filetype (2)`() {
    // setup is the following: we have files with unique filetype (recognized by unique file extension) and no indexers associated with
    // the filetype. Additionally, there is at least one content and at least one contentless indexer willing to index these files.
    val filetype = FakeFileType()
    registerFiletype(filetype)

    val indexers = listOf(
      ConfigurableNoFiletypeFileIndexer(dependsOnContent = true),
      ConfigurableNoFiletypeFileIndexer(dependsOnContent = false)
    )
    registerIndexers(indexers)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing(filetype)

    // We check that file with unique extension is indexed by contentless indexer (during scanning), and then by content indexer
    // (during indexing), and while indexing content, data by contentless indexer is not accidentally erased. This is the first run:
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers).assertAllIndexersIndexedFiles()

    // this is the second run. If data was removed, contentless indexer will be applied during scanning and this will fail the test
    scanAndIndexFiles(filesAndDirs)
    captureIndexingResults(indexers).assertNoIndexerIndexedFiles()
  }

  @Test
  fun `test scanning increases mod count of DumbService even if dumb mode was not triggered`() {
    val dir = Files.createTempDirectory(tempDir, "")
    val oneDirIterator = SingleRootIndexableFilesIterator(dir.toUri().toString())

    val dumbService = DumbService.getInstance(project)
    val dumbModCountBeforeScanning = dumbService.modificationTracker.modificationCount

    val (scanningStat, dirtyFiles) = scanFiles(oneDirIterator)
    assertThat(dirtyFiles).isEmpty()
    assertEquals(0, scanningStat.numberOfFilesForIndexing)
    IndexingTestUtil.waitUntilIndexesAreReady(project,
                                              Duration.ofSeconds(30)) // wait until flows in UnindexedFilesScannerExecutorImpl are updated

    val dumbModCountAfterScanning = dumbService.modificationTracker.modificationCount
    assertTrue(
      dumbModCountAfterScanning >= dumbModCountBeforeScanning + 1,
      "Scanning should increase dumbService.modCount: before(=$dumbModCountBeforeScanning), after(=$dumbModCountAfterScanning)",
    )
  }

  @Test
  fun `test index with a failing input filter does not break scanning of the other indexes`() {
    // An InputFilter is a plugin's code, and it may throw anything -- including an Error: e.g. a plugin compiled against classes
    // that are not available anymore throws NoClassDefFoundError for every single file.
    // Such an index must be skipped, but the scanning must go on -- otherwise the whole project stays unindexed.
    val brokenIndexer = ConfigurableNoFiletypeFileIndexer(dependsOnContent = true)
    val healthyIndexer = ConfigurableNoFiletypeFileIndexer(dependsOnContent = true)
    registerIndexers(brokenIndexer, healthyIndexer)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()

    val (scanningStat, dirtyFiles) = LoggedErrorProcessor.executeWith(tolerateErrorsCausedBy(NoClassDefFoundError::class.java)).use {
      brokenIndexer.getAndResetIndexedFiles()
      healthyIndexer.getAndResetIndexedFiles()

      brokenIndexer.additionalInputFilter = { throw NoClassDefFoundError("com/example/ClassGoneAfterIdeUpdate") }
      try {
        scanFiles(filesAndDirs).also { indexFiles() }
      }
      finally {
        brokenIndexer.additionalInputFilter = { true }
      }
    }

    assertThat(scanningStat.numberOfScannedFiles)
      .withFailMessage("Scanning must not be abandoned because one index's input filter fails: %s", scanningStat)
      .isGreaterThan(0)

    assertThat(dirtyFiles)
      .withFailMessage("Files must still be scheduled for indexing: %s", scanningStat)
      .isNotEmpty

    val results = captureIndexingResults(brokenIndexer, healthyIndexer)
    results.assertIndexerIndexedFiles("A broken index must not prevent the other indexes from indexing the files", healthyIndexer)
    results.assertIndexerIndexedNoFiles("An index whose input filter fails must not index anything", brokenIndexer)
  }

  @Test
  fun `test scanner evaluates the file again when a write action cancels the evaluation`() {
    val indexer = ConfigurableNoFiletypeFileIndexer(dependsOnContent = true)
    registerIndexers(indexer)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    val targetFile = getRegularFiles(filesAndDirs).first()

    val filterCallsForTarget = AtomicInteger()
    val writeActionDone = AtomicBoolean()
    indexer.additionalInputFilter = { file ->
      if (file == targetFile && filterCallsForTarget.incrementAndGet() == 1) {
        application.invokeLater({ runWriteAction { writeActionDone.set(true) } }, ModalityState.any())
        waitUntilPendingWriteActionCancelsReadAction()
      }
      true
    }

    val (_, dirtyFiles) = scanFiles(filesAndDirs)

    assertThat(writeActionDone.get())
      .withFailMessage("The write action must run while the scanner evaluates the file")
      .isTrue
    assertThat(filterCallsForTarget.get())
      .withFailMessage("The scanner must evaluate the file again after the cancellation")
      .isGreaterThanOrEqualTo(2)
    assertThat(dirtyFiles)
      .withFailMessage("The file must be scheduled for indexing after the second evaluation")
      .contains(targetFile)
  }

  @Test
  fun `test scanner indexes the file when a write action cancels the evaluation after an up-to-date check invalidated an index`() {
    // Two content indexes make the up-to-date check call the status processor twice for the file.
    val indexers = listOf(ConfigurableNoFiletypeFileIndexer(dependsOnContent = true), ConfigurableNoFiletypeFileIndexer(dependsOnContent = true))
    registerIndexers(indexers)

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    scanAndIndexFiles(filesAndDirs)
    // The scan of the indexed files sets the IndexingFlag
    scanFiles(filesAndDirs)
    val targetFile = getRegularFiles(filesAndDirs).first()
    val stamp = project.service<ProjectIndexingDependenciesService>().getReadOnlyTokenForTest().getFileIndexingStamp(targetFile)
    assertThat(IndexingFlag.isFileIndexed(targetFile, stamp))
      .withFailMessage("The setup must mark the file as indexed, so that the scanner takes the up-to-date path")
      .isTrue

    // The processor acts as a rejected shared index chunk: the first call marks the index outdated and returns false.
    // A later call finds no chunk and returns true, so only the outdated stamp keeps the invalidation.
    // The second call queues a write action and waits until it is pending, so the cancellation comes after the invalidation.
    val processorCallsForTarget = AtomicInteger()
    val writeActionDone = AtomicBoolean()
    registerFileIndexingStatusProcessor(object : FileBasedIndexInfrastructureExtension.FileIndexingStatusProcessor {
      override fun shouldProcessUpToDateFiles(): Boolean = true

      override fun processUpToDateFile(file: IndexedFile, inputId: Int, indexId: ID<*, *>): Boolean {
        if (file.file != targetFile) return true
        when (processorCallsForTarget.incrementAndGet()) {
          1 -> {
            (FileBasedIndex.getInstance() as FileBasedIndexImpl).dropNontrivialIndexedStates(inputId, indexId)
            return false
          }
          2 -> {
            application.invokeLater({ runWriteAction { writeActionDone.set(true) } }, ModalityState.any())
            waitForPendingWriteAction()
          }
        }
        return true
      }

      override fun tryIndexFileWithoutContent(file: IndexedFile, inputId: Int, indexId: ID<*, *>): Boolean = false

      override fun hasIndexForFile(file: VirtualFile, inputId: Int, extension: FileBasedIndexExtension<*, *>): Boolean = false
    })

    val inputFilterCallsForTarget = AtomicInteger()
    indexers.forEach { indexer ->
      indexer.additionalInputFilter = { file ->
        if (file == targetFile && processorCallsForTarget.get() >= 2) {
          inputFilterCallsForTarget.incrementAndGet()
          ProgressManager.checkCanceled()
        }
        true
      }
    }

    // The trigger lets the file pass the fast check of the IndexingFlag once, so the scanner takes the up-to-date path.
    val triggerCallsForTarget = AtomicInteger()
    val forceReindexingTrigger = BiPredicate<IndexedFile, FileIndexingStamp> { file, _ ->
      file.file == targetFile && triggerCallsForTarget.getAndIncrement() == 0
    }

    // The scan on project open uses a read-write token. Only such a token lets the scanner read the IndexingFlag.
    val (_, dirtyFiles) = scanFiles(filesAndDirs, forceReindexingTrigger, onProjectOpen = true)

    assertThat(writeActionDone.get())
      .withFailMessage("The write action must run while the scanner evaluates the file")
      .isTrue
    assertThat(processorCallsForTarget.get())
      .withFailMessage("The up-to-date check must call the processor a second time, after the invalidation")
      .isGreaterThanOrEqualTo(2)
    assertThat(inputFilterCallsForTarget.get())
      .withFailMessage("The input filter must run again after cancellation")
      .isGreaterThanOrEqualTo(2)
    assertThat(dirtyFiles)
      .withFailMessage("The invalidated index must make the scanner schedule the file for indexing")
      .contains(targetFile)
  }

  private fun registerFileIndexingStatusProcessor(processor: FileBasedIndexInfrastructureExtension.FileIndexingStatusProcessor) {
    val extension = object : FileBasedIndexInfrastructureExtension {
      override fun createFileIndexingStatusProcessor(project: Project): FileBasedIndexInfrastructureExtension.FileIndexingStatusProcessor =
        processor

      override fun <K : Any?, V : Any?> combineIndex(
        indexExtension: FileBasedIndexExtension<K, V>,
        baseIndex: UpdatableIndex<K, V, FileContent, *>,
      ): UpdatableIndex<K, V, FileContent, *> = baseIndex

      override fun onFileBasedIndexVersionChanged(indexId: ID<*, *>) {}
      override fun onStubIndexVersionChanged(indexId: StubIndexKey<*, *>) {}
      override fun initialize(indexLayoutId: String?): FileBasedIndexInfrastructureExtension.InitializationResult =
        FileBasedIndexInfrastructureExtension.InitializationResult.SUCCESSFULLY

      override fun attachData(project: Project) {}
      override fun resetPersistentState() {}
      override fun resetPersistentState(indexId: ID<*, *>) {}
      override fun shutdown() {}
      override fun getVersion(): Int = 0
    }
    runInEdtAndWait {
      application.registerExtension(FileBasedIndexInfrastructureExtension.EP_NAME, extension, testRootDisposable)
    }
  }

  /** Waits until the queued write action is pending, then gives it 1 s to cancel the read action of the scanner. */
  private fun waitForPendingWriteAction() {
    val pendingDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (!ApplicationManagerEx.getApplicationEx().isWriteActionPending) {
      ProgressManager.checkCanceled()
      if (System.nanoTime() > pendingDeadline) {
        throw AssertionError("The write action did not become pending")
      }
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
    }
    val cancellationDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1)
    while (System.nanoTime() < cancellationDeadline) {
      ProgressManager.checkCanceled()
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
    }
  }

  private fun waitUntilPendingWriteActionCancelsReadAction() {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
    while (System.nanoTime() < deadline) {
      ProgressManager.checkCanceled()
      LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
    }
    throw AssertionError("A pending write action did not cancel the read action of the scanner")
  }

  @Test
  fun `test rebuild request resets index status when indexing activities are suppressed`() {
    // IJPL-257943: the welcome screen project suppresses scanning and stays in smart mode.
    // A rebuild request is application-wide, so the suppressed scan must still reset the index status.
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = true)
    registerIndexers(indexer)
    suppressIndexingActivities()

    FileBasedIndex.getInstance().requestRebuild(indexer.name)
    IndexingTestUtil.waitUntilIndexesAreReady(project, Duration.ofSeconds(30))

    assertEquals(RebuildStatus.OK, RebuildStatus.getStatus(indexer.name))
  }

  @Test
  fun `test index is readable after rebuild request when indexing activities are suppressed`() {
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = true)
    registerIndexers(indexer)
    suppressIndexingActivities()

    FileBasedIndex.getInstance().requestRebuild(indexer.name)
    IndexingTestUtil.waitUntilIndexesAreReady(project, Duration.ofSeconds(30))

    assertThat(DumbService.isDumb(project)).isFalse
    val keys = runReadActionBlocking { FileBasedIndex.getInstance().getAllKeys(indexer.name, project) }
    assertThat(keys)
      .withFailMessage("A suppressed project opens with empty indexes, so an index read must return an empty result")
      .isEmpty()
  }

  @Test
  fun `test partial scan does not reset index status when indexing activities are suppressed`() {
    // only a full scan may reset the status, because a cleared index must be filled by a full scan
    val indexer = ConfigurableTextFileIndexer(dependsOnContent = true)
    registerIndexers(indexer)
    suppressIndexingActivities()

    val filesAndDirs = setupSimpleRepresentativeFolderForIndexing()
    val rejectFullScans = Disposer.newDisposable(testRootDisposable, "reject full scans")
    UnindexedFilesScannerExecutorImpl.getInstance(project).setTaskFilterInTest(rejectFullScans) { it.isFullIndexUpdate() != true }
    try {
      FileBasedIndex.getInstance().requestRebuild(indexer.name)
      assertEquals(RebuildStatus.REQUIRES_REBUILD, RebuildStatus.getStatus(indexer.name))

      scanFiles(filesAndDirs as IndexableFilesIterator)
      assertEquals(RebuildStatus.REQUIRES_REBUILD, RebuildStatus.getStatus(indexer.name))
    }
    finally {
      Disposer.dispose(rejectFullScans)
    }

    UnindexedFilesScanner(project, "full scan after the partial one").queue().get()
    assertEquals(RebuildStatus.OK, RebuildStatus.getStatus(indexer.name))
  }

  private fun suppressIndexingActivities() {
    val provider = object : ProjectFrameCapabilitiesProvider {
      override fun getCapabilities(project: Project): Set<ProjectFrameCapability> =
        setOf(ProjectFrameCapability.SUPPRESS_INDEXING_ACTIVITIES)

      override fun getUiPolicy(project: Project, capabilities: Set<ProjectFrameCapability>): ProjectFrameUiPolicy? = null
    }
    ExtensionTestUtil.maskExtensions(ProjectFrameCapabilitiesService.EP_NAME, listOf(provider), testRootDisposable)
    assertThat(isIndexingActivitiesSuppressedSync(project)).isTrue
  }

  /**
   * Intercepts the LOG.error reports caused by [throwableClass], so that the expected failures don't fail the test.
   * The reported throwable may be a wrapper (e.g. a PluginException blaming the plugin the index belongs to), hence the check
   * by the causes, and not by the type of the reported throwable itself.
   */
  private fun tolerateErrorsCausedBy(throwableClass: Class<out Throwable>): LoggedErrorProcessor = object : LoggedErrorProcessor() {
    override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
      return if (t != null && ExceptionUtil.causedBy(t, throwableClass)) Action.NONE else Action.ALL
    }
  }

  private fun registerFiletype(filetype: FakeFileType) {
    runInEdtAndWait {
      (FileTypeManager.getInstance() as FileTypeManagerImpl).registerFileType(
        filetype, listOf(ExtensionFileNameMatcher(filetype.defaultExtension)),
        testRootDisposable, PluginManagerCore.getPlugin(PluginManagerCore.CORE_ID)!!
      )
    }
  }

  private fun captureIndexingResults(indexers: Collection<ConfigurableFileIndexerBase>) = captureIndexingResults(*indexers.toTypedArray())
  private fun captureIndexingResults(vararg indexers: ConfigurableFileIndexerBase): IndexingResults {
    val map = mutableMapOf<ConfigurableFileIndexerBase, List<VirtualFile>>()
    for (indexer in indexers) {
      map[indexer] = indexer.getAndResetIndexedFiles()
    }
    return IndexingResults(map)
  }

  private class IndexingResults(private val dirtyFiles: Map<ConfigurableFileIndexerBase, List<VirtualFile>>) {
    fun assertAllIndexersIndexedFiles(message: String = "") {
      for (indexer in dirtyFiles.keys) {
        assertIndexerIndexedFiles(message, indexer)
      }
    }

    fun assertNoIndexerIndexedFiles(message: String = "") {
      for (indexer in dirtyFiles.keys) {
        assertIndexerIndexedNoFiles(message, indexer)
      }
    }

    fun assertOnlySpecificIndexesIndexedFiles(message: String = "", vararg activeIndexers: ConfigurableFileIndexerBase) {
      for (indexer in dirtyFiles.keys) {
        if (activeIndexers.contains(indexer)) {
          assertIndexerIndexedFiles(message, indexer)
        }
        else {
          assertIndexerIndexedNoFiles(message, indexer)
        }
      }
    }

    fun assertIndexerIndexedFiles(message: String = "", indexer: ConfigurableFileIndexerBase) {
      assertThat(dirtyFiles[indexer]!!)
        .withFailMessage("$message%nIndexed did not index anything: ${indexer}")
        .isNotEmpty
    }

    fun assertIndexerIndexedNoFiles(message: String = "", indexer: ConfigurableFileIndexerBase) {
      assertThat(dirtyFiles[indexer]!!)
        .withFailMessage("$message%nIndexed indexed some files: ${indexer}")
        .isEmpty()
    }

  }

  private fun registerIndexers(indexers: Collection<FileBasedIndexExtension<*, *>>) = registerIndexers(*indexers.toTypedArray())
  private fun registerIndexers(vararg indexers: FileBasedIndexExtension<*, *>) {
    runInEdtAndWait {
      val tumbler = FileBasedIndexTumbler("UnindexedFilesScannerTest")
      tumbler.turnOff()
      indexers.forEach { indexer ->
        application.registerExtension(FileBasedIndexExtension.EXTENSION_POINT_NAME, indexer, testRootDisposable)
      }
      tumbler.turnOn()
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project, Duration.ofSeconds(30))
  }

  private fun scanAndIndexFiles(filesAndDirs: SingleRootIndexableFilesIterator) {
    scanFiles(filesAndDirs)
    indexFiles()
  }

  private fun indexFiles() {
    val indexingTask = UnindexedFilesIndexer(project, "Test")
    val indicator = EmptyProgressIndicator()
    ProgressManager.getInstance().runProcess({ indexingTask.perform(indicator) }, indicator)
  }

  private fun getRegularFiles(filesAndDirs: SingleRootIndexableFilesIterator): List<VirtualFile> {
    val regularFiles = mutableListOf<VirtualFile>()
    filesAndDirs.iterateFiles(project, { if (!it.isDirectory) regularFiles.add(it) else true }) { true }
    return regularFiles
  }

  private fun scanFiles(
    filesAndDirs: SingleRootIndexableFilesIterator,
    forceReindexingTrigger: BiPredicate<IndexedFile, FileIndexingStamp>? = null,
    onProjectOpen: Boolean = false,
  ): Pair<JsonScanningStatistics, Collection<VirtualFile>> {
    val history = scanFiles(filesAndDirs as IndexableFilesIterator, forceReindexingTrigger, onProjectOpen)

    assertEquals(1, history.scanningStatistics.size)
    val scanningStat = history.scanningStatistics[0]
    val dirtyFiles = project.service<PerProjectIndexingQueue>().getQueuedFiles().requests.map(FileIndexingRequest::file)

    return Pair(scanningStat, dirtyFiles)
  }

  private fun scanFiles(
    filesAndDirs: IndexableFilesIterator,
    forceReindexingTrigger: BiPredicate<IndexedFile, FileIndexingStamp>? = null,
    onProjectOpen: Boolean = false,
  ): ProjectScanningHistory {
    return project.service<PerProjectIndexingQueue>().disableFlushingDuring {
      val parameters = CompletableDeferred(ScanningIterators("Test", listOf(filesAndDirs), null, ScanningType.PARTIAL))
      val scanningTask = UnindexedFilesScanner(project, onProjectOpen, false, null, scanningParameters = parameters,
                                               forceReindexingTrigger = forceReindexingTrigger)
      scanningTask.queue().get()
    }
  }

  /**
   * minimalistic representative project that contains at least one:
   *   * txt file in top-level directory
   *   * non-txt file in top-level directory
   *   * empty directory
   *   * non-empty directory
   *   * txt file in non-top-level directory
   *   * non-txt file in non-top-level directory
   *
   * and optionally two files: one in top-level and one in non-top-level directory with default extension of given [filetype]
   */
  private fun setupSimpleRepresentativeFolderForIndexing(filetype: FileType? = null): SingleRootIndexableFilesIterator {
    val dir = Files.createTempDirectory(tempDir, "")
    val testData = getTestDataPath().resolve("simpleRepresentativeFolder")
    FileUtil.copyDir(testData.toFile(), dir.toFile())
    Files.createDirectory(dir.resolve("empty"))
    Files.createDirectories(dir.resolve("dir/empty"))

    filetype?.defaultExtension?.let {
      Files.createFile(dir.resolve("file_top_level.$it"))
      Files.createFile(dir.resolve("dir/file2.$it"))
    }

    return SingleRootIndexableFilesIterator(dir.toUri().toString())
  }

  private class FakeOrigin : IndexableSetOrigin

  private class SingleRootIndexableFilesIterator(private val url: String) : IndexableFilesIterator {
    private val origin = FakeOrigin()
    override fun getDebugName(): String = url
    override fun getIndexingProgressText(): String = "Indexing $url"
    override fun getRootsScanningProgressText(): String = "Scanning $url"
    override fun getOrigin(): IndexableSetOrigin = origin
    override fun iterateFiles(project: Project, fileIterator: ContentIterator, fileFilter: VirtualFileFilter): Boolean {
      val vfile = VirtualFileManager.getInstance().refreshAndFindFileByUrl(url) ?: throw IllegalStateException(
        "vFile not found for URL $url")
      return VfsUtilCore.iterateChildrenRecursively(vfile, { true }, fileIterator)
    }

    override fun getRootUrls(project: Project): Set<String> = setOf(url)
  }
}