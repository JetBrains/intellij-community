// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.impl

import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.io.path.createDirectories
import kotlin.io.path.createDirectory
import kotlin.io.path.createFile

/**
 * [com.intellij.openapi.vfs.VirtualFile.getPath] needs no read action, so threads call it while a write action moves the file's
 * directory. Such a call may return the old path, but the file must not keep the old path after the move.
 */
@TestApplication
class VirtualFilePathDuringMoveTest {
  @TempDir
  lateinit var tempDir: Path

  @Test
  fun `a file has its new path after a move of its directory while other threads ask for the path`() {
    val fs = LocalFileSystem.getInstance()
    val target = fs.refreshAndFindFileByNioFile(tempDir.resolve("target").createDirectory())!!
    // each directory moves once; the readers need to hit the middle of only one of the moves
    val files = List(200) {
      fs.refreshAndFindFileByNioFile(tempDir.resolve("source/dir$it").createDirectories().resolve("file.txt").createFile())!!
    }

    val read = AtomicReference(files.first())
    val readers = List(2) { thread(name = "reader of the path $it") { while (true) (read.get() ?: break).path } }
    try {
      for (file in files) {
        read.set(file)
        val directory = file.parent
        runInEdtAndWait { runWriteAction { directory.move(this, target) } }
        assertEquals("${target.path}/${directory.name}/file.txt", file.path)
      }
    }
    finally {
      read.set(null)
      readers.forEach { it.join() }
    }
  }
}
