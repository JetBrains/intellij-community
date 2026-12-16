// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.ideaCommunityClassFileRules
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * The tests of `dist-installer check-class-files` run the shared cases of `community/build/class-file-rules/testdata/cases.json`.
 * These tests check only what the build scripts do before they start the tool.
 */
class DistInstallerChecksTest {
  @Test
  fun `a relative rule file is refused`(@TempDir root: Path) {
    assertThatThrownBy { checkClassFiles(tool = root.resolve("no-tool"), ruleFiles = listOf(Path.of("mnt")), root = root) }
      .isInstanceOf(ClassFileCheckError::class.java)
      .hasMessage("the rule file mnt is not an absolute path")
  }

  @Test
  fun `the IDEA Community rules are absolute paths below a home outside the working directory`(@TempDir home: Path) {
    val files = ideaCommunityClassFileRules(home)
    assertThat(files).containsExactly(
      home.resolve("build/class-file-rules/platform.json"),
      home.resolve("build/class-file-rules/idea-community.json"),
    )
    assertThat(Path.of("").toAbsolutePath()).isNotEqualTo(home)
  }

  @Test
  fun `a rule file reads into the rules`(@TempDir directory: Path) {
    val file = directory.resolve("rules.json")
    file.writeText("""{"versions": {"": "25", "lib/rt.jar": "1.8"}, "forbiddenSubPaths": ["license"]}""")

    val rules = ClassFileRules.read(file)
    assertThat(rules.versions).containsOnlyKeys("", "lib/rt.jar")
    assertThat(rules.forbiddenSubPaths).containsExactly("license")
  }
}
