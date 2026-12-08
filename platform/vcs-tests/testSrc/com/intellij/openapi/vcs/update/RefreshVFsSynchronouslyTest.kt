// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.update

import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.vcsUtil.VcsUtil
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText

@TestApplication
internal class RefreshVFsSynchronouslyTest {
  private val tempDir = tempPathFixture()

  @Test
  fun `the refresh finds deleted files, deleted directories and new files`() {
    val root = tempDir.get()
    root.resolve("dir/sub").createDirectories()
    root.resolve("dir/sub/a.txt").writeText("a")
    root.resolve("deleted.txt").writeText("deleted")
    val fileSystem = LocalFileSystem.getInstance()
    val rootFile = fileSystem.refreshAndFindFileByNioFile(root)!!
    // load all children, so that a refresh of a directory finds its new children
    VfsUtilCore.iterateChildrenRecursively(rootFile, null) { true }
    assertThat(cached(root.resolve("deleted.txt"))).isTrue()
    assertThat(cached(root.resolve("dir/sub/a.txt"))).isTrue()

    root.resolve("deleted.txt").deleteExisting()
    NioFiles.deleteRecursively(root.resolve("dir"))
    root.resolve("new.txt").writeText("new")
    RefreshVFsSynchronously.refresh(listOf(
      FilePathChange.Simple(VcsUtil.getFilePath(root.resolve("deleted.txt"), false), null),
      FilePathChange.Simple(VcsUtil.getFilePath(root.resolve("dir"), true), null),
      FilePathChange.Simple(null, VcsUtil.getFilePath(root.resolve("new.txt"), false)),
    ))

    assertThat(cached(root.resolve("deleted.txt"))).isFalse()
    assertThat(cached(root.resolve("dir"))).isFalse()
    assertThat(cached(root.resolve("dir/sub/a.txt"))).isFalse()
    assertThat(cached(root.resolve("new.txt"))).isTrue()
  }

  @Test
  fun `the refresh of a deleted path that still exists reads the new content of the file`() {
    val root = tempDir.get()
    val path = root.resolve("a.txt")
    path.writeText("old")
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    assertThat(VfsUtilCore.loadText(file)).isEqualTo("old")

    path.writeText("a longer new text")
    RefreshVFsSynchronously.refresh(listOf(FilePathChange.Simple(VcsUtil.getFilePath(path, false), null)))

    assertThat(VfsUtilCore.loadText(file)).isEqualTo("a longer new text")
  }

  private fun cached(path: Path): Boolean {
    return LocalFileSystem.getInstance().findFileByPathIfCached(path.invariantSeparatorsPathString) != null
  }
}
