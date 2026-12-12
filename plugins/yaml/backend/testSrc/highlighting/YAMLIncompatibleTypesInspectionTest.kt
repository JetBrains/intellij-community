// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.highlighting

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.yaml.YAMLBundle
import org.jetbrains.yaml.inspections.YAMLIncompatibleTypesInspection
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.function.Predicate

@TestApplication
class YAMLIncompatibleTypesInspectionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(YAMLIncompatibleTypesInspection::class.java)
  }

  @Test
  fun testInArrayAndKeyValue(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      top1:
        child1: hi
      top2:
        child2: bye8
        child1: 'no'
        child3:
          - abc
          - sde3
          - ye2s
          - <warning descr="The type of value is 'number' while other values use type 'string'">1<caret></warning>
          - '2'
      top4:
        - abc: 1.0
        - abc: 3E12
        - abc: <warning descr="The type of value is 'boolean' while other values use type 'number'">no</warning>
        - abc: 3
    """.trimIndent())
    myFixture.testHighlighting()
    val wrapWithQuotes = myFixture.findSingleIntention(
      YAMLBundle.message("inspections.incompatible.types.quickfix.wrap.all.quotes.message"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(wrapWithQuotes)
    }
    myFixture.checkResult("""
      top1:
        child1: hi
      top2:
        child2: bye8
        child1: 'no'
        child3:
          - 'abc'
          - 'sde3'
          - 'ye2s'
          - '1'
          - '2'
      top4:
        - abc: 1.0
        - abc: 3E12
        - abc: no
        - abc: 3
    """.trimIndent())
  }

  @Test
  fun testInDeeplyNested(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      top1:
        top2:
          - abc: 1
            inner:
              inner2: "value"
          - abc: 3
            inner:
              inner2: "value"
          - abc: <warning descr="The type of value is 'boolean' while other values use type 'number'">no</warning>
            inner:
              inner2: "value"
          - abc: 3
            inner:
              inner2: <warning descr="The type of value is 'boolean' while other values use type 'string'">fa<caret>lse</warning>
    """.trimIndent())
    myFixture.testHighlighting()
    val availableIntentions = myFixture.availableIntentions
    assertThat(availableIntentions.map { it.text }).doesNotContain(YAMLBundle.message("inspections.incompatible.types.quickfix.wrap.all.quotes.message"))
    val wrapWithQuotes = availableIntentions.first {
      it.text == YAMLBundle.message("inspections.incompatible.types.quickfix.wrap.quotes.message")
    }
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(wrapWithQuotes)
    }
    myFixture.checkResult("""
      top1:
        top2:
          - abc: 1
            inner:
              inner2: "value"
          - abc: 3
            inner:
              inner2: "value"
          - abc: no
            inner:
              inner2: "value"
          - abc: 3
            inner:
              inner2: "false"
    """.trimIndent())
  }

  @Test
  fun testDontWarnIfSchemaType() {
    JsonSchemaHighlightingTestFixture.registerJsonSchema(myFixture, """
   {
     "type": "object",
     "properties": {
       "prop": {
         "type": "array",
         "items": {
           "type": "number",
           "minimum": 18
         }
       }
     }
   }
    """.trimIndent(), ".json", Predicate { it.name == "test.yaml" })
    myFixture.configureByText("test.yaml", """
      prop:
        - abc
        - cde
        - fgh
        - 1
    """.trimIndent())
    myFixture.testHighlighting()
  }

  @Test
  fun testStrMacro() {
    myFixture.configureByText("test.yaml", """
      - items:
          - key:   'string'
            value: "string"
          - key:   "string"
            value: string stirng
          - key:   also a string
            value: 'yet another'
          - key:   <warning descr="The type of value is 'number' while other values use type 'string'">1</warning>
            value: !!str true
    """.trimIndent())
    myFixture.testHighlighting()
  }

  @Test
  fun testTypeByTag() {
    myFixture.configureByText("test.yaml", """
      - items:
          - key:   'string'
            value: !!int 1
          - key:   "string"
            value: !!float 2
          - key:   also a string
            value: !!int 3
          - key:   <warning descr="The type of value is 'number' while other values use type 'string'">1</warning>
            value: <warning descr="The type of value is 'string' while other values use type 'number'">!!str 1</warning>
    """.trimIndent())
    myFixture.testHighlighting()
  }

  @Test
  fun testNonDecimalIntegersAndExplicitIntTag() {
    // All values below are integers: decimal, comma-grouped, sexagesimal, octal and hexadecimal forms,
    // both untagged and with an explicit !!int tag. None of them should be reported as a type mismatch.
    myFixture.configureByText("test.yaml", """
      - a: 0
      - a: -0
      - a: 1,234
      - a: -1,234
      - a: 3:25:45
      - a: -3:25:45
      - a: 0123
      - a: -0123
      - a: 0x1
      - a: -0x1
      - a: !!int 0
      - a: !!int -0
      - a: !!int 1,234
      - a: !!int -1,234
      - a: !!int 3:25:45
      - a: !!int -3:25:45
      - a: !!int 0123
      - a: !!int -0123
      - a: !!int 0x1
      - a: !!int -0x1
    """.trimIndent())
    myFixture.testHighlighting()
  }

  @Test
  fun testExplicitIntTagForcesNumberAmongStrings() {
    myFixture.configureByText("test.yaml", """
      - a: hello
      - a: world
      - a: foo
      - a: <warning descr="The type of value is 'number' while other values use type 'string'">!!int hello</warning>
    """.trimIndent())
    myFixture.testHighlighting()
  }

  @Test
  fun testWrapWithDoubleQuotes(): Unit = timeoutRunBlocking {
    myFixture.configureByText("test.yaml", """
      prop:
        - abc
        - cde
        - fgh
        - 1<caret>
    """.trimIndent())
    val intention = myFixture.findSingleIntention(YAMLBundle.message("inspections.incompatible.types.quickfix.wrap.all.quotes.message"))
    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention)
    }
    myFixture.checkResult("""
      prop:
        - "abc"
        - "cde"
        - "fgh"
        - "1"
    """.trimIndent())
  }

  @PerformanceUnitTest
  @Test
  fun testVeryLargeArrayPerformance() {
    myFixture.configureByText("test.yaml", """
      top4:
      ${
      (1..1000).map { i ->
        "  - abc: value$i"
      }.joinToString("\n      ")
    }
        - abc: <warning descr="The type of value is 'boolean' while other values use type 'string'">true</warning>
    """.trimIndent())
    Benchmark.newBenchmark("Inspection should finish in sane time") {
      myFixture.testHighlighting()
    }.warmupIterations(0).attempts(1).runAsStressTest().start()
  }
}
