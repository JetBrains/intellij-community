// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.openapi.Disposable
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.indexing.impl.IndexStorage
import com.intellij.util.indexing.impl.forward.ForwardIndex
import com.intellij.util.indexing.impl.forward.ForwardIndexAccessor
import com.intellij.util.indexing.storage.VfsAwareIndexStorageLayout
import com.intellij.util.io.DataExternalizer
import com.intellij.util.io.EnumeratorIntegerDescriptor
import com.intellij.util.io.KeyDescriptor
import it.unimi.dsi.fastutil.ints.IntOpenHashSet
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock

@TestApplication
@Suppress("SuspiciousPackagePrivateAccess")
internal class FileBasedIndexImplIndexInvalidationTest {
  @Test
  fun `version mismatch clears the layout before index creation`() {
    val events = mutableListOf<String>()
    val layout = TestLayout { events.add("clear") }
    val extension = TestIndexExtension { actualLayout ->
      assertThat(actualLayout).isSameAs(layout)
      events.add("create")
      mock()
    }

    IndexVersion.rewriteVersion(TestIndexExtension.INDEX_ID, TestIndexExtension.VERSION - 1)
    try {
      FileBasedIndexImpl.registerIndexer(
        extension,
        layout,
        IndexConfiguration(),
        IndexVersionRegistrationSink(),
        IntOpenHashSet(),
      )

      assertThat(events).containsExactly("clear", "create")
      assertThat(extension.isUpToDate)
        .describedAs("an index with a version change has no data, so it is not up to date")
        .isFalse()
    }
    finally {
      FileUtil.deleteWithRenaming(IndexInfrastructure.getPersistentIndexRootDir(TestIndexExtension.INDEX_ID))
      FileUtil.deleteWithRenaming(IndexInfrastructure.getIndexRootDir(TestIndexExtension.INDEX_ID))
    }
  }

  @Test
  fun `an index without a version change is up to date`() {
    val events = mutableListOf<String>()
    val layout = TestLayout { events.add("clear") }
    val extension = TestIndexExtension {
      events.add("create")
      mock()
    }

    IndexVersion.rewriteVersion(TestIndexExtension.INDEX_ID, TestIndexExtension.VERSION)
    try {
      FileBasedIndexImpl.registerIndexer(extension, layout, IndexConfiguration(), IndexVersionRegistrationSink(), IntOpenHashSet())

      assertThat(events)
        .describedAs("an index without a version change must not be cleared")
        .containsExactly("create")
      assertThat(extension.isUpToDate)
        .describedAs("an index that keeps its data is up to date")
        .isTrue()
    }
    finally {
      FileUtil.deleteWithRenaming(IndexInfrastructure.getPersistentIndexRootDir(TestIndexExtension.INDEX_ID))
      FileUtil.deleteWithRenaming(IndexInfrastructure.getIndexRootDir(TestIndexExtension.INDEX_ID))
    }
  }

  @Test
  fun `the version on disk includes the version of a global index filter`(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.addExtensions(GlobalIndexFilter.EP_NAME, listOf(TestIndexFilter()), disposable, fireEvents = false)
    val events = mutableListOf<String>()
    val extension = TestIndexExtension {
      events.add("create")
      mock()
    }
    val state = IndexConfiguration()

    // a rebuild request writes the registered version, which includes the filter version
    IndexVersion.rewriteVersion(TestIndexExtension.INDEX_ID, TestIndexExtension.VERSION + TestIndexFilter.VERSION)
    try {
      FileBasedIndexImpl.registerIndexer(
        extension, TestLayout { events.add("clear") }, state, IndexVersionRegistrationSink(), IntOpenHashSet(),
      )
      state.freeze()

      assertThat(events)
        .describedAs("the version that a rebuild request writes must not clear the index at the next start")
        .containsExactly("create")
      assertThat(state.getIndexVersion(TestIndexExtension.INDEX_ID)).isEqualTo(TestIndexExtension.VERSION + TestIndexFilter.VERSION)
      assertThat(extension.isUpToDate).isTrue()
    }
    finally {
      deleteTestIndexFiles()
    }
  }

  @Test
  fun `a change of the global index filter version clears the index`(@TestDisposable disposable: Disposable) {
    ExtensionTestUtil.addExtensions(GlobalIndexFilter.EP_NAME, listOf(TestIndexFilter()), disposable, fireEvents = false)
    val events = mutableListOf<String>()
    val extension = TestIndexExtension {
      events.add("create")
      mock()
    }

    IndexVersion.rewriteVersion(TestIndexExtension.INDEX_ID, TestIndexExtension.VERSION)
    try {
      FileBasedIndexImpl.registerIndexer(
        extension, TestLayout { events.add("clear") }, IndexConfiguration(), IndexVersionRegistrationSink(), IntOpenHashSet(),
      )

      assertThat(events).containsExactly("clear", "create")
      assertThat(extension.isUpToDate)
        .describedAs("an index with cleared data is not up to date")
        .isFalse()
    }
    finally {
      deleteTestIndexFiles()
    }
  }

  private fun deleteTestIndexFiles() {
    FileUtil.deleteWithRenaming(IndexInfrastructure.getPersistentIndexRootDir(TestIndexExtension.INDEX_ID))
    FileUtil.deleteWithRenaming(IndexInfrastructure.getIndexRootDir(TestIndexExtension.INDEX_ID))
  }

  private class TestIndexFilter : GlobalIndexFilter {
    override fun isExcludedFromIndex(virtualFile: VirtualFile, indexId: IndexId<*, *>): Boolean = false

    override fun getVersion(): Int = VERSION

    override fun affectsIndex(indexId: IndexId<*, *>): Boolean = indexId == TestIndexExtension.INDEX_ID

    companion object {
      const val VERSION: Int = 1
    }
  }

  private class TestIndexExtension(
    private val createIndex: (VfsAwareIndexStorageLayout<Int, Int>) -> UpdatableIndex<Int, Int, FileContent, *>,
  ) : FileBasedIndexExtension<Int, Int>(), CustomImplementationFileBasedIndexExtension<Int, Int> {
    override fun getName(): ID<Int, Int> = INDEX_ID

    override fun getVersion(): Int = VERSION

    override fun dependsOnFileContent(): Boolean = true

    override fun getIndexer(): DataIndexer<Int, Int, FileContent> = DataIndexer { emptyMap() }

    override fun getKeyDescriptor(): KeyDescriptor<Int> = EnumeratorIntegerDescriptor.INSTANCE

    override fun getValueExternalizer(): DataExternalizer<Int> = EnumeratorIntegerDescriptor.INSTANCE

    override fun getInputFilter(): FileBasedIndex.InputFilter = FileBasedIndex.InputFilter { true }

    override fun createIndexImplementation(
      extension: FileBasedIndexExtension<Int, Int>,
      indexStorageLayout: VfsAwareIndexStorageLayout<Int, Int>,
      isUpToDate: Boolean,
    ): UpdatableIndex<Int, Int, FileContent, *> {
      this.isUpToDate = isUpToDate
      return createIndex(indexStorageLayout)
    }

    var isUpToDate: Boolean? = null
      private set

    companion object {
      val INDEX_ID: ID<Int, Int> = ID.create("FileBasedIndexImplIndexInvalidationTest")
      const val VERSION: Int = 42
    }
  }

  private class TestLayout(private val clear: () -> Unit) : VfsAwareIndexStorageLayout<Int, Int> {
    override fun openIndexStorage(): IndexStorage<Int, Int> = error("The custom index does not open the layout storage")

    override fun openForwardIndex(): ForwardIndex = error("The custom index does not open the forward index")

    override fun getForwardIndexAccessor(): ForwardIndexAccessor<Int, Int> = error("The custom index does not use a forward accessor")

    override fun clearIndexData() = clear()
  }
}
