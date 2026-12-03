//// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.inlineExpandConversation

import com.intellij.application.options.CodeStyle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.yaml.YAMLBundle
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test


@TestApplication
class YAMLInlineExpandTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.testDataPath = getTestDataPath()
  }


  private fun doInlineActionTest(testCase: String, testCaseAnswer: String): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", testCase)
    val inlineAction = myFixture.findSingleIntention(YAMLBundle.message("yaml.intention.name.inline.collection"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(inlineAction)
    }
    myFixture.checkResult(testCaseAnswer)
  }

  private fun doExpandActionTest(testCase: String, testCaseAnswer: String): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", testCase)
    val expandAction = myFixture.findSingleIntention(YAMLBundle.message("yaml.intention.name.expand.collection"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(expandAction)
    }
    myFixture.checkResult(testCaseAnswer)
  }

  private fun doExpandActinTestWithCustomIndent(indent: Int, testCase: String, testCaseAnswer: String): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", testCase)
    val indentOptions = readAction { CodeStyle.getIndentOptions(myFixture.file) }
    val startIndent = indentOptions.INDENT_SIZE
    indentOptions.INDENT_SIZE = indent
    val expandAction = myFixture.findSingleIntention(YAMLBundle.message("yaml.intention.name.expand.collection"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(expandAction)
    }
    myFixture.checkResult(testCaseAnswer)
    readAction { CodeStyle.getIndentOptions(myFixture.file) }.INDENT_SIZE = startIndent
  }

  private fun doExpandAllActinTestWithCustomIndent(indent: Int, testCase: String, testCaseAnswer: String): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", testCase)
    val indentOptions = readAction { CodeStyle.getIndentOptions(myFixture.file) }
    val startIndent = indentOptions.INDENT_SIZE
    indentOptions.INDENT_SIZE = indent
    val expandAllAction = myFixture.findSingleIntention(YAMLBundle.message("yaml.intention.name.expand.all.collections.inside"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(expandAllAction)
    }
    try {
      myFixture.checkResult(testCaseAnswer)
    }
    finally {
      readAction { CodeStyle.getIndentOptions(myFixture.file) }.INDENT_SIZE = startIndent
    }
  }

  private fun doExpandAllActionTest(testCase: String, testCaseAnswer: String): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", testCase)
    val expandAllAction = myFixture.findSingleIntention(YAMLBundle.message("yaml.intention.name.expand.all.collections.inside"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(expandAllAction)
    }
    myFixture.checkResult(testCaseAnswer)
  }

  private fun getTestDataPath(): String {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/formatting/inlineExpandConversation/data/"
  }

  // Simple INLINE tests
  @Test
  fun testYamlInlineSimpleSequence_caretBeforeKey(): Unit = doInlineActionTest(
    """
      <caret>list:
        - elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretOnKey(): Unit = doInlineActionTest(
    """
      li<caret>st:
        - elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretBeforeColon(): Unit = doInlineActionTest(
    """
      list<caret>:
        - elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretAfterColon(): Unit = doInlineActionTest(
    """
      list:<caret>
        - elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretBeforeHyphen(): Unit = doInlineActionTest(
    """
      list:
        <caret>- elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretAfterHyphen(): Unit = doInlineActionTest(
    """
      list:
        -<caret> elem1
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleSequence_caretAfterItem(): Unit = doInlineActionTest(
    """
      list:
        - elem1<caret>
        - elem2
        - elem3
    """.trimIndent(),
    """
      list: [ elem1, elem2, elem3 ]
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretBeforeKey(): Unit = doInlineActionTest(
    """
      <caret>map:
          inner1: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretOnKey(): Unit = doInlineActionTest(
    """
      ma<caret>p:
          inner1: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretAfterKey(): Unit = doInlineActionTest(
    """
      map<caret>:
          inner1: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretBeforeFirstItemKey(): Unit = doInlineActionTest(
    """
      map:
          <caret>inner1: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretBeforeMediumItemKey(): Unit = doInlineActionTest(
    """
      map:
          inner1: "abc"
          <caret>inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretOnItemKey(): Unit = doInlineActionTest(
    """
      map:
          in<caret>ner1: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretAfterItemKey(): Unit = doInlineActionTest(
    """
      map:
          inner1<caret>: "abc"
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretLastItemColon(): Unit = doInlineActionTest(
    """
      map:
          inner1: "abc"
          inner2:<caret> 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineSimpleMapping_caretAfterItemValue(): Unit = doInlineActionTest(
    """
      map:
          inner1: "abc"<caret>
          inner2: 1315
    """.trimIndent(),
    """
      map: { inner1: "abc", inner2: 1315 }
    """.trimIndent()
  )


  // Simple EXPAND tests
  @Test
  fun testYamlExpandSimpleMapping_caretBeforeKey(): Unit = doExpandActionTest(
    """
      <caret>map: { inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretOnKey(): Unit = doExpandActionTest(
    """
      ma<caret>p: { inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterKey(): Unit = doExpandActionTest(
    """
      map<caret>: { inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterColon(): Unit = doExpandActionTest(
    """
      map:<caret> { inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretBeforeBracket(): Unit = doExpandActionTest(
    """
      map: <caret>{ inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterBracket(): Unit = doExpandActionTest(
    """
      map: {<caret> inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretBeforeItemKey(): Unit = doExpandActionTest(
    """
      map: { <caret>inner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretOnItemKey(): Unit = doExpandActionTest(
    """
      map: { in<caret>ner1: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterItemKey(): Unit = doExpandActionTest(
    """
      map: { inner1<caret>: "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterItemColon(): Unit = doExpandActionTest(
    """
      map: { inner1:<caret> "abc", inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretBeforeComa(): Unit = doExpandActionTest(
    """
      map: { inner1: "abc"<caret>, inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleMapping_caretAfterComa(): Unit = doExpandActionTest(
    """
      map: { inner1: "abc",<caret> inner2: 1315 }
      """.trimIndent(),
    """
      map:
        inner1: "abc"
        inner2: 1315
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretBeforeKey(): Unit = doExpandActionTest(
    """
      <caret>list: [ elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretOnKey(): Unit = doExpandActionTest(
    """
      li<caret>st: [ elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretBeforeColon(): Unit = doExpandActionTest(
    """
      list<caret>: [ elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretAfterColon(): Unit = doExpandActionTest(
    """
      list:<caret> [ elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretBeforeOpenBracket(): Unit = doExpandActionTest(
    """
      list: <caret>[ elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretAfterOpenBracket(): Unit = doExpandActionTest(
    """
      list: [<caret> elem1, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretBeforeCloseBracket(): Unit = doExpandActionTest(
    """
      list: [ elem1, elem2, elem3 <caret>]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretBeforeComma(): Unit = doExpandActionTest(
    """
      list: [ elem1<caret>, elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )

  @Test
  fun testYamlExpandSimpleSequence_caretAfterComma(): Unit = doExpandActionTest(
    """
      list: [ elem1,<caret> elem2, elem3 ]
    """.trimIndent(),
    """
      list:
        - elem1
        - elem2
        - elem3
    """.trimIndent()
  )


  // Not simple INLINE tests
  @Test
  fun testYamlInlineRecursive_2Levels(): Unit = doInlineActionTest(
    """
      myyaml<caret>:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      myyaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineRecursive_3Levels(): Unit = doInlineActionTest(
    """
      myyaml<caret>:
          a:
            - 1
            - 2
            - 3
            - 4
            - 5
            - 6
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f:
          name: { 21: 17 }
          age:
            123: 19
    """.trimIndent(),
    """
      myyaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent()
  )

  @Test
  fun testYamlInlineRecursive_InlineInner2Layers(): Unit = doInlineActionTest(
    """
      myyaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f:<caret>
          name: { 21: 17 }
          age:
            123: 19
    """.trimIndent(),
    """
      myyaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )


  // Not simple EXPAND tests
  @Test
  fun `test YamlExpandRecursive - expand 2 levels of 3`() = doExpandActionTest(
    """
      myyaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c<caret>: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - expand 3 levels`() = doExpandActionTest(
    """
      myyaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123<caret>: 19 } } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17 }, age: { 18: 19 } }
        f:
          name: { 21: 17 }
          age:
            123: 19
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - expand 2 levels`() = doExpandActionTest(
    """
      myyaml: { a<caret>: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent(),
    """
      myyaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - expand 1 level`() = doExpandActionTest(
    """
      myyaml: <caret>{ a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner sequence expand 1 layer`() = doExpandActionTest(
    """
      myyaml:
        a<caret>: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      myyaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping expand 2 layers`() = doExpandActionTest(
    """
      myyaml:
        a<caret>: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c: { na<caret>me: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name:
            16: 17
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping expand 1 layer`() = doExpandActionTest(
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c<caret>: { name: { 16: 17 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name: { 16: 17 }
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping expand on 2nd layer`() = doExpandActionTest(
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          na<caret>me: { 16: 17, 23: 24 }
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      myyaml:
        a: [ 1, 2, 3, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c:
          name:
            16: 17
            23: 24
          age: { 18: 19 }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner sequence expand in lot of layers`() = doExpandActionTest(
    """
      a:
        b:
          c:
            d<caret>: [1, 2, 3]
            e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      a:
        b:
          c:
            d:
              - 1
              - 2
              - 3
            e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping expand in lot of layers`() = doExpandActionTest(
    """
      a:
        b:
          c:
            d: [1, 2, 3]
            e<caret>: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      a:
        b:
          c:
            d: [1, 2, 3]
            e:
              name: { 21: 17 }
              age: { 123: 19 }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping key expand in lot of layers`() = doExpandActionTest(
    """
      a:
        b:
          c:
            d: [1, 2, 3]
            e: { na<caret>me: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      a:
        b:
          c:
            d: [1, 2, 3]
            e:
              name:
                21: 17
              age: { 123: 19 }
    """.trimIndent()
  )

  // EXPAND ALL Tests
  @Test
  fun `test expandAll on simple mapping - caret before key`() = doExpandAllActionTest(
    """
      <caret>yaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret on key`() = doExpandAllActionTest(
    """
      ya<caret>ml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret after key`() = doExpandAllActionTest(
    """
      yaml<caret>: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret after colon`() = doExpandAllActionTest(
    """
      yaml:<caret> { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret before bracket`() = doExpandAllActionTest(
    """
      yaml: <caret>{ a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret after bracket`() = doExpandAllActionTest(
    """
      yaml: {<caret> a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll on simple mapping - caret before close bracket`() = doExpandAllActionTest(
    """
      yaml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - 3
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll not so simple collection`() = doExpandAllActionTest(
    """
      yaml<caret>: { a: [ 1, 2, { name: { 16: 17 }, 23: 24 }, { age: { 18: 19 } }, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimMargin().trim(),
    """
      yaml:
        a:
          - 1
          - 2
          - name:
              16: 17
            23: 24
          - age:
              18: 19
          - 4
          - 5
          - 6
        b:
          - 7
          - 8
          - 9
          - 10
          - 11
        c:
          name:
            16: 17
            23: 24
          age:
            18: 19
        f:
          name:
            21: 17
          age:
            123: 19
    """.trimIndent().trim()
  )

  @Test
  fun `test expandAll inner collection`() = doExpandAllActionTest(
    """
      yaml:
        a<caret>: [ 1, 2, { name: { 16: 17 }, 23: 24 }, { age: { 18: 19 } }, 4, 5, 6 ]
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
    """
      yaml:
        a:
          - 1
          - 2
          - name:
              16: 17
            23: 24
          - age:
              18: 19
          - 4
          - 5
          - 6
        b: [ 7, 8, 9, 10, 11 ]
        c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }
        f: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  // Custom indent tests
  // FIXME: Is it possible to add beforeEach and afterEach cals of fixing indent?
  //  Check doExpandActinTestWithCustomIndent, please

  @Test
  fun `test YamlExpandRecursive - inner mapping expand - a lot of layers - with indent 4`() {
    doExpandActinTestWithCustomIndent(4,
                                      """
    #language=YAML
    a:
        b:
            c:
                d: [1, 2, 3]
                e<caret>: { name: { 21: 17 }, age: { 123: 19 } }
  """.trimIndent(),
                                      """
    #language=YAML
    a:
        b:
            c:
                d: [1, 2, 3]
                e:
                    name: { 21: 17 }
                    age: { 123: 19 }
  """.trimIndent()
    )
  }

  @Test
  fun `test YamlExpandRecursive - inner mapping key expand in lot of layers - indent 4`() = doExpandActinTestWithCustomIndent(4,
                                                                                                                              """
    #language=YAML
    a:
        b:
            c:
                d: [1, 2, 3]
                e: { na<caret>me: { 21: 17 }, age: { 123: 19 } }
  """.trimIndent(),
                                                                                                                              """
    #language=YAML
    a:
        b:
            c:
                d: [1, 2, 3]
                e:
                    name:
                        21: 17
                    age: { 123: 19 }
  """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner sequence expand in lot of layers - indent 4`() = doExpandActinTestWithCustomIndent(4,
                                                                                                                           """
      a:
          b:
              c:
                  d<caret>: [1, 2, 3]
                  e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
                                                                                                                           """
      a:
          b:
              c:
                  d:
                      - 1
                      - 2
                      - 3
                  e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping expand in lot of layers - indent 6`() = doExpandActinTestWithCustomIndent(6,
                                                                                                                          """
    #language=YAML
    a:
          b:
                c:
                      d: [1, 2, 3]
                      e<caret>: { name: { 21: 17 }, age: { 123: 19 } }
  """.trimIndent(),
                                                                                                                          """
    #language=YAML
    a:
          b:
                c:
                      d: [1, 2, 3]
                      e:
                            name: { 21: 17 }
                            age: { 123: 19 }
  """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner mapping key expand in lot of layers - indent 6`() = doExpandActinTestWithCustomIndent(6,
                                                                                                                              """
    #language=YAML
    a:
          b:
                c:
                      d: [1, 2, 3]
                      e: { na<caret>me: { 21: 17 }, age: { 123: 19 } }
  """.trimIndent(),
                                                                                                                              """
    #language=YAML
    a:
          b:
                c:
                      d: [1, 2, 3]
                      e:
                            name:
                                  21: 17
                            age: { 123: 19 }
  """.trimIndent()
  )

  @Test
  fun `test YamlExpandRecursive - inner sequence expand in lot of layers - indent 6`() = doExpandActinTestWithCustomIndent(6,
                                                                                                                           """
      a:
            b:
                  c:
                        d<caret>: [1, 2, 3]
                        e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent(),
                                                                                                                           """
      a:
            b:
                  c:
                        d:
                              - 1
                              - 2
                              - 3
                        e: { name: { 21: 17 }, age: { 123: 19 } }
    """.trimIndent()
  )

  // Expand all with custom indent
  @Test
  fun `test expandAll on simple mapping - indent 4`() = doExpandAllActinTestWithCustomIndent(4,
                                                                                             """
      ya<caret>ml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
    """.trimIndent(),
                                                                                             """
      yaml:
          a:
              - 1
              - 2
              - 3
              - 4
              - 5
              - 6
          b:
              - 7
              - 8
              - 9
              - 10
              - 11
          c:
              name:
                  16: 17
                  23: 24
              age:
                  18: 19
          f:
              name:
                  21: 17
              age:
                  123: 19
    """.trimIndent()
  )

  @Test
  fun `test expandAll on simple mapping - indent 6`() = doExpandAllActinTestWithCustomIndent(6,
                                                                                             """
      ya<caret>ml: { a: [ 1, 2, 3, 4, 5, 6 ], b: [ 7, 8, 9, 10, 11 ], c: { name: { 16: 17, 23: 24 }, age: { 18: 19 } }, f: { name: { 21: 17 }, age: { 123: 19 } } }
      """.trimIndent(),
                                                                                             """
      yaml:
            a:
                  - 1
                  - 2
                  - 3
                  - 4
                  - 5
                  - 6
            b:
                  - 7
                  - 8
                  - 9
                  - 10
                  - 11
            c:
                  name:
                        16: 17
                        23: 24
                  age:
                        18: 19
            f:
                  name:
                        21: 17
                  age:
                        123: 19
    """.trimIndent()
  )

  @Test
  fun `test inline works with comments`() {
    doInlineActionTest("""
    root: # root comment
      props<caret>: # props comment
        aaa: foo # aaa comment
        bbb: bar # bbb comment
        ccc: # ccc comment
          - v1 # array value 1
          - v2
          - v3
    """.trimIndent(), """
    root: # root comment
      props: { aaa: foo, bbb: bar, ccc: [ v1, v2, v3 ] }
    """.trimIndent())
    doInlineActionTest("""
    root<caret>: # root comment
      props: # props comment
        aaa: foo # aaa comment
        bbb: bar # bbb comment
        ccc: # ccc comment
          - v1 # array value 1
          - v2
          - v3
    """.trimIndent(), """
    root: { props: { aaa: foo, bbb: bar, ccc: [ v1, v2, v3 ] } }
    """.trimIndent())
  }

  @Test
  fun `test inline works with split plain text`() {
    doInlineActionTest("""
    foo:
       bar:  one, two, three
    """.trimIndent(), """
    foo: { bar: "one, two, three" }
    """.trimIndent())
    doInlineActionTest("""
    foo:
      bar: one, two, three
      bar1: one,  two,  three
      bar2: one,two,three
    """.trimIndent(), """
    foo: { bar: "one, two, three", bar1: "one,  two,  three", bar2: "one,two,three" }
    """.trimIndent())
    doInlineActionTest("""
    foo<caret>:
      with_space:
        bar: one, two, three
        bar1: 'one, two, three'
        bar2: "one, two, three"
      with_no_space:
        bar3: one,two,three
        bar4: 'one,two,three'
        bar5: "one,two,three"
      just_value:
        baz: 345
        baz1: '345'
        baz2: "345"
    """.trimIndent(), """
    foo: { with_space: { bar: "one, two, three", bar1: 'one, two, three', bar2: "one, two, three" }, with_no_space: { bar3: "one,two,three", bar4: 'one,two,three', bar5: "one,two,three" }, just_value: { baz: 345, baz1: '345', baz2: "345" } }
    """.trimIndent())
  }
}
