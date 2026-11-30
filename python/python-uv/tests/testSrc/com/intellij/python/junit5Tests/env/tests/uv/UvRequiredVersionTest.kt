// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.uv

import com.intellij.python.uv.backend.meetsRequiredUvVersion
import com.intellij.python.uv.backend.requiredUvVersion
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * The `required-version` of uv that a project asks for, and whether a uv version meets it (PY-94489). The uv node uses
 * it to offer an update of uv when uv refuses to run in the project. It reads the settings of the project, so it does
 * not depend on the text of an error of uv.
 */
@TestApplication
class UvRequiredVersionTest {
  @Test
  fun `pyproject toml gives the required version`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    dir.resolve("pyproject.toml").writeText("[project]\nname = \"p\"\n\n[tool.uv]\nrequired-version = \">=0.13.4\"\n")

    assertThat(requiredUvVersion(dir)).isEqualTo(">=0.13.4")
  }

  @Test
  fun `uv toml wins over pyproject toml`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    dir.resolve("pyproject.toml").writeText("[project]\nname = \"p\"\n\n[tool.uv]\nrequired-version = \">=0.13.4\"\n")
    dir.resolve("uv.toml").writeText("required-version = \">=0.14\"\n")

    assertThat(requiredUvVersion(dir))
      .describedAs("uv reads `uv.toml` first when a directory has both files")
      .isEqualTo(">=0.14")
  }

  @Test
  fun `a project that asks for no version has none`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    dir.resolve("pyproject.toml").writeText("[project]\nname = \"p\"\n")

    assertThat(requiredUvVersion(dir)).isNull()
  }

  @Test
  fun `an older uv does not meet the constraint`() {
    assertThat(meetsRequiredUvVersion(">=0.13.4", "0.12.18")).isFalse()
  }

  @Test
  fun `a uv of the asked version meets the constraint`() {
    assertThat(meetsRequiredUvVersion(">=0.13.4", "0.13.4")).isTrue()
    assertThat(meetsRequiredUvVersion("==0.12.*", "0.12.18")).isTrue()
  }

  @Test
  fun `a constraint that does not parse gives no answer`() {
    assertThat(meetsRequiredUvVersion("not a version", "0.12.18"))
      .describedAs("no answer means no update offer, rather than a wrong one")
      .isNull()
  }
}
