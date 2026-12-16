// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh.run

// @spec plugins/sh/spec/air-chat-code-block-run-configuration.spec.md

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class ShCommandTitleUtilTest {
  @Test
  fun `a short line gives its words`() {
    assertThat(ShCommandTitleUtil.getTitle("  npm   test  ")).isEqualTo("npm test")
  }

  @Test
  fun `a long line stops before the first word that does not fit`() {
    assertThat(ShCommandTitleUtil.getTitle("./gradlew test --tests MyTest")).isEqualTo("./gradlew test…")
  }

  @Test
  fun `a long first word gives its first characters`() {
    assertThat(ShCommandTitleUtil.getTitle("/Users/me/project/scripts/build.sh")).isEqualTo("/Users/me/project/sc…")
  }

  @Test
  fun `a non-empty line after the first line does not change the title`() {
    assertThat(ShCommandTitleUtil.getTitle("\n  npm install\n\nnpm test\n")).isEqualTo("npm install")
  }

  @Test
  fun `blank lines after the first line add nothing`() {
    assertThat(ShCommandTitleUtil.getTitle("npm test\n  \n")).isEqualTo("npm test")
  }

  @Test
  fun `a cut line followed by more lines ends with one ellipsis`() {
    assertThat(ShCommandTitleUtil.getTitle("./gradlew test --tests MyTest\necho done")).isEqualTo("./gradlew test…")
  }

  @Test
  fun `a comment on the first line gives the title`() {
    assertThat(ShCommandTitleUtil.getTitle("# Build the app\nmake")).isEqualTo("# Build the app")
  }

  @Test
  fun `a blank command gives the fallback title`() {
    assertThat(ShCommandTitleUtil.getTitle(" \n ")).isEqualTo("RunMarkdown")
  }
}
