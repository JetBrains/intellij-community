// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing

import com.intellij.openapi.application.readAction
import com.intellij.openapi.roots.ContentIterator
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VFileProperty
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileFilter
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

@TestApplication
class ExcludedSymlinkNotScannedTest {
  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)

  private val externalRootWithSymlinkToData = vfsDeletedTempPathFixture()
  private val externalRootWithData = vfsDeletedTempPathFixture()

  @Test
  fun `dirty files scanning must not scan files via excluded symlinks`(): Unit = runBlocking {
    assumeTrue(IoTestUtil.isSymLinkCreationSupported, "Can't create symlinks")

    val project = projectFixture.get()
    val module = projectFixture.get().createModule()

    val dataFile = externalRootWithData.get().newVirtualFile("target/data.txt", "data".toByteArray())

    val dirWithSymlinkToData = externalRootWithSymlinkToData.get().newVirtualDirectory("target")
    createSymlink(dirWithSymlinkToData, "data.txt", dataFile)

    val contentRoot = projectDirFixture.get().newVirtualDirectory("content")
    val symlinkToDirWithSymlink = createSymlink(contentRoot, "work", dirWithSymlinkToData)


    symlinkToDirWithSymlink.refresh(false, true)
    val dataViaSymlinks = symlinkToDirWithSymlink.findChild("data.txt")!!

    ModuleRootModificationUtil.updateModel(module) { model ->
      model.addContentEntry(contentRoot).addExcludeFolder(symlinkToDirWithSymlink)
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertThat(readAction { ProjectFileIndex.getInstance(project).isExcluded(dataViaSymlinks) }).isTrue()

    val filesToScan = mutableSetOf<VirtualFile>()
    val dirtyFiles = async { listOf(contentRoot) }
    val contentIterator = ContentIterator { file -> true.also { filesToScan.add(file) } }
    DirtyFilesIndexableFilesIterator(dirtyFiles, fromOrphanQueue = false)
      .iterateFiles(project, contentIterator, VirtualFileFilter.ALL)

    assertThat(filesToScan).allMatch { file -> !file.`is`(VFileProperty.SYMLINK) }
    assertThat(filesToScan).contains(contentRoot)
  }

  private fun createSymlink(parent: VirtualFile, name: String, target: VirtualFile): VirtualFile {
    val linkPath = parent.toNioPath().resolve(name)
    val linkIoFile = IoTestUtil.createSymLink(target.path, linkPath.toString())
    return StandardFileSystems.local().refreshAndFindFileByPath(linkIoFile.absolutePath) ?: error("Cannot find symlink $linkIoFile")
  }

}
