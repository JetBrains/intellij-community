// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.shared.highlighting.fence

import com.intellij.openapi.util.TextRange
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class PatchFenceFrameTest {
  @Test
  fun frameCoversTheHunkLinesWithoutTheHeaderAndTheLastLineBreak() {
    val text = "--- a/x\n+++ b/x\n@@ -1,2 +1,2 @@\n a\n-b\n+c\n"
    val range = hunkLines(TextRange(text.indexOf("@@"), text.length), text)!!
    assertThat(range.substring(text)).isEqualTo(" a\n-b\n+c")
  }

  @Test
  fun crLfLineBreakAtTheEndIsLeftOut() {
    val text = "@@ -1 +1 @@\r\n-a\r\n+b\r\n"
    assertThat(hunkLines(TextRange(0, text.length), text)!!.substring(text)).isEqualTo("-a\r\n+b")
  }

  @Test
  fun hunkWithOnlyAHeaderHasNoFrame() {
    assertThat(hunkLines(TextRange(0, 11), "@@ -1 +1 @@")).isNull()
    assertThat(hunkLines(TextRange(0, 12), "@@ -1 +1 @@\n")).isNull()
  }
}
