// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.query

import com.intellij.concurrency.currentThreadContext
import com.intellij.concurrency.currentThreadContextOrNull
import com.intellij.concurrency.installThreadContext
import com.intellij.model.Symbol
import com.intellij.model.psi.PsiExternalReferenceHost
import com.intellij.openapi.application.ApplicationManager
import com.intellij.polySymbols.PolySymbolKind
import com.intellij.polySymbols.polySymbolsTestsDataPath
import com.intellij.polySymbols.references.PsiPolySymbolReferenceProviderListener
import com.intellij.testFramework.junit5.fixture.TestFixtures
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import kotlin.coroutines.CoroutineContext

/**
 * The listeners in this test install thread contexts with tokens, as the JavaScript listeners do.
 * The tokens must finish in the reverse order of the installation.
 */
@TestFixtures
class PolySymbolListenerDeliveryTest {

  private val mock by polySymbolsMockQueryExecutorFixture("$polySymbolsTestsDataPath/query/name")

  @Test
  fun testQueryInReferenceListenerGetsBeforeQueryInItsOwnFrame() {
    val events = mutableListOf<String>()
    val connection = ApplicationManager.getApplication().messageBus.connect(mock.disposable)
    connection.subscribe(PolySymbolQueryExecutorListener.TOPIC, object : PolySymbolQueryExecutorListener {
      override fun beforeQuery(queryParams: PolySymbolQueryParams, addAfterQueryAction: (Runnable) -> Unit) {
        if (currentThreadContextOrNull()?.get(QueryContext) != null) return
        events.add("install the query context")
        addAfterQueryAction(installContext(QueryContext()))
      }
    })
    connection.subscribe(PsiPolySymbolReferenceProviderListener.TOPIC, object : PsiPolySymbolReferenceProviderListener {
      override fun beforeProvideReferences(referenceHost: PsiExternalReferenceHost, targetSymbol: Symbol?, addAfterAction: (Runnable) -> Unit) {
        events.add("first listener: start a query")
        runQuery("first")
        events.add("first listener: end")
      }
    })
    connection.subscribe(PsiPolySymbolReferenceProviderListener.TOPIC, object : PsiPolySymbolReferenceProviderListener {
      override fun beforeProvideReferences(referenceHost: PsiExternalReferenceHost, targetSymbol: Symbol?, addAfterAction: (Runnable) -> Unit) {
        events.add("second listener: start a query")
        runQuery("second")
        events.add("second listener: install the engine context")
        addAfterAction(installContext(EngineContext()))
      }
    })
    val contextBefore = currentThreadContextOrNull()

    val afterActions = mutableListOf<Runnable>()
    ApplicationManager.getApplication().messageBus.syncPublisher(PsiPolySymbolReferenceProviderListener.TOPIC)
      .beforeProvideReferences(referenceHost(), null, afterActions::add)
    afterActions.asReversed().forEach { it.run() }

    assertEquals(listOf(
      "first listener: start a query",
      "install the query context",
      "first listener: end",
      "second listener: start a query",
      "install the query context",
      "second listener: install the engine context",
    ), events)
    assertEquals(contextBefore, currentThreadContextOrNull())
  }

  /**
   * Each query uses a new query executor, as two queries at two locations do.
   * The two queries have different names, so that the recursion guard runs both.
   */
  private fun runQuery(name: String) {
    mock.polySymbolQueryExecutorFactory.create(null).nameMatchQuery(TEST_KIND, name) {}
  }

  private fun installContext(element: CoroutineContext.Element): Runnable {
    @Suppress("DEPRECATION")
    val token = installThreadContext(currentThreadContext() + element, replace = true)
    return Runnable { token.finish() }
  }

  private fun referenceHost(): PsiExternalReferenceHost =
    Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PsiExternalReferenceHost::class.java)) { _, _, _ -> null }
      as PsiExternalReferenceHost

  private class QueryContext : CoroutineContext.Element {
    override val key: CoroutineContext.Key<*> = Key
    companion object Key : CoroutineContext.Key<QueryContext>
  }

  private class EngineContext : CoroutineContext.Element {
    override val key: CoroutineContext.Key<*> = Key
    companion object Key : CoroutineContext.Key<EngineContext>
  }

  companion object {
    private val TEST_KIND: PolySymbolKind = PolySymbolKind["test", "testKind"]
  }
}
