// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl.indexing

import com.intellij.ide.scratch.RootType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.impl.ExtensionComponentAdapter
import com.intellij.openapi.extensions.impl.ExtensionPointImpl
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.impl.VirtualFilePointerTracker
import com.intellij.project.stateStore
import com.intellij.psi.search.FileTypeIndex
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.ExtensionTestUtil.maskExtensions
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexEx
import com.intellij.util.indexing.IndexableSetContributor
import com.intellij.util.indexing.IndexingStamp
import com.intellij.util.indexing.roots.IndexableFilesDeduplicateFilter
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.fail
import java.nio.file.Files
import java.nio.file.Path

/**
 * Gives a new opened project for each test, with no [RootType], [IndexableSetContributor] and [AdditionalLibraryRootsProvider]
 * extension. The extensions come back after the test.
 *
 * The fixture checks that the test leaks no virtual file pointer after the project closes.
 * The members call the EDT themselves where the product needs it, so a test can call them from any thread.
 */
@TestOnly
fun indexableFilesFixture(): TestFixture<IndexableFilesFixture> = testFixture {
  // Sibling fixtures tear down in parallel. The dependencies give the order of the JUnit 4 rules:
  // the project closes, then the pointer check runs, then the masks go, then the directory goes.
  val tempDirFixture = tempPathFixture()
  val disposableFixture = restoreOnDisposeFixture().dependsOn(tempDirFixture)
  val pointerTrackerFixture = virtualFilePointerTrackerFixture().dependsOn(disposableFixture)
  val project = projectFixture(openAfterCreation = true).dependsOn(pointerTrackerFixture).init()
  val tempDir = tempDirFixture.init()
  val disposable = disposableFixture.init()
  pointerTrackerFixture.init().start()
  edtWriteAction {
    // we cannot use ExtensionTestUtil.maskExtensions as it's a single-use operation and some tests need to use it
    temporarilyCleanupExtension(RootType.ROOT_EP, disposable)
    temporarilyCleanupExtension(IndexableSetContributor.EP_NAME, disposable)
    temporarilyCleanupExtension(AdditionalLibraryRootsProvider.EP_NAME, disposable)
  }
  IndexingTestUtil.suspendUntilIndexesAreReady(project)
  initialized(IndexableFilesFixture(project, tempDir, disposable)) {}
}

@TestOnly
class IndexableFilesFixture internal constructor(
  val project: Project,
  private val tempDir: Path,
  /** Is disposed after the project closes. */
  val disposable: Disposable,
) {
  /** Creates a directory in a temporary directory outside the project. */
  fun newVirtualDirectory(relativePath: String): VirtualFile {
    val dir = Files.createDirectories(tempDir.resolve(relativePath))
    return checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)) { "Cannot find $dir" }
  }

  /** Creates a Java module with the module directory [moduleName] in the project directory. */
  fun createJavaModule(moduleName: String, content: ModuleContentBuilder.() -> Unit): Module {
    val projectDir = Files.createDirectories(project.stateStore.projectBasePath.resolve(moduleName))
    val moduleRoot = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectDir)) { "Cannot find $projectDir" }
    return createJavaModule(project, moduleRoot, moduleName, content)
  }

  fun assertIndexableFiles(vararg expectedFiles: VirtualFile) {
    assertIndexableFiles(expectedNumberOfSkippedFiles = 0, expectedFiles = expectedFiles)
  }

  fun assertIndexableFiles(expectedNumberOfSkippedFiles: Int, vararg expectedFiles: VirtualFile) {
    val actualIndexed = hashSetOf<VirtualFile>()
    val collector = { fileOrDir: VirtualFile ->
      if (!actualIndexed.add(fileOrDir)) {
        fail<Unit>("$fileOrDir is scheduled for indexing twice")
      }
      true
    }
    runReadActionBlocking { iterateIndexableFiles(collector, project, expectedNumberOfSkippedFiles) }
    val actualFiles = actualIndexed.filter { !it.isDirectory || it.`is`(VFileProperty.SYMLINK) }
    if (expectedFiles.isEmpty()) {
      assertThat(actualFiles).overridingErrorMessage { actualFiles.joinToString { it.url + "\n" } }.isEmpty()
    }
    else {
      assertThat(actualFiles).containsExactlyInAnyOrderElementsOf(expectedFiles.toList())
    }

    for (expectedFile in expectedFiles) {
      val scope = GlobalSearchScope.fileScope(project, expectedFile)
      assertThat(runReadActionBlocking { FilenameIndex.getVirtualFilesByName(expectedFile.name, scope) }).contains(expectedFile)
    }
  }

  fun assertHasNoIndexes(vararg expectedFiles: VirtualFile) {
    for (expectedFile in expectedFiles) {
      expectedFile as VirtualFileWithId
      assertNull(runReadActionBlocking { FileTypeIndex.getIndexedFileType(expectedFile, project) })
      assertThat(IndexingStamp.getNontrivialFileIndexedStates(expectedFile.id)).isEmpty()
    }
  }

  @Suppress("UNUSED_PARAMETER")
  private fun iterateIndexableFiles(processor: (VirtualFile) -> Boolean, project: Project, expectedNumberOfSkippedFiles: Int) {
    val fileBasedIndexEx = FileBasedIndex.getInstance() as FileBasedIndexEx
    val providers = fileBasedIndexEx.getIndexableFilesProviders(project)
    val indexableFilesDeduplicateFilter = IndexableFilesDeduplicateFilter.create()
    for (provider in providers) {
      provider.iterateFiles(project, processor, indexableFilesDeduplicateFilter)
    }
  }

  fun maskIndexableSetContributors(vararg indexableSetContributor: IndexableSetContributor) {
    runWriteActionAndWait {
      maskExtensions(IndexableSetContributor.EP_NAME, indexableSetContributor.toList(), disposable)
      fireRootsChanged()
    }
  }

  fun maskAdditionalLibraryRootsProviders(vararg additionalLibraryRootsProvider: AdditionalLibraryRootsProvider) {
    runWriteActionAndWait {
      maskExtensions(AdditionalLibraryRootsProvider.EP_NAME, additionalLibraryRootsProvider.toList(), disposable)
      fireRootsChanged()
    }
  }

  /** Needs a write action. */
  fun fireRootsChanged() {
    ProjectRootManagerEx.getInstanceEx(project).makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.TOTAL_RESCAN)
  }
}

val ContentSpec.file: VirtualFile get() = resolveVirtualFile()

infix operator fun VirtualFile.div(relativePath: String): VirtualFile {
  val child = findChild(relativePath)
  checkNotNull(child) { "Cannot resolve $relativePath against ${this.presentableUrl}" }
  child.refresh(false, true)
  return child
}

private fun <T : Any> temporarilyCleanupExtension(point: ExtensionPointName<T>, disposable: Disposable) {
  val extensionPoint = point.point as ExtensionPointImpl<*>
  val adapters = ArrayList<ExtensionComponentAdapter>()
  extensionPoint.unregisterExtensions({ _, adapter -> adapters.add(adapter); false }, false)
  Disposer.register(disposable) {
    runWriteActionAndWait {
      adapters.forEach { extensionPoint.addExtensionAdapter(it) }
    }
  }
}

private fun restoreOnDisposeFixture(): TestFixture<Disposable> = testFixture {
  val disposable = Disposer.newDisposable("indexableFilesFixture")
  initialized(disposable) {
    edtWriteAction {
      Disposer.dispose(disposable)
    }
  }
}

/**
 * Checks after the project closes that no virtual file pointer leaks.
 * Init it before the project fixture, and call [PointerTracker.start] after the project opens.
 */
private fun virtualFilePointerTrackerFixture(): TestFixture<PointerTracker> = testFixture {
  val tracker = PointerTracker()
  initialized(tracker) {
    tracker.tracker?.assertPointersAreDisposed()
  }
}

private class PointerTracker {
  var tracker: VirtualFilePointerTracker? = null

  fun start() {
    tracker = VirtualFilePointerTracker()
  }
}
