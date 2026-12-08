// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs.roots

import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

// IJPL-263161: a registered mapping that VcsRootChecker.validateRoot(Project, VirtualFile) rejects
// (e.g. one that points outside the project's own Eel target) must not resolve to any VCS,
// so the Commit panel never attempts a VCS operation on it.
@TestApplication
class NewMappingsValidateRootTest {
  private val fixture = vcsRootContextFixture()
  private val context: VcsRootTestContext get() = fixture.get()

  @Test
  fun `test valid mapping resolves to its vcs`(): Unit = with(context) {
    val root = createMockRoot("repo")
    vcsManager.setDirectoryMapping(root.path, vcs.name)
    assertThat(vcsManager.getVcsFor(root)).isEqualTo(vcs)
  }

  @Test
  fun `test mapping rejected by validateRoot resolves to no vcs`(): Unit = with(context) {
    val root = createMockRoot("repo")
    rootChecker.setInvalid(root)
    vcsManager.setDirectoryMapping(root.path, vcs.name)
    assertThat(vcsManager.getVcsFor(root)).isNull()
  }

  private fun VcsRootTestContext.createMockRoot(name: String) =
    VfsTestUtil.createDir(projectRoot, name).also { VfsTestUtil.createDir(it, DOT_MOCK) }
}
