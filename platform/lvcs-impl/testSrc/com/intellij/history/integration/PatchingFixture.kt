// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.history.integration

import com.intellij.history.integration.IntegrationFixture.Companion.createChildData
import com.intellij.history.integration.IntegrationFixture.Companion.setFileText
import com.intellij.openapi.diff.impl.patch.FilePatch
import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.diff.impl.patch.formove.PatchApplier
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.EdtTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import java.nio.file.Path

/**
 * Creates the fixture of the tests that write a patch to [PatchingFixture.patchFilePath] and apply it to the root of [integrationFixture].
 */
@TestOnly
fun patchingFixture(integrationFixture: TestFixture<IntegrationFixture>): TestFixture<PatchingFixture> = testFixture("patching") {
  initialized(PatchingFixture(integrationFixture.init())) {}
}

/**
 * The patch file and the patch helpers of a test. Create it with [patchingFixture].
 */
@TestOnly
class PatchingFixture internal constructor(private val integration: IntegrationFixture) {
  /**
   * The path of the patch file in the temp root of the test.
   */
  val patchFilePath: Path = integration.newTempPath("f.patch")

  fun clearRoot() {
    for (f in integration.root.children) {
      VfsTestUtil.deleteFile(f)
    }
  }

  @Throws(Exception::class)
  fun applyPatch() {
    val reader = PatchReader(patchFilePath)
    val patches = ArrayList<FilePatch>(reader.readTextPatches())
    EdtTestUtil.runInEdtAndWait<RuntimeException> { PatchApplier(integration.project, integration.root, patches, null, null).execute() }
  }

  companion object {
    @JvmStatic
    fun createChildDataWithContent(dir: VirtualFile, name: String) {
      createChildData(dir, name)
      val file = dir.findChild(name)
      setFileText(file!!, "some content")
    }

    @JvmStatic
    fun createChildDataWithoutContent(dir: VirtualFile, name: String) {
      createChildData(dir, name)
      dir.findChild(name)
    }
  }
}
