// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.search

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.platform.searchEverywhere.SeItem
import com.intellij.platform.searchEverywhere.testFramework.SeProvidersTestFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.util.PsiAwareObject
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
import org.jetbrains.yaml.psi.YAMLKeyValue
import org.jetbrains.yaml.psi.YAMLPsiElement
import org.jetbrains.yaml.searchEverywhere.SeYAMLKeysProvider
import org.jetbrains.yaml.searchEverywhere.SeYAMLKeysProviderIdUtils.YAML_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/**
 * A Search Everywhere session finds the keys of `test.yml` with [SeYAMLKeysProvider] for each request of `requests.txt`.
 * `result.txt` lists the keys that it must find.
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
  fun search(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val requests = configure()
    val providers = SeProvidersTestFixture.create(project, disposable)

    PlatformTestUtil.assertSameLinesWithFile(testDataPath + "result.txt", collectSearchResults(providers, requests))
  }

  @Test
  fun dumbModeFindsNothing(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val requests = configure()
    val providers = SeProvidersTestFixture.create(project, disposable)

    val dumbTask = DumbModeTestUtils.startEternalDumbModeTask(project)
    try {
      assertEquals(requests.joinToString("") { requestHeader(it) }, collectSearchResults(providers, requests))
    }
    finally {
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, dumbTask)
    }
  }

  @Test
  fun theSessionUsesTheProviderAndNoAdaptedLegacyContributor(): Unit = timeoutRunBlocking {
    val providers = SeProvidersTestFixture.create(project, disposable)

    assertInstanceOf(SeYAMLKeysProvider::class.java, providers.getProvider(YAML_ID, isAllTab = true))
  }

  @Test
  fun theFindToolWindowGetsTheKeyElementOfAnItem(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    configure()
    val providers = SeProvidersTestFixture.create(project, disposable)
    assertTrue(providers.getProvider(YAML_ID, isAllTab = true).canBeShownInFindResults())

    val keys = search(providers, "hello").map { assertInstanceOf(PsiAwareObject::class.java, it.rawObject) }
    assertEquals(listOf("ahotherKey.hello", "hello", "hello.bugaga", "hello.world", "hello.www"), keys.map { fullNameOf(it) }.sorted())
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
   * The provider selects each result, and the key at the caret gives the full name.
   */
  private suspend fun collectSearchResults(providers: SeProvidersTestFixture, requests: List<String>): String {
    val provider = providers.getProvider(YAML_ID, isAllTab = true)
    val builder = StringBuilder()
    for (request in requests) {
      builder.append(requestHeader(request))
      val items = search(providers, request)
      assertEquals(items.map { it.rawObject }, search(providers, request).map { it.rawObject }, "the second search finds the same keys")
      for (item in items) {
        assertTrue(provider.itemSelected(item, modifiers = 0, searchText = request), "the provider selects the item")
        val fullName = withContext(Dispatchers.EDT) {
          YAMLUtil.getConfigFullName(assertInstanceOf(YAMLPsiElement::class.java, myFixture.elementAtCaret))
        }
        builder.append(fullName).append('\n')
      }
    }
    return builder.toString()
  }

  private suspend fun search(providers: SeProvidersTestFixture, request: String): List<SeItem> =
    providers.search(YAML_ID, request, isAllTab = true)

  /** Returns the full name of the key-value pair of the element that [key] finds, as the Find tool window gets it. */
  private suspend fun fullNameOf(key: PsiAwareObject): String = readAction {
    val keyValue = PsiTreeUtil.getParentOfType(key.findElement(project), YAMLKeyValue::class.java, false)
    YAMLUtil.getConfigFullName(assertInstanceOf(YAMLKeyValue::class.java, keyValue, "an item gives no key element"))
  }

  private fun requestHeader(request: String): String = "--- $request ---\n"
}
