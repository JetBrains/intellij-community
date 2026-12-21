// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.sh

import com.intellij.openapi.application.PathManager
import com.intellij.platform.pluginManager.testFramework.PluginManagerSpecVerifier
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.Timeout
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** Checks the specifications of `plugins/sh/spec`: their structure, targets, test links, Markdown links, and `@spec` backlinks. */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class ShSpecReferencesTest {
  @TestFactory
  fun `shell specifications have valid references`(): List<DynamicTest> {
    val communityRoot = Path.of(PathManager.getCommunityHomePath())
    val sh = communityRoot.resolve("plugins/sh")
    val violations = PluginManagerSpecVerifier(
      repositoryRoot = communityRoot,
      specRoot = sh.resolve("spec"),
      scanRoots = listOf(
        sh.resolve("core/src"),
        sh.resolve("core/tests"),
        sh.resolve("execution/src"),
        sh.resolve("terminal/src"),
        sh.resolve("terminal/frontend/src"),
        sh.resolve("terminal/frontend/tests"),
        sh.resolve("markdown/src"),
        communityRoot.resolve("plugins/markdown/test/src/org/intellij/plugins/markdown/extensions"),
        communityRoot.resolve("platform/execution-impl/src/com/intellij/execution/impl"),
        communityRoot.resolve("platform/lang-impl/testSources/com/intellij/execution/impl"),
      ),
      sectionRequirements = mapOf(
        "markdown-code-block-line-run-configuration.spec.md" to setOf(
          "Summary",
          "Scope",
          "Current Behavior",
          "Proposed Behavior",
          "Association Rules",
          "Run Configuration Lifecycle",
          "Open Questions",
        ),
        "air-chat-code-block-run-configuration.spec.md" to setOf(
          "Summary",
          "Scope",
          "Eligibility",
          "Shell",
          "Association Rules",
          "Name",
          "Run Configuration Lifecycle",
          "Modify Run Configuration Dialog",
          "Changes to Chat Blocks and Configurations",
        ),
        "markdown-code-block-run-configuration.spec.md" to setOf(
          "Summary",
          "Scope",
          "Eligibility",
          "Working Directory",
          "Terminal Tab",
          "Shell",
          "Association Rules",
          "Name",
          "Run Configuration Lifecycle",
          "Modify Run Configuration Dialog",
          "Changes to Files and Configurations",
          "Differences from the Design",
        ),
        "shell-file-run-configuration-association.spec.md" to setOf(
          "Summary",
          "Scope",
          "Eligibility",
          "Interpreter",
          "Association Rules",
          "Run Configuration Lifecycle",
          "Modify Run Configuration Dialog",
          "Changes to Files and Configurations",
        ),
        "shebang-file-run-configuration-association.spec.md" to setOf(
          "Summary",
          "Scope",
          "Eligibility",
          "Interpreter",
          "Association Rules",
          "Run Configuration Lifecycle",
          "Modify Run Configuration Dialog",
          "Changes to Files and Configurations",
          "Differences from the Design",
        ),
        "windows-batch-file-run-configuration.spec.md" to setOf(
          "Summary",
          "Scope",
          "Eligibility",
          "Interpreter",
          "Script Path and Script Options",
          "Environment and Working Directory",
          "Terminal Process",
          "Run Paths",
          "Errors",
          "Association Rules",
          "Run Configuration Lifecycle",
          "Modify Run Configuration Dialog",
          "Changes to Files and Configurations",
          "Known Limitations",
          "Open Questions",
        ),
        "shared-run-configuration.spec.md" to setOf(
          "Scope",
          "Edit Configurations",
          "Modify Run Configuration",
        ),
      ),
    ).validate()

    return violations.asDynamicTests()
  }
}

private fun List<String>.asDynamicTests(): List<DynamicTest> {
  if (isEmpty()) return listOf(dynamicTest("all specification references are valid") {})
  return map { violation -> dynamicTest(violation) { throw AssertionError(violation) } }
}
