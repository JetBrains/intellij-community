// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.analysisignore

import com.intellij.find.TextSearchService
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.components.service
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.util.CommonProcessors
import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileIndex
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val ENABLED = "ide.analysisignore.file.enabled"
private const val DEFAULTS = "ide.analysisignore.defaults.enabled"
private const val MARKER_TEXT = "analysisignore reindex marker"

@TestApplication
class AnalysisIgnoreReindexTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  @Test
  @RegistryKey(key = ENABLED, value = "true")
  fun `a file excluded from the first scan is indexed after the exclusion is removed`() = runBlocking {
    val projectRoot = projectDirFixture.get().newVirtualDirectory("projectRoot")
    val marker = projectDirFixture.get().newVirtualFile("projectRoot/vet/Marker.txt", MARKER_TEXT.toByteArray())
    val excludeFile = projectDirFixture.get().newVirtualFile("projectRoot/.analysisignore", "vet".toByteArray())

    // The first scan of this content finds the file and excludes `vet` before any file below it is indexed.
    PsiTestUtil.addSourceContentToRoots(projectFixture.get().createModule(), projectRoot)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertFalse(isInContent(marker))
    assertEquals(emptySet<VirtualFile>(), filesWithMarkerText())

    writeAction { excludeFile.delete(this) }
    AnalysisIgnoreService.getInstance(projectFixture.get()).processNow()
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())

    assertTrue(isInContent(marker))
    assertEquals(setOf(marker), filesWithMarkerText())
  }

  /** The layout of a Gradle or Maven project: the file is at the content root, and the excluded directory is inside a source root below. */
  @Test
  @RegistryKey(key = ENABLED, value = "true")
  fun `a file in a source root excluded from the first scan is indexed after the exclusion is removed`() = runBlocking {
    val projectRoot = projectDirFixture.get().newVirtualDirectory("projectRoot")
    val sourceRoot = projectDirFixture.get().newVirtualDirectory("projectRoot/src/main/java")
    val marker = projectDirFixture.get().newVirtualFile("projectRoot/src/main/java/vet/Marker.txt", MARKER_TEXT.toByteArray())
    val excludeFile = projectDirFixture.get().newVirtualFile("projectRoot/.analysisignore", "vet".toByteArray())

    val module = projectFixture.get().createModule()
    PsiTestUtil.addContentRoot(module, projectRoot)
    PsiTestUtil.addSourceRoot(module, sourceRoot)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertFalse(isInContent(marker))
    assertEquals(emptySet<VirtualFile>(), filesWithMarkerText())

    writeAction { excludeFile.delete(this) }
    AnalysisIgnoreService.getInstance(projectFixture.get()).processNow()
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())

    assertTrue(isInContent(marker))
    assertEquals(setOf(marker), filesWithMarkerText())
  }

  /**
   * The layout of a Gradle project: one module holds the project root with the file, and a second module holds the source root
   * with the excluded directory as its own content root.
   */
  @Test
  @RegistryKey(key = ENABLED, value = "true")
  fun `a file in a content root of another module excluded from the first scan is indexed after the exclusion is removed`() = runBlocking {
    val projectRoot = projectDirFixture.get().newVirtualDirectory("projectRoot")
    val sourceRoot = projectDirFixture.get().newVirtualDirectory("projectRoot/src/main/java")
    val marker = projectDirFixture.get().newVirtualFile("projectRoot/src/main/java/vet/Marker.txt", MARKER_TEXT.toByteArray())
    val excludeFile = projectDirFixture.get().newVirtualFile("projectRoot/.analysisignore", "vet".toByteArray())

    PsiTestUtil.addContentRoot(projectFixture.get().createModule("root"), projectRoot)
    PsiTestUtil.addSourceContentToRoots(projectFixture.get().createModule("main"), sourceRoot)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertFalse(isInContent(marker))
    assertEquals(emptySet<VirtualFile>(), filesWithMarkerText())

    writeAction { excludeFile.delete(this) }
    AnalysisIgnoreService.getInstance(projectFixture.get()).processNow()
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())

    assertTrue(isInContent(marker))
    assertEquals(setOf(marker), filesWithMarkerText())
  }

  @Test
  @RegistryKey(key = ENABLED, value = "true")
  @RegistryKey(key = DEFAULTS, value = "false")
  fun `a file indexed before the exclusion leaves the index and comes back`() = runBlocking {
    val projectRoot = projectDirFixture.get().newVirtualDirectory("projectRoot")
    val marker = projectDirFixture.get().newVirtualFile("projectRoot/vet/Marker.txt", MARKER_TEXT.toByteArray())
    PsiTestUtil.addSourceContentToRoots(projectFixture.get().createModule(), projectRoot)
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertEquals(setOf(marker), filesWithMarkerText())

    val excludeFile = projectDirFixture.get().newVirtualFile("projectRoot/.analysisignore", "vet".toByteArray())
    AnalysisIgnoreService.getInstance(projectFixture.get()).processNow()
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertFalse(isInContent(marker))
    assertEquals(emptySet<VirtualFile>(), filesWithMarkerText())

    writeAction { excludeFile.delete(this) }
    AnalysisIgnoreService.getInstance(projectFixture.get()).processNow()
    IndexingTestUtil.waitUntilIndexesAreReady(projectFixture.get())
    assertTrue(isInContent(marker))
    assertEquals(setOf(marker), filesWithMarkerText())
  }

  private suspend fun isInContent(file: VirtualFile): Boolean = readAction {
    WorkspaceFileIndex.getInstance(projectFixture.get()).isInContent(file)
  }

  /** The files of the project whose indexed content holds [MARKER_TEXT]. An unindexed file is absent here. */
  private suspend fun filesWithMarkerText(): Set<VirtualFile> = readAction {
    val processor = CommonProcessors.CollectProcessor<VirtualFile>()
    service<TextSearchService>().processFilesWithText(MARKER_TEXT, processor, GlobalSearchScope.projectScope(projectFixture.get()))
    processor.results.toSet()
  }
}
