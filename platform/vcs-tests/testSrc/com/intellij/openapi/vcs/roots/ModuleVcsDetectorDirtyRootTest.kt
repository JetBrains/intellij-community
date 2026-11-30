// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.roots

import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.impl.DefaultVcsRootPolicy
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.delay
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class ModuleVcsDetectorDirtyRootTest {
  private val fixture = vcsRootContextFixture()
  private val context: VcsRootTestContext get() = fixture.get()

  @Test
  fun `test content root removed before the scan gets no mapping`(): Unit = with(context) {
    DefaultVcsRootPolicy.getInstance(project)
    val repository = checkNotNull(projectRoot.findChild("repository")) { "The fixture creates the repository directory" }
    vcsManager.setDirectoryMappings(listOf(VcsDirectoryMapping(repository.path, vcs.name)))
    val removed = createVcsDirectory("removed")
    val kept = createVcsDirectory("kept")

    PsiTestUtil.addContentRoot(rootModule, removed)
    PsiTestUtil.removeContentEntry(rootModule, removed)
    PsiTestUtil.addContentRoot(rootModule, kept)

    timeoutRunBlocking(timeout = 30.seconds) {
      while (kept.path !in getMappedDirectories()) {
        delay(50.milliseconds)
      }
    }
    assertThat(getMappedDirectories()).doesNotContain(removed.path)
  }

  /** A directory below the project directory that [MockRootChecker] reports as a VCS root. */
  private fun VcsRootTestContext.createVcsDirectory(name: String): VirtualFile {
    val directory = VfsTestUtil.createDir(projectRoot, name)
    VfsTestUtil.createDir(directory, DOT_MOCK)
    return directory
  }

  private fun VcsRootTestContext.getMappedDirectories(): List<String> = vcsManager.getDirectoryMappings().map { it.directory }
}
