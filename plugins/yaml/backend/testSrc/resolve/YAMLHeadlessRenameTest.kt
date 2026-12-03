// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.resolve

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.rename.HeadlessRenameProcessor
import com.intellij.refactoring.rename.HeadlessRenamePsiElementProcessor
import com.intellij.refactoring.rename.HeadlessRenameResult
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.yaml.psi.YAMLAnchor
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

@TestApplication
class YAMLHeadlessRenameTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun `test anchor is renamed with its aliases`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yml", "def: &cur val\nuse1: *cur\nuse2: *cur\n")
    val anchor = findAnchor("cur")
    assertInstanceOf(YAMLRenamePsiElementProcessor::class.java, readAction { HeadlessRenamePsiElementProcessor.processorOf(anchor) })

    val result = performRename(anchor, "zzz")

    assertInstanceOf(HeadlessRenameResult.Applied::class.java, result)
    myFixture.checkResult("def: &zzz val\nuse1: *zzz\nuse2: *zzz\n")
  }

  @Test
  fun `test anchor that hides an alias of a previous anchor is refused`(): Unit = timeoutRunBlocking {
    val text = "def1: &prev val1\ndef2: &cur val2\nuse1: *prev\nuse2: *cur\n"
    myFixture.configureByText("test.yml", text)

    val anchor = findAnchor("cur")
    val result = readAction { HeadlessRenameProcessor.analyze(myFixture.project, anchor, "prev") }

    val refused = assertInstanceOf(HeadlessRenameResult.Refused::class.java, result)
    assertFalse(refused.conflicts.isEmpty(), "a refusal must name its conflict")
    myFixture.checkResult(text)
  }

  @Test
  fun `test anchor whose alias a next anchor takes over is refused`(): Unit = timeoutRunBlocking {
    val text = "def1: &cur val1\nuse1: *cur\ndef2: &post val2\nuse2: *cur\n"
    myFixture.configureByText("test.yml", text)

    val anchor = findAnchor("cur")
    val result = readAction { HeadlessRenameProcessor.analyze(myFixture.project, anchor, "post") }

    val refused = assertInstanceOf(HeadlessRenameResult.Refused::class.java, result)
    assertFalse(refused.conflicts.isEmpty(), "a refusal must name its conflict")
    myFixture.checkResult(text)
  }

  private suspend fun findAnchor(name: String): YAMLAnchor = readAction {
    PsiTreeUtil.collectElementsOfType(myFixture.file, YAMLAnchor::class.java).single { it.name == name }
  }

  private suspend fun performRename(element: PsiElement, newName: String): HeadlessRenameResult {
    val planned = readAction { HeadlessRenameProcessor.analyze(myFixture.project, element, newName) }
    val plan = assertInstanceOf(HeadlessRenameResult.Planned::class.java, planned)
    return withContext(Dispatchers.EDT) { plan.plan.apply() }
  }
}
