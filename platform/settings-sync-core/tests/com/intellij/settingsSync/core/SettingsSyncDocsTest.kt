// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.settingsSync.core

import com.intellij.platform.settings.v2.docs.AdrChainChecker
import com.intellij.platform.settings.v2.docs.AdrIdChecker
import com.intellij.platform.settings.v2.docs.DocLinkChecker
import com.intellij.platform.settings.v2.docs.DocProblem
import com.intellij.platform.settings.v2.docs.ProposedAdrChecker
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.IdeaTestExecutionPolicy
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Path

/** Checks the Settings Sync core docs and ADRs with the settings v2 documentation checkers. */
class SettingsSyncDocsTest {
  private val repositoryRoot = Path.of(IdeaTestExecutionPolicy.getHomePathWithPolicy()).normalize()
  private val featureRoot = Path.of(PlatformTestUtil.getCommunityPath(), "platform", "settings-sync-core").normalize()
  private val adrDir = featureRoot.resolve(DocLinkChecker.ADR_DIR)

  @Test
  fun `every link between the spec, ADRs and sources resolves`() {
    val checker = DocLinkChecker(
      featureRoot = featureRoot,
      checkedRoot = repositoryRoot,
      sourceRoots = listOf(featureRoot),
      extraMarkdown = listOf(featureRoot.resolve(AGENTS_FILE)),
    )
    assertNoProblems(checker.findProblems())
  }

  @Test
  fun `no ADR chain is longer than the limit`() {
    assertNoProblems(AdrChainChecker(adrDir, MAX_ADR_CHAIN_LENGTH).findProblems())
  }

  @Test
  fun `each ADR file name starts with an ADR id`() {
    assertNoProblems(AdrIdChecker(adrDir, LAST_ADR_NUMBER).shapeProblems())
  }

  @Test
  fun `no ADR takes a number above the last number`() {
    assertNoProblems(AdrIdChecker(adrDir, LAST_ADR_NUMBER).newNumberProblems())
  }

  @Test
  fun `each ADR id belongs to one ADR file or one fold entry`() {
    assertNoProblems(AdrIdChecker(adrDir, LAST_ADR_NUMBER).duplicateProblems())
  }

  @Test
  fun `each time-based ADR id matches the title and the date of its ADR`() {
    assertNoProblems(AdrIdChecker(adrDir, LAST_ADR_NUMBER).recordProblems())
  }

  @Test
  fun `no ADR is Proposed`() {
    assertNoProblems(ProposedAdrChecker(adrDir).findProblems())
  }

  private fun assertNoProblems(problems: List<DocProblem>) {
    assertTrue(problems.isEmpty()) { "${problems.size} problems:\n" + problems.joinToString("\n") }
  }

  private companion object {
    const val MAX_ADR_CHAIN_LENGTH = 2
    const val LAST_ADR_NUMBER = 0
    const val AGENTS_FILE = "AGENTS.md"
  }
}
