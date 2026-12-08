// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.core

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.ec4j.core.model.Property
import org.editorconfig.plugincomponents.EditorConfigPropertiesService
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigPropertiesServiceTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = PathManagerEx.getCommunityHomePath() +
                             "/plugins/editorconfig/testData/org/editorconfig/core/settingsProviderComponent/" + testName
  }

  @Test
  fun testEmptyValueIsNotFailure() {
    val file = myFixture.configureByFile(".editorconfig")
    lateinit var props: Map<String, String>
    assertDoesNotThrow {
      props = EditorConfigPropertiesService.getInstance(myFixture.project).getProperties(file.virtualFile)
    }
    assertTrue("key" in props)
    assertTrue(props["key"]!!.isEmpty())
  }
}