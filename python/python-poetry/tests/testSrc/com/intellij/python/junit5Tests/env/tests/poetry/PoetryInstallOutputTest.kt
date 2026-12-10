// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.env.tests.poetry

import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.poetry.parsePoetryInstallDryRun
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.tuple
import org.junit.jupiter.api.Test

@TestApplication
@Subsystems.PackagingRequirements
@Layers.Functional
class PoetryInstallOutputTest {
  @Test // junit5-skill
  fun `package operations do not depend on indentation`() {
    val output = """
      - Installing fresh (3.0)
        - Installing present (1.0): Skipped for the following reason: Already installed
      ${'\t'}- Updating updated (1.0 -> 2.0)
        - Downgrading downgraded (4.0 -> 3.0)
        - Skipping skipped (5.0): Already installed
    """.trimIndent()

    val (packages, requirements) = parsePoetryInstallDryRun(output)

    assertThat(packages).extracting({ it.name }, { it.version })
      .containsExactly(tuple("present", "1.0"), tuple("updated", "1.0"), tuple("downgraded", "4.0"), tuple("skipped", "5.0"))
    assertThat(requirements.map { it.presentableText })
      .containsExactly("fresh==3.0", "present==1.0", "updated==2.0", "downgraded==3.0", "skipped==5.0")
  }

  @Test // junit5-skill
  fun `package operations accept the bullet of Poetry before 1_8`() {
    val output = """
        • Installing fresh (3.0)
        • Updating updated (1.0 -> 2.0)
        • Skipping skipped (5.0): Already installed
    """.trimIndent()

    val (packages, requirements) = parsePoetryInstallDryRun(output)

    assertThat(packages).extracting({ it.name }, { it.version })
      .containsExactly(tuple("updated", "1.0"), tuple("skipped", "5.0"))
    assertThat(requirements.map { it.presentableText }).containsExactly("fresh==3.0", "updated==2.0", "skipped==5.0")
  }

  @Test // junit5-skill
  fun `a version change without an arrow requires the installed version`() {
    val output = """
        - Updating updated (1.0)
        - Downgrading downgraded (4.0)
    """.trimIndent()

    val (packages, requirements) = parsePoetryInstallDryRun(output)

    assertThat(packages).extracting({ it.name }, { it.version })
      .containsExactly(tuple("updated", "1.0"), tuple("downgraded", "4.0"))
    assertThat(requirements.map { it.presentableText }).containsExactly("updated==1.0", "downgraded==4.0")
  }

  @Test // junit5-skill
  fun `non-operation lines do not become packages`() {
    val output = """
      Resolving dependencies... (0.2s)
      Package operations: 1 install, 0 updates, 0 removals
      Notice: using the active environment (project)
        - Removing obsolete (1.0)
        - Installing unused (1.0): Skipped for the following reason: Not required
        - Updating incomplete (1.0 ->)
        - Installing valid (2.0)
    """.trimIndent()

    val (packages, requirements) = parsePoetryInstallDryRun(output)

    assertThat(packages).isEmpty()
    assertThat(requirements.map { it.presentableText }).containsExactly("valid==2.0")
  }

  @Test // junit5-skill
  fun `package sources do not become part of the version`() {
    val output = """
        - Installing local-package (1.0 /tmp/work (local)/package)
        - Updating git-package (1.0 abc1234 -> 2.0 def5678)
    """.trimIndent()

    val (packages, requirements) = parsePoetryInstallDryRun(output)

    assertThat(packages).extracting({ it.name }, { it.version }).containsExactly(tuple("git-package", "1.0"))
    assertThat(requirements.map { it.presentableText }).containsExactly("local-package==1.0", "git-package==2.0")
  }
}
