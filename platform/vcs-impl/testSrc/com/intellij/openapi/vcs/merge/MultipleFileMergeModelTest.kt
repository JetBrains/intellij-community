// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.merge

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ui.ColumnInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
internal class MultipleFileMergeModelTest {
  private val projectFixture = projectFixture()
  private val project: Project get() = projectFixture.get()

  @Test
  fun fileThatCannotBeMergedGetsNoMergeModelAndNeverOpens(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val mergeable = LightVirtualFile("file.txt", "text")
    val unmergeable = LightVirtualFile("submodule", "")
    val provider = TestMergeProvider(mergeable = setOf(mergeable))
    val model = MultipleFileMergeModel(project, listOf(mergeable, unmergeable), provider, MergeDialogCustomizer(), disposable)

    assertNull(model.prepareMergeModel(unmergeable))
    val filesToOpen = withContext(Dispatchers.EDT) {
      model.getFilesToOpen(listOf(unmergeable), compareBy { it.name })
    }
    assertEquals(listOf(mergeable), filesToOpen)
  }
}

private class TestMergeProvider(private val mergeable: Set<VirtualFile>) : MergeProvider2 {
  override fun loadRevisions(file: VirtualFile): MergeData {
    check(file in mergeable) { "A file that cannot be merged must not load revisions: ${file.name}" }
    return MergeData().apply {
      ORIGINAL = ByteArray(0)
      CURRENT = ByteArray(0)
      LAST = ByteArray(0)
    }
  }

  override fun conflictResolvedForFile(file: VirtualFile) {}

  override fun isBinary(file: VirtualFile): Boolean = false

  override fun createMergeSession(files: List<VirtualFile>): MergeSession = object : MergeSession {
    override fun getMergeInfoColumns(): Array<ColumnInfo<out Any?, out Any?>> = arrayOf()

    override fun canMerge(file: VirtualFile): Boolean = file in mergeable

    override fun conflictResolvedForFile(file: VirtualFile, resolution: MergeSession.Resolution) {}
  }
}
