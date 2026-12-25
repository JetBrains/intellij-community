// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent

import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** [ManagingFS.getDirtyFilesModCount] must count the clean->dirty transitions of the cached files, and only them */
@TestApplication
class DirtyFilesModCountTest {

  @Test
  fun `counter grows by one when a clean file becomes dirty`(@TempDir tempDir: Path): Unit = timeoutRunBlocking {
    val (_, file1, _) = cleanDirWithTwoFilesUnderDirtyParents(tempDir)

    val before = dirtyFilesModCount()
    file1.markDirty()

    assertTrue(file1.isDirty, "The file must be dirty after markDirty()")
    assertEquals(before + 1, dirtyFilesModCount(),
                 "Exactly one file changed from clean to dirty: the parents were dirty already")
  }

  @Test
  fun `counter does not grow when a dirty file is marked dirty again`(@TempDir tempDir: Path): Unit = timeoutRunBlocking {
    val (_, file1, _) = cleanDirWithTwoFilesUnderDirtyParents(tempDir)
    file1.markDirty()

    val before = dirtyFilesModCount()
    file1.markDirty()
    file1.markDirtyRecursively()

    assertEquals(before, dirtyFilesModCount(),
                 "A mark of an already dirty file adds nothing new to refresh, so it must not look like a change")
  }

  @Test
  fun `counter grows by the number of cached files that markDirtyRecursively makes dirty`(@TempDir tempDir: Path): Unit = timeoutRunBlocking {
    val (dir, file1, file2) = cleanDirWithTwoFilesUnderDirtyParents(tempDir)
    // dir itself is dirty already: only its 2 cached children are clean
    assertTrue(dir.isDirty, "Precondition: the directory is dirty, its children are clean")

    val before = dirtyFilesModCount()
    dir.markDirtyRecursively()

    assertTrue(file1.isDirty && file2.isDirty, "Both children must be dirty after markDirtyRecursively()")
    assertEquals(before + 2, dirtyFilesModCount(),
                 "Only the 2 children changed from clean to dirty: the directory was dirty already")
  }

  @Test
  fun `counter does not decrease when a refresh makes files clean, and grows on the next mark`(@TempDir tempDir: Path): Unit = timeoutRunBlocking {
    val (dir, file1, _) = cleanDirWithTwoFilesUnderDirtyParents(tempDir)
    file1.markDirty()

    val beforeRefresh = dirtyFilesModCount()
    VfsUtil.markDirtyAndRefresh(/*async: */ false, /*recursive: */ true, /*reloadChildren: */ true, dir)
    val afterRefresh = dirtyFilesModCount()

    assertFalse(file1.isDirty, "Precondition: the refresh must make the file clean")
    // the refresh itself may mark files dirty (e.g. markDirtyAndRefresh does), so the counter may grow here -- but must not go down
    assertTrue(afterRefresh >= beforeRefresh,
               "The counter must never decrease: a file that becomes clean does not change it ($beforeRefresh -> $afterRefresh)")

    dir.markDirty() // make the parents dirty again, so the next mark changes exactly one file
    val before = dirtyFilesModCount()
    file1.markDirty()
    assertEquals(before + 1, dirtyFilesModCount(),
                 "A file that a refresh made clean must be counted again when it becomes dirty again")
  }

  private fun dirtyFilesModCount(): Long = ManagingFS.getInstance().dirtyFilesModCount

  /**
   * @return a directory with 2 files: all 3 are cached in the VFS, the files are clean, the directory and all its parents are dirty.
   * So a later mark of a file changes exactly that file, and does not go up the (already dirty) parents chain
   */
  private fun cleanDirWithTwoFilesUnderDirtyParents(tempDir: Path): Triple<NewVirtualFile, NewVirtualFile, NewVirtualFile> {
    val dirPath = Files.createDirectory(tempDir.resolve("dir"))
    Files.writeString(dirPath.resolve("file1.txt"), "1")
    Files.writeString(dirPath.resolve("file2.txt"), "2")

    val dir = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dirPath)) as NewVirtualFile
    // the synchronous recursive refresh loads the children, and leaves the directory and the children clean
    VfsUtil.markDirtyAndRefresh(/*async: */ false, /*recursive: */ true, /*reloadChildren: */ true, dir)
    val file1 = checkNotNull(dir.findChild("file1.txt")) as NewVirtualFile
    val file2 = checkNotNull(dir.findChild("file2.txt")) as NewVirtualFile
    assertFalse(file1.isDirty || file2.isDirty, "Precondition: the files must be clean after the synchronous refresh")

    dir.markDirty() // marks the directory, and all its parents up to the root
    return Triple(dir, file1, file2)
  }
}