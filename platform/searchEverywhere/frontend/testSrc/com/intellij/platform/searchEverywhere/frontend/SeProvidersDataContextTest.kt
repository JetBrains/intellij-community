// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend

import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.platform.searchEverywhere.SeItemData
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeItemsProviderFactory
import com.intellij.platform.searchEverywhere.SeParams
import com.intellij.platform.searchEverywhere.SePreviewInfo
import com.intellij.platform.searchEverywhere.SeResultEvent
import com.intellij.platform.searchEverywhere.SeSession
import com.intellij.platform.searchEverywhere.frontend.resultsProcessing.DataContextWithRpcId
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Each provider factory of the popup gets the data context of the event that opens the popup, not [DataContextWithRpcId].
 *
 * In the monolith, the frontend and the backend both create the providers of the popup.
 * The only tab of the popup sends no request to the backend.
 * So the request of the adapted tabs makes the backend create its providers.
 */
@TestApplication
class SeProvidersDataContextTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `the providers of the frontend and the backend get the data context of the event`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    val project = projectFixture.get()
    val factory = RecordingFactory()
    ExtensionTestUtil.addExtensions(SeItemsProviderFactory.EP_NAME, listOf(factory), disposable)
    ExtensionTestUtil.maskExtensions(SeTabFactory.EP_NAME, listOf(TestTabFactory()), disposable)
    val dataContext = SimpleDataContext.getProjectContext(project)
    val service = SeFrontendService.getInstance(project)

    withContext(Dispatchers.EDT) {
      service.show(TAB_ID, null, AnActionEvent.createEvent(dataContext, null, "", ActionUiKind.NONE, null))
    }
    try {
      assertSame(dataContext, factory.nextDataContext(), "the providers of the frontend get the data context of the event")
      assertSame(dataContext, factory.nextDataContext(), "the providers of the backend get the data context of the event")
    }
    finally {
      waitUntil("The Search Everywhere popup did not open") {
        withContext(Dispatchers.EDT) { service.getCurrentlyShownPopupInstance() } != null
      }
      withContext(Dispatchers.EDT) { service.getCurrentlyShownPopupInstance()?.closePopup() }
      waitUntil("The Search Everywhere popup did not close") { !service.isShown() }
    }
  }

  private class RecordingFactory : SeItemsProviderFactory {
    private val dataContexts = Channel<DataContext>(Channel.UNLIMITED)

    override val id: String get() = "SeProvidersDataContextTest"

    /** The data context of the next provider creation, or `null` when no provider creation comes in 20 seconds. */
    suspend fun nextDataContext(): DataContext? = withTimeoutOrNull(20.seconds) { dataContexts.receive() }

    override suspend fun getItemsProvider(project: Project?, dataContext: DataContext): SeItemsProvider? {
      dataContexts.trySend(dataContext)
      return null
    }
  }

  private class TestTabFactory : SeTabFactory {
    override val id: String get() = TAB_ID

    override suspend fun getTab(
      scope: CoroutineScope,
      project: Project?,
      session: SeSession,
      initEvent: AnActionEvent,
      registerShortcut: (AnAction) -> Unit,
    ): SeTab = TestTab()
  }

  private class TestTab : SeTab {
    override val name: String get() = TAB_ID
    override val id: String get() = TAB_ID
    override val priority: Int get() = 0

    override fun getItems(params: SeParams): Flow<SeResultEvent> = emptyFlow()
    override suspend fun getFilterEditor(): SeFilterEditor? = null
    override suspend fun itemSelected(item: SeItemData, modifiers: Int, searchText: String): Boolean = false
    override suspend fun canBeShownInFindResults(): Boolean = false
    override suspend fun performExtendedAction(item: SeItemData): Boolean = false
    override suspend fun isPreviewEnabled(): Boolean = false
    override suspend fun getPreviewInfo(itemData: SeItemData): SePreviewInfo? = null
    override suspend fun isExtendedInfoEnabled(): Boolean = false
    override suspend fun isCommandsSupported(): Boolean = false
    override fun dispose() {}
  }
}

private const val TAB_ID = "SeProvidersDataContextTest"
