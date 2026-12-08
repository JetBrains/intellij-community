// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.util.registry.RegistryValue
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.editorconfig.EditorConfigRegistry
import org.editorconfig.language.assertIterableEquals
import org.editorconfig.language.services.EditorConfigOptionDescriptorManager
import org.editorconfig.language.services.impl.EditorConfigOptionDescriptorManagerImpl
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo

@TestApplication
class EditorConfigCompletionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/completion/"
    Registry.get(EditorConfigRegistry.EDITORCONFIG_DOTNET_SUPPORT_KEY).setValue(true)
    val descriptorManager = EditorConfigOptionDescriptorManager.getInstance(myFixture.project) as EditorConfigOptionDescriptorManagerImpl
    descriptorManager.reloadDescriptors(myFixture.project)
  }

  @AfterEach
  fun tearDown() {
    Registry.get(EditorConfigRegistry.EDITORCONFIG_DOTNET_SUPPORT_KEY).resetToDefault()
    val descriptorManager = EditorConfigOptionDescriptorManager.getInstance(myFixture.project) as EditorConfigOptionDescriptorManagerImpl
    descriptorManager.reloadDescriptors(myFixture.project)
  }

  @Test
  fun testComplexKeyFullTemplate(): Unit = doTest("dotnet_naming_rule, all required")
  @Test
  fun testComplexKeyTemplate1(): Unit = doTest("dotnet_naming_rule", "dotnet_naming_style", "dotnet_naming_symbols")
  @Test
  fun testComplexKeyTemplate2(): Unit = doInverseTest("my_rule")
  @Test
  fun testComplexValue1(): Unit = doTest("all", "none", "accessors", "anonymous_methods", "lambdas")
  @Test
  fun testComplexValue2(): Unit = doTest("anonymous_methods", "lambdas")
  @Test
  fun testComplexValue3(): Unit = doInverseTest("all", "none", "accessors")
  @Test
  fun testComplexValue4(): Unit = doExactTest("none", "silent", "refactoring", "suggestion", "warning", "error")
  @Test
  fun testComplexValue5(): Unit = doInverseTest("none", "silent", "suggestion", "warning", "error")
  @Test
  fun testComplexValue6(): Unit = doExactTest("my_symbols", "unset")
  @Test
  fun testComplexValue7(): Unit = doExactTest("unset")
  @Test
  fun testRootDeclaration1(): Unit = doExactTest("root = true", "[")
  @Test
  fun testRootDeclaration2(): Unit = doInverseTest("root = true")
  @Test
  fun testRootDeclaration3(): Unit = doExactTest("[")
  @Test
  fun testRootDeclarationValue1(): Unit = doExactTest("true")
  @Test
  fun testRootDeclarationValue2(): Unit = doInverseTest("true")
  @Test
  fun testSimpleOptionKey1(): Unit = doTest("charset")
  @Test
  fun testSimpleOptionKey2(): Unit = doInverseTest("indent_size", "indent_style")
  @Test
  fun testSimpleOptionKey3(): Unit = doTest("charset")
  @Test
  fun testSimpleOptionValue(): Unit = doExactTest("lf", "crlf", "cr", "unset")
  @Test
  fun testCSharpOptionExistence(): Unit = doTestThatCompletionIsNotEmpty()
  @Test
  fun testDotNetOptionExistence(): Unit = doTestThatCompletionIsNotEmpty()
  @Test
  fun testReSharperOptionExistence(): Unit = doTestThatCompletionIsNotEmpty()

  fun doTest(vararg required: String) = with(myFixture) {
    val name = testName
    configureByFile("$name/.editorconfig")
    Registry.get("ide.completion.variant.limit").setValue(10000, myFixture.testRootDisposable)
    assertTrue(required.all(completeBasic().map(LookupElement::getLookupString)::contains))
  }

  private fun doTestThatCompletionIsNotEmpty() = with(myFixture) {
    val name = testName
    configureByFile("$name/.editorconfig")
    assertTrue(completeBasic().isNotEmpty())
  }

  private fun doInverseTest(vararg forbidden: String) = with(myFixture) {
    val name = testName
    configureByFile("$name/.editorconfig")
    assertTrue(forbidden.none(completeBasic().map(LookupElement::getLookupString)::contains))
  }

  private fun doExactTest(vararg expected: String) = with(myFixture) {
    val name = testName
    configureByFile("$name/.editorconfig")
    val actual = completeBasic().map(LookupElement::getLookupString)
    assertIterableEquals(expected.toList(), actual)
  }
}
