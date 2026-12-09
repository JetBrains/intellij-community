// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.searcheverywhere

import com.intellij.ide.actions.searcheverywhere.PSIPresentationBgRendererWrapper
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributor
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereFeature
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereManagerImpl
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereUI
import com.intellij.ide.util.gotoByName.GotoActionModel
import com.intellij.openapi.application.EDT
import com.intellij.java.navigation.ChooseByNameTestUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.PsiElement
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertTrue

private const val SEARCH_TIMEOUT_MS = 50_000L

/**
 * Runs a Search Everywhere search in the "All" tab of the project of a [CodeInsightTestFixture].
 * Each search turns off the registry keys of [SearchEverywhereFeature] for the test.
 */
@TestOnly
object KotlinSearchEverywhereTestUtil {
    /**
     * Searches [pattern] and gives the PSI elements of the found items to [action], on the EDT.
     */
    suspend fun findPsiByPattern(fixture: CodeInsightTestFixture, pattern: String, action: (List<PsiElement>) -> Unit) {
        findByPattern(fixture, pattern) {
            action(it.mapNotNull(PSIPresentationBgRendererWrapper::toPsi))
        }
    }

    /**
     * Searches [pattern] and gives the found items to [action], on the EDT. The search UI needs the EDT.
     */
    suspend fun findByPattern(fixture: CodeInsightTestFixture, pattern: String, action: (List<Any>) -> Unit) {
        disableSearchEverywhereFeatures(fixture)
        val project = fixture.project
        withContext(Dispatchers.EDT) {
            val disposable = Disposer.newDisposable("ui disposer")
            try {
                val event = ChooseByNameTestUtil.createEvent(project)
                val ui = SearchEverywhereUI(
                    project,
                    SearchEverywhereContributor.EP_NAME.extensionList.map {
                        val contributor = it.createContributor(event)
                        Disposer.register(disposable, contributor)
                        contributor
                    }
                )

                Disposer.register(disposable, ui)

                ui.switchToTab(SearchEverywhereManagerImpl.ALL_CONTRIBUTORS_GROUP_ID)
                val future = ui.findElementsForPattern(pattern)
                action(
                    PlatformTestUtil.waitForFuture(future, SEARCH_TIMEOUT_MS)
                )
            } finally {
                Disposer.dispose(disposable)
            }
        }
    }

    /**
     * Configures the Kotlin file `TestFile.kt` with [text], searches [pattern], and checks that the found actions contain [expected].
     */
    suspend fun configureAndCheckActions(fixture: CodeInsightTestFixture, text: String, expected: List<String>, pattern: String) {
        disableSearchEverywhereFeatures(fixture)
        fixture.configureByText("TestFile.kt", text)
        findByPattern(fixture, pattern) { elements ->
            val actions = elements.filterIsInstance<GotoActionModel.MatchedValue>()
                .map { it.value }
                .filterIsInstance<GotoActionModel.ActionWrapper>()

            val presentationTexts = actions.map { it.presentation.text }
            assertTrue(presentationTexts.containsAll(expected)) { "$presentationTexts does not contain $expected" }
        }
    }

    private fun disableSearchEverywhereFeatures(fixture: CodeInsightTestFixture) {
        SearchEverywhereFeature.allRegistryKeys.forEach { Registry.get(it).setValue("false", fixture.testRootDisposable) }
    }
}
