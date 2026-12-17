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

  @Test
  fun `a passing JSON report decodes as passed`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 0,
      stdout = """{"ok":true,"command":"check-class-files","problems":[],"futureField":1}""",
      stderr = "",
    )
    assertThat(outcome).isEqualTo(DistInstallerOutcome.Passed)
  }

  @Test
  fun `a failing JSON report carries error message and problem list`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 1,
      stdout = """{"ok":false,"command":"check-class-files","error":"1 problems in the class files under /dist:\nA.class: bad","problems":["A.class: bad"]}""",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.message).isEqualTo("1 problems in the class files under /dist:\nA.class: bad")
    assertThat(failure.problems).containsExactly("A.class: bad")
  }

  @Test
  fun `a failing JSON report without class problems keeps errors empty`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 1,
      stdout = """{"ok":false,"command":"check-class-files","error":"the version rules match no class file: \"lib/x.jar\"","problems":[]}""",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.message).contains("match no class file")
    assertThat(failure.problems).isEmpty()
  }

  @Test
  fun `a legacy dist-installer error triggers fallback`() {
    assertThat(
      parseDistInstallerOutcome(
        command = "check-class-files",
        exitCode = 1,
        stdout = "",
        stderr = "ERROR: --out is required\nusage: dist-installer check-class-files",
      ),
    ).isEqualTo(DistInstallerOutcome.UnsupportedJsonFormat)

    assertThat(
      parseDistInstallerOutcome(
        command = "junk-files",
        exitCode = 1,
        stdout = "",
        stderr = "ERROR: unknown option: --format\nusage: dist-installer junk-files",
      ),
    ).isEqualTo(DistInstallerOutcome.UnsupportedJsonFormat)
  }

  @Test
  fun `a legacy failure output keeps class file problem lines`() {
    val output = """
      /dist: 2 problems in the class files under /dist
      lib/app.jar!/com/example/A.class: .class file has a forbidden sub-path: com/example/
      lib/app.jar!/com/example/B.class: class file version 69.0 > 65.0

    """.trimIndent()

    val failure = parseLegacyDistInstallerFailure(output)
    assertThat(failure.message).isEqualTo(output.trim())
    assertThat(failure.problems).containsExactly(
      "lib/app.jar!/com/example/A.class: .class file has a forbidden sub-path: com/example/",
      "lib/app.jar!/com/example/B.class: class file version 69.0 > 65.0",
    )
  }

  @Test
  fun `a legacy failure output without a class file header keeps problems empty`() {
    val failure = parseLegacyDistInstallerFailure("the version rules match no class file: \"lib/x.jar\"\n")
    assertThat(failure.message).isEqualTo("the version rules match no class file: \"lib/x.jar\"")
    assertThat(failure.problems).isEmpty()
  }

  @Test
  fun `malformed JSON stdout fails with exit code and stream diagnostics`() {
    val outcome = parseDistInstallerOutcome(
      command = "check-class-files",
      exitCode = 137,
      stdout = "wrapper: unexpected text output",
      stderr = "fatal: killed",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.problems).isEmpty()
    assertThat(failure.message)
      .contains("dist-installer check-class-files returned invalid JSON (exit code 137)")
      .contains("wrapper: unexpected text output")
      .contains("fatal: killed")
  }

  @Test
  fun `malformed JSON stdout with zero exit code still fails`() {
    val outcome = parseDistInstallerOutcome(
      command = "junk-files",
      exitCode = 0,
      stdout = "not-json",
      stderr = "",
    )
    assertThat(outcome).isInstanceOf(DistInstallerOutcome.Failed::class.java)
    val failure = (outcome as DistInstallerOutcome.Failed).failure
    assertThat(failure.problems).isEmpty()
    assertThat(failure.message)
      .contains("dist-installer junk-files returned invalid JSON (exit code 0)")
      .contains("not-json")
      .doesNotContain("stderr:")
  }
}
