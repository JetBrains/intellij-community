// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions

import com.intellij.ide.util.gotoByName.GotoFileModel
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile

/**
 * Checks how the directory walk of [DirectoryPathMatcher] handles a symbolic link.
 * The names of the content root and of the links have no letter of the pattern, so the walk goes through them.
 */
@TestApplication
class DirectoryPathMatcherTest {
  private val contentRootFixture = tempPathFixture(subdirName = "p")
  private val outsideRootFixture = tempPathFixture()
  private val moduleFixture = projectFixture().moduleFixture(contentRootFixture, addPathToSourceRoot = true)

  @BeforeEach
  fun assumeSymbolicLinks() {
    assumeTrue(IoTestUtil.isSymLinkCreationSupported, "The test creates symbolic links")
  }

  @Test
  fun `walk skips the directories under a recursive symbolic link`(): Unit = timeoutRunBlocking {
    val contentRoot = contentRootFixture.get()
    contentRoot.resolve("loop/inside").createDirectories().resolve("target.txt").createFile()
    Files.createSymbolicLink(contentRoot.resolve("loop/back"), Path.of(".."))
    val contentRootFile = refresh(contentRoot)
    val target = contentRootFile.findFileByRelativePath("loop/inside/target.txt")!!
    // the walk reads only the cached children, so the test puts the files under the link into the VFS
    val targetUnderLink = contentRootFile.findFileByRelativePath("loop/back/loop/inside/target.txt")!!
    assertThat(contentRootFile.findFileByRelativePath("loop/back")!!.isRecursiveOrCircularSymlink).isTrue()

    val scope = directoriesScope("inside")

    assertThat(readAction { scope.contains(target) }).isTrue()
    assertThat(readAction { scope.contains(targetUnderLink) }).isFalse()
  }

  @Test
  fun `walk follows a symbolic link to a directory outside the content root`(): Unit = timeoutRunBlocking {
    val outsideRoot = outsideRootFixture.get()
    outsideRoot.resolve("inside").createDirectories().resolve("target.txt").createFile()
    Files.createSymbolicLink(contentRootFixture.get().resolve("out"), outsideRoot)
    val targetUnderLink = refresh(contentRootFixture.get()).findFileByRelativePath("out/inside/target.txt")!!

    val scope = directoriesScope("inside")

    assertThat(readAction { scope.contains(targetUnderLink) }).isTrue()
  }

  private fun refresh(path: Path): VirtualFile {
    val file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)!!
    VfsUtil.markDirtyAndRefresh(false, true, true, file)
    return file
  }

  /** @return the scope of the directories that the walk finds for [dirPattern] */
  private suspend fun directoriesScope(dirPattern: String): GlobalSearchScope {
    val project = moduleFixture.get().project
    return readAction {
      val matcher = checkNotNull(DirectoryPathMatcher.root(GotoFileModel(project), dirPattern)) {
        "The walk finds no directory for '$dirPattern'"
      }
      matcher.narrowDown(GlobalSearchScope.everythingScope(project))
    }
  }
}
