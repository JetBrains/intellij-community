// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.find

import com.intellij.ide.impl.HeadlessDataManager.fallbackToProductionDataManager
import com.intellij.lang.fakeLang.FakeFile
import com.intellij.lang.fakeLang.FakeLanguage
import com.intellij.lang.fakeLang.registerFakeLanguage
import com.intellij.openapi.Disposable
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class SearchTargetTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp(@TestDisposable testRootDisposable: Disposable) {
    // use production data manager!
    fallbackToProductionDataManager(testRootDisposable)

    registerFakeLanguage(testRootDisposable)
    registerTestSymbolAndSearchTarget(testRootDisposable, FakeLanguage.id, FakeFile::class.java.name)
  }

  @Test
  fun testSearchTarget() {
    val fileName = "SearchTarget.fake"

    myFixture.configureByText(fileName, """
       search <caret>targets must work, targets are important
    """)

    val results = myFixture.testFindUsagesUsingAction(fileName)
    assertEquals(2, results.size)
  }
}

