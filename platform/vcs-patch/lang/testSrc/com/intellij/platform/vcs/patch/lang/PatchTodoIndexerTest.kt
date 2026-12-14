// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.psi.impl.cache.impl.id.PlatformIdTableBuilding
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.indexing.FileContentImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class PatchTodoIndexerTest {
  @Test
  fun todoInHunkCodeGivesNoIndexEntry() {
    val text = """
      diff --git a/A.java b/A.java
      --- a/A.java
      +++ b/A.java
      @@ -1,1 +1,2 @@
       class A {}
      +// TODO remove A
    """.trimIndent() + "\n"
    val file = LightVirtualFile("change.patch", PatchFileType.INSTANCE, text)
    val indexer = PlatformIdTableBuilding.getTodoIndexer(PatchFileType.INSTANCE)
    assertThat(indexer).isNotNull()
    val entries = runReadActionBlocking { indexer!!.map(FileContentImpl.createByText(file, text, null)) }
    assertThat(entries).isEmpty()
  }
}
