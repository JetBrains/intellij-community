// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.util.indexing

import com.intellij.ide.startup.ServiceNotReadyException
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.UnindexedFilesScanner
import com.intellij.util.indexing.roots.IndexableEntityProviderMethods
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.Consumer

@TestApplication
class RequestedToRebuildIndexTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())

  private val project: Project
    get() = myFixture.project

  private val module: Module
    get() = myFixture.module

  @Test
  fun `test requesting content dependent index rebuild with partial indexing`() {
    doTestRequireRebuild(runInEdtAndGet { CountingFileBasedIndexExtension.registerCountingFileBasedIndex(myFixture.testRootDisposable) }) { fileA ->
      reindexFile(fileA)
    }
  }

  @Test
  fun `test requesting content independent index rebuild with partial indexing`() {
    doTestRequireRebuild(runInEdtAndGet { CountingContentIndependentFileBasedIndexExtension.registerCountingFileBasedIndex(myFixture.testRootDisposable) }) { fileA ->
      reindexFile(fileA)
    }
  }

  private fun reindexFile(fileA: VirtualFile) {
    val iterators = IndexableEntityProviderMethods.createModuleContentIterators(module, fileA, true)
    UnindexedFilesScanner(myFixture.project, ArrayList(iterators),
                          "Partial reindex of one of two indexable files").queue()
  }

  @Test
  fun `test requesting content dependent index rebuild with changed file indexing`() {
    doTestRequireRebuild(runInEdtAndGet { CountingFileBasedIndexExtension.registerCountingFileBasedIndex(myFixture.testRootDisposable) }) { fileA ->
      updateFileContent(fileA)
    }
  }

  @Test
  fun `test requesting content independent index rebuild with changed file indexing`() {
    doTestRequireRebuild(runInEdtAndGet { CountingContentIndependentFileBasedIndexExtension.registerCountingFileBasedIndex(myFixture.testRootDisposable) }) { fileA ->
      updateFileContent(fileA)
    }
  }

  private fun updateFileContent(fileA: VirtualFile) {
    WriteAction.run<RuntimeException> {
      VfsUtil.saveText(fileA, "class FooA{private int i = 0;}")

      val psiFileA = PsiManager.getInstance(project).findFile(fileA)
      //force reindex
      val clazz = (psiFileA as PsiJavaFile).classes[0]
      assertNotNull(clazz)
      assertThat(clazz.fields).hasSize(1)
    }
  }

  private fun doTestRequireRebuild(countingIndex: CountingIndexBase, partialReindex: Consumer<VirtualFile>) {
    countingIndex.counter.set(0)
    val psiClassA = myFixture.addClass("class FooA{}")
    val fileA = ReadAction.computeBlocking<VirtualFile, RuntimeException> { psiClassA.containingFile.virtualFile }
    assertNotNull(ReadAction.computeBlocking<Any?, RuntimeException> {
      JavaPsiFacade.getInstance(project).findClass("FooA", GlobalSearchScope.allScope(project))
    })
    assertEquals(1, countingIndex.counter.get(), "File was indexed on creation")
    val psiClassB = myFixture.addClass("class FooB{}")
    val fileB = ReadAction.computeBlocking<VirtualFile, RuntimeException> { psiClassB.containingFile.virtualFile }
    assertNotNull(ReadAction.computeBlocking<Any?, RuntimeException> {
      JavaPsiFacade.getInstance(project).findClass("FooB", GlobalSearchScope.allScope(project))
    })
    assertEquals(2, countingIndex.counter.get(), "File was indexed on creation")
    countingIndex.counter.set(0)

    val fileBasedIndex = FileBasedIndex.getInstance()

    assertEquals(countingIndex.getDefaultValue(),
                 ReadAction.computeBlocking<Any?, RuntimeException> {
                   fileBasedIndex.getFileData(countingIndex.name, fileA, myFixture.project)
                 }, "File data is available")
    assertEquals(0, countingIndex.counter.get(), "File was not reindexed after indexing on creation")

    UnindexedFilesScanner(myFixture.project).queue()
    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.project)
    assertEquals(0, countingIndex.counter.get(), "File was not reindexed after full project reindex request")

    runInEdtAndWait {
      fileBasedIndex.requestRebuild(countingIndex.name)
      assertCountingIndexBehavesCorrectlyAfterRebuildRequest(countingIndex, fileA, fileB)

      partialReindex.accept(fileA)
      assertCountingIndexBehavesCorrectlyAfterRebuildRequest(countingIndex, fileA, fileB)
    }

    IndexingTestUtil.waitUntilIndexesAreReady(myFixture.project)
    assertTrue(countingIndex.counter.get() > 1, "File was reindexed on requesting index rebuild")
    assertEquals(countingIndex.getDefaultValue(),
                 ReadAction.computeBlocking<Any?, RuntimeException> {
                   fileBasedIndex.getFileData(countingIndex.name, fileA, myFixture.project)
                 }, "File data is available after full reindex")
    assertEquals(countingIndex.getDefaultValue(),
                 ReadAction.computeBlocking<Any?, RuntimeException> {
                   fileBasedIndex.getFileData(countingIndex.name, fileB, myFixture.project)
                 }, "File data is available after full reindex")
  }

  private fun assertCountingIndexBehavesCorrectlyAfterRebuildRequest(countingIndex: CountingIndexBase, vararg files: VirtualFile) {
    // files are not indexed yet because no one can take write action to start dumb mode and index the files.
    ThreadingAssertions.assertReadAccess()
    assertEquals(0, countingIndex.counter.get(), "File was not reindexed after requesting index rebuild")
    if (countingIndex.dependsOnFileContent()) {
      if (!Registry.`is`("ide.dumb.mode.check.awareness")) return
      for (file in files) {
        assertThrows(ServiceNotReadyException::class.java) {
          FileBasedIndex.getInstance().getFileData(countingIndex.name, file, project)
        }
      }
    }
    else {
      /*
       * Content-independent indexes should always be available, without any dumb mode.
       * An index that is considered inconsistent, and therefore marked as requiring rebuild,
       * should probably throw ServiceNotReadyException, but it has never been so, and clients may be not ready.
       * For now, let's expect the last indexed values to be returned
       */
      val fileBasedIndex = FileBasedIndex.getInstance()
      for (file in files) {
        assertEquals(countingIndex.getDefaultValue(),
                     fileBasedIndex.getFileData(countingIndex.name, file, myFixture.project),
                     "File data is available after full reindex")
      }
    }
  }
}
