// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.cache.impl.todo

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.util.Disposer
import com.intellij.psi.search.IndexPattern
import com.intellij.psi.search.IndexPatternProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexEx
import com.intellij.util.indexing.IndexedFileImpl
import com.intellij.util.indexing.TodoIndexId
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class TodoIndexPatternProviderChangeTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val project by projectFixture
  private val file by projectFixture.moduleFixture().sourceRootFixture().virtualFileFixture("notes.txt", "FIXIT\n")

  @Test
  fun `a change of the providers makes the file outdated for the TODO index`(@TestDisposable testDisposable: Disposable) {
    runBlocking { IndexingTestUtil.suspendUntilIndexesAreReady(project) }
    setIndexed()
    assertTrue(isUpToDate(), "The file is outdated without a change of the providers")

    val providerDisposable = Disposer.newDisposable(testDisposable)
    ExtensionTestUtil.addExtensions(IndexPatternProvider.EP_NAME, listOf(FixitIndexPatternProvider()), providerDisposable)
    assertFalse(isUpToDate(), "The file stays up to date after a provider is added")

    setIndexed()
    Disposer.dispose(providerDisposable)
    assertFalse(isUpToDate(), "The file stays up to date after a provider is removed")
  }

  private fun setIndexed() {
    runReadAction { todoIndex().setIndexedStateForFile(FileBasedIndex.getFileId(file), IndexedFileImpl(file, project), false) }
  }

  private fun isUpToDate(): Boolean {
    return runReadAction { todoIndex().getIndexingStateForFile(FileBasedIndex.getFileId(file), IndexedFileImpl(file, project)).isUpToDate }
  }

  private fun todoIndex() = (FileBasedIndex.getInstance() as FileBasedIndexEx).getIndex(TodoIndexId.name)

  private class FixitIndexPatternProvider : IndexPatternProvider {
    override fun getIndexPatterns(): Array<IndexPattern> = arrayOf(IndexPattern("\\bFIXIT\\b", true))
  }
}
