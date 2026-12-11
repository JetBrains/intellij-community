// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.codeVision

import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.SearchScope
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.fixture.virtualFileFixture
import com.intellij.util.indexing.FakeFileTypeTestUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentLinkedQueue

@TestApplication
class UsagesCountManagerBaseTest {
  private val projectFixture = projectFixture()
  private val project by projectFixture
  private val sourceRootFixture = projectFixture.moduleFixture().sourceRootFixture()
  private val currentFile by sourceRootFixture.psiFileFixture("Current.txt", "member")
  private val otherFile by sourceRootFixture.virtualFileFixture("Other.txt", "member")
  private val markdownFile by sourceRootFixture.virtualFileFixture("Notes.md", "member")
  private val unloadedModule by projectFixture.moduleFixture("unloaded")

  @Suppress("unused")
  private val markdownFileType by testFixture("Markdown file type") {
    val project = projectFixture.init()
    val disposable = Disposer.newDisposable()
    FakeFileTypeTestUtil.registerFakeFileType("Markdown", "md", disposable)
    initialized(Unit) {
      Disposer.dispose(disposable)
      IndexingTestUtil.suspendUntilIndexesAreReady(project)
    }
  }

  @Test
  fun `external count skips the current file and Markdown files`(): Unit = timeoutRunBlocking {
    val configuration = RecordingConfiguration()
    countUsages(configuration, key = "member")
    val externalScope = configuration.scopes.filterIsInstance<GlobalSearchScope>().single()
    readAction {
      assertTrue(externalScope.contains(otherFile))
      assertFalse(externalScope.contains(currentFile.virtualFile))
      assertFalse(externalScope.contains(markdownFile))
    }
  }

  @Test
  fun `external scope has no unloaded modules`(): Unit = timeoutRunBlocking {
    val moduleManager = ModuleManager.getInstance(project)
    val unloadedModuleName = unloadedModule.name
    moduleManager.setUnloadedModules(listOf(unloadedModuleName))
    assertEquals(listOf(unloadedModuleName), moduleManager.unloadedModuleDescriptions.map { it.name })
    val configuration = RecordingConfiguration()
    countUsages(configuration, key = "member")
    val externalScope = configuration.scopes.filterIsInstance<GlobalSearchScope>().single()
    val unloadedModules = readAction { externalScope.unloadedModulesBelongingToScope }
    assertEquals(emptyList<String>(), unloadedModules.map { it.name })
  }

  @Test
  fun `external count survives a GC`(): Unit = timeoutRunBlocking {
    val configuration = RecordingConfiguration()
    val manager = createManager(configuration, key = "member")
    countUsages(manager)
    runGc()
    countUsages(manager)
    assertEquals(1, configuration.scopes.filterIsInstance<GlobalSearchScope>().size)
  }

  @Test
  fun `local count searches only the current file`(): Unit = timeoutRunBlocking {
    val configuration = RecordingConfiguration()
    countUsages(configuration, key = "member")
    val localScope = configuration.scopes.filterIsInstance<LocalSearchScope>().single()
    assertEquals(listOf(currentFile), localScope.scope.toList())
  }

  @Test
  fun `count of a member without a key skips Markdown files`(): Unit = timeoutRunBlocking {
    val configuration = RecordingConfiguration()
    countUsages(configuration, key = null)
    val scope = configuration.scopes.single()
    readAction {
      assertTrue(scope.contains(currentFile.virtualFile))
      assertTrue(scope.contains(otherFile))
      assertFalse(scope.contains(markdownFile))
    }
  }

  private suspend fun countUsages(configuration: RecordingConfiguration, key: String?) {
    countUsages(createManager(configuration, key))
  }

  private fun createManager(configuration: RecordingConfiguration, key: String?): TestUsagesCountManager {
    val manager = TestUsagesCountManager(project, configuration, key)
    Disposer.register(project, manager)
    return manager
  }

  private suspend fun countUsages(manager: TestUsagesCountManager) {
    readActionBlocking {
      manager.countMemberUsages(currentFile, "member")
    }
  }

  /**
   * Runs a GC that clears weak references, but not recently used soft references.
   */
  private fun runGc() {
    val probe = WeakReference(Any())
    repeat(100) {
      if (probe.get() == null) {
        return
      }
      System.gc()
    }
    error("A GC did not clear the weak probe")
  }
}

private class TestUsagesCountManager(
  project: Project,
  configuration: UsageCounterConfigurationBase<String>,
  private val key: String?,
) : UsagesCountManagerBase<String>(project, configuration) {
  override fun findSupers(member: String): List<String> = listOf(member)

  override fun getKey(member: String): String? = key?.let { String(it.toCharArray()) } // a new string, as the Java key is
}

private class RecordingConfiguration : UsageCounterConfigurationBase<String> {
  val scopes: ConcurrentLinkedQueue<SearchScope> = ConcurrentLinkedQueue()

  override fun countUsages(file: PsiFile, members: List<String>, scope: SearchScope): Int {
    scopes.add(scope)
    return 0
  }
}
