// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.highlighting

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.yaml.YAMLBundle
import org.jetbrains.yaml.inspections.YAMLDuplicatedKeysInspection
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class YamlMergeDuplicatedKeysTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(YAMLDuplicatedKeysInspection::class.java)
  }

  @Test
  fun testSimpleMerge(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      prop:
        bar: 5
      prop:
        baz: 6
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("YAMLDuplicatedKeysInspection.merge.quickfix.name"))
    withContext(Dispatchers.EDT) { myFixture.checkPreviewAndLaunchAction(intention) }
    myFixture.checkResult("""
      prop:
        bar: 5
        baz: 6<caret>
    """.trimIndent())
  }

  @Test
  fun testSimpleMergeWithRepeatingProps(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      prop:
        bar: 5
        foo: 5
      prop:
        baz: 6
        foo: 5
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("YAMLDuplicatedKeysInspection.merge.quickfix.name"))
    withContext(Dispatchers.EDT) { myFixture.checkPreviewAndLaunchAction(intention) }
    myFixture.checkResult("""
      prop:
        bar: 5
        foo: 5
        baz: 6<caret>
    """.trimIndent())
  }

  @Test
  fun testSimpleMergeSequences(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      prop:
        - bar
        - baz
      prop:
        - foo
        - moo
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("YAMLDuplicatedKeysInspection.merge.quickfix.name"))
    withContext(Dispatchers.EDT) { myFixture.checkPreviewAndLaunchAction(intention) }
    myFixture.checkResult("""
      prop:
        - bar
        - baz
        - foo
        - moo<caret>
    """.trimIndent())
  }

  @Test
  fun testSimpleMergeSequencesWithRepeatingElements(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      prop:
        - bar
        - moo
      prop:
        - foo
        - moo
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("YAMLDuplicatedKeysInspection.merge.quickfix.name"))
    withContext(Dispatchers.EDT) { myFixture.checkPreviewAndLaunchAction(intention) }
    myFixture.checkResult("""
      prop:
        - bar
        - moo
        - foo<caret>
    """.trimIndent())
  }

  @Test
  fun testMultilevelMerge(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      settings:
          compose: enabled
      
      settings:
          kotlin:
              progressiveMode: true
      
      settings:
          kotlin:
              allWarningsAsErrors: true
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("YAMLDuplicatedKeysInspection.merge.quickfix.name"))
    withContext(Dispatchers.EDT) { myFixture.checkPreviewAndLaunchAction(intention) }
    myFixture.checkResult("""
      settings:
        compose: enabled
        kotlin:
          progressiveMode: true
          allWarningsAsErrors: true<caret>
      

    """.trimIndent())
  }
}
