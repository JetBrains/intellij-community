// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
class UsagesCountManagerBaseTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val currentFile by sourceRootFixture.psiFileFixture("Current.txt", "member")

  @Test
  fun `local count searches only the current file`(): Unit = timeoutRunBlocking {
    val configuration = RecordingConfiguration()
    countUsages(configuration, key = "member")
    val localScope = configuration.scopes.filterIsInstance<LocalSearchScope>().single()
    assertEquals(listOf(currentFile), localScope.scope.toList())
  }

  private suspend fun countUsages(configuration: RecordingConfiguration, key: String?) {
    val manager = TestUsagesCountManager(project, configuration, key)
    Disposer.register(project, manager)
    readActionBlocking {
      manager.countMemberUsages(currentFile, "member")
    }
  }
}

private class TestUsagesCountManager(
  project: Project,
  configuration: UsageCounterConfigurationBase<String>,
  private val key: String?,
) : UsagesCountManagerBase<String>(project, configuration) {
  override fun findSupers(member: String): List<String> = listOf(member)

  override fun getKey(member: String): String? = key
}

private class RecordingConfiguration : UsageCounterConfigurationBase<String> {
  val scopes: ConcurrentLinkedQueue<SearchScope> = ConcurrentLinkedQueue()

  override fun countUsages(file: PsiFile, members: List<String>, scope: SearchScope): Int {
    scopes.add(scope)
    return 0
  }
}
