// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.search

import com.intellij.ide.actions.searcheverywhere.PSIPresentationBgRendererWrapper
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SeSessionImpl
import com.intellij.platform.searchEverywhere.backend.providers.navigation.SeNavigationItem
import com.intellij.platform.searchEverywhere.providers.SeEverywhereFilterImpl
import com.intellij.platform.searchEverywhere.providers.SeProvidersHolder
import com.intellij.platform.searchEverywhere.toProviderId
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.yaml.YAMLUtil
import org.jetbrains.yaml.navigation.YAMLKeyNavigationItem
import org.jetbrains.yaml.psi.YAMLKeyValue
import org.jetbrains.yaml.psi.YAMLPsiElement
import org.jetbrains.yaml.searchEverywhere.SeYAMLKeysProvider
import org.jetbrains.yaml.searchEverywhere.SeYAMLKeysProviderIdUtils
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

/**
 * [SeYAMLKeysProvider] finds the keys of `test.yml` for each request of `requests.txt`, and `result.txt` lists the keys it must find.
 */
@TestApplication
class YAMLSearchEverywhereTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val testDataPath: String = PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/search/data/"
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project: Project get() = myFixture.project

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun search() = timeoutRunBlocking(timeout = 30.seconds) {
    val requests = configure()

    PlatformTestUtil.assertSameLinesWithFile(testDataPath + "result.txt", collectSearchResults(requests))
  }

  @Test
  fun dumbModeFindsNothing() = timeoutRunBlocking(timeout = 30.seconds) {
    val requests = configure()

    val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
    try {
      assertEquals(requests.joinToString("") { requestHeader(it) }, collectSearchResults(requests))
    }
    finally {
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask)
    }
  }

  @Test
  fun theNewSearchEverywhereUsesTheProviderAndNoLegacyContributor() = timeoutRunBlocking {
    val initEvent = AnActionEvent.createEvent(SimpleDataContext.getProjectContext(project), null, "", ActionUiKind.NONE, null)
    val holder = SeProvidersHolder.initialize(initEvent, project, SeSessionImpl(UUID.randomUUID().toString()), "Test", true)
    Disposer.register(disposable, holder)

    val providerId = SeYAMLKeysProviderIdUtils.YAML_ID.toProviderId()
    assertInstanceOf(SeYAMLKeysProvider::class.java, holder.get(providerId, isAllTab = true)?.provider)
    assertFalse(providerId in holder.legacyContributors.allTab, "the new Search Everywhere must not create the legacy contributor")
  }

  @Test
  fun theFindToolWindowGetsTheKeyElementOfAnItem() = timeoutRunBlocking(timeout = 30.seconds) {
    configure()

    val items = search("hello")
    assertEquals(listOf("ahotherKey.hello", "hello", "hello.bugaga", "hello.world", "hello.www"), items.map { it.name }.sorted())
    for (item in items) {
      val fullName = readAction {
        val element = PSIPresentationBgRendererWrapper.toPsi(item, project)
        val keyValue = PsiTreeUtil.getParentOfType(element, YAMLKeyValue::class.java, false)
        YAMLUtil.getConfigFullName(assertInstanceOf(YAMLKeyValue::class.java, keyValue, "the item ${item.name} gives no key element"))
      }
      assertEquals(item.name, fullName)
    }
  }

  /** Opens `test.yml` in the editor, and returns the requests of `requests.txt`. */
  private suspend fun configure(): List<String> {
    withContext(Dispatchers.EDT) {
      myFixture.testDataPath = testDataPath
      myFixture.configureByFile("test.yml")
    }
    return FileUtil.loadLines(testDataPath + "requests.txt")
  }

  /**
   * Searches each request twice, and lists the full name of the key of each result under the header of its request.
   */
  private suspend fun collectSearchResults(requests: List<String>): String {
    val builder = StringBuilder()
    for (request in requests) {
      builder.append(requestHeader(request))
      val items = search(request)
      assertEquals(items, search(request), "the second search finds the same keys")
      for (item in items) {
        val fullName = withContext(Dispatchers.EDT) {
          item.navigate(true)
          val element = myFixture.elementAtCaret
          YAMLUtil.getConfigFullName(assertInstanceOf(YAMLPsiElement::class.java, element))
        }
        builder.append(fullName).append('\n')
      }
    }
    return builder.toString()
  }

  private suspend fun search(request: String): List<YAMLKeyNavigationItem> {
    val provider = SeYAMLKeysProvider(project)
    val filter = SeEverywhereFilterImpl(isAllTab = true, isEverywhere = false, disabledProviderIds = emptyList())
    val items = mutableListOf<YAMLKeyNavigationItem>()
    try {
      provider.collectItems(SeParams(request, filter.toState())) { item ->
        items.add((item as SeNavigationItem).rawObject as YAMLKeyNavigationItem)
        true
      }
    }
    finally {
      Disposer.dispose(provider)
    }
    return items
  }

  private fun requestHeader(request: String): String = "--- $request ---\n"
}
