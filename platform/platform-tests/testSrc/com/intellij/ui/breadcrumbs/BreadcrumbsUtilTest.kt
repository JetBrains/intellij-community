// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ui.breadcrumbs

import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiElement
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

@TestApplication
class BreadcrumbsUtilTest {
  private val base = object : Language("BreadcrumbsUtilTest.base") {}
  private val dialect = object : Language(base, "BreadcrumbsUtilTest.dialect") {}

  @TestDisposable
  lateinit var disposable: Disposable

  @AfterEach
  fun unregisterLanguages() {
    val descriptor = DefaultPluginDescriptor("BreadcrumbsUtilTest")
    dialect.unregisterLanguage(descriptor)
    base.unregisterLanguage(descriptor)
  }

  @Test
  fun `first registered provider wins`() {
    val first = TestProvider(base)
    maskProviders(first, TestProvider(base))

    assertSame(first, BreadcrumbsUtil.getInfoProvider(base))
  }

  @Test
  fun `dialect without an own provider uses the provider of the base language`() {
    val baseProvider = TestProvider(base)
    maskProviders(baseProvider)

    assertSame(baseProvider, BreadcrumbsUtil.getInfoProvider(dialect))
  }

  @Test
  fun `own provider of a dialect has priority over the provider of the base language`() {
    val baseProvider = TestProvider(base)
    val dialectProvider = TestProvider(dialect)
    maskProviders(baseProvider, dialectProvider)
    assertSame(dialectProvider, BreadcrumbsUtil.getInfoProvider(dialect))
    assertSame(baseProvider, BreadcrumbsUtil.getInfoProvider(base))
  }

  @Test
  fun `provider of a dialect is not used for the base language`() {
    maskProviders(TestProvider(dialect))

    assertNull(BreadcrumbsUtil.getInfoProvider(base))
  }

  @Test
  fun `change of providers resets the result`() {
    assertNull(BreadcrumbsUtil.getInfoProvider(base))

    val provider = TestProvider(base)
    val registration = Disposer.newDisposable(disposable)
    BreadcrumbsProvider.EP_NAME.point.registerExtension(provider, registration)
    assertSame(provider, BreadcrumbsUtil.getInfoProvider(base))

    Disposer.dispose(registration)
    assertNull(BreadcrumbsUtil.getInfoProvider(base))
  }

  @Test
  fun `repeated lookup does not query providers again`() {
    val provider = TestProvider(base)
    maskProviders(provider)

    BreadcrumbsUtil.getInfoProvider(base)
    val queries = provider.queries
    repeat(10) {
      BreadcrumbsUtil.getInfoProvider(base)
      BreadcrumbsUtil.getInfoProvider(dialect)
    }

    assertEquals(queries, provider.queries)
  }

  private fun maskProviders(vararg providers: BreadcrumbsProvider) {
    ExtensionTestUtil.maskExtensions(BreadcrumbsProvider.EP_NAME, providers.toList(), disposable, fireEvents = false)
  }

  private class TestProvider(private vararg val supported: Language) : BreadcrumbsProvider {
    var queries = 0

    override fun getLanguages(): Array<out Language> {
      queries++
      return supported
    }

    override fun acceptElement(element: PsiElement): Boolean = false

    override fun getElementInfo(element: PsiElement): String = ""
  }
}
