// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.lang.resolve

import com.intellij.groovy.testFramework.GroovyAssertions.assertType
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.jetbrains.plugins.groovy.GroovyProjectDescriptors
import org.jetbrains.plugins.groovy.lang.psi.api.statements.expressions.GrExpression
import org.jetbrains.plugins.groovy.lightGroovyFixture
import org.junit.jupiter.api.Test

@TestApplication
class GroovyTypeInferenceTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture(GroovyProjectDescriptors.GROOVY_6_0)
  }

  private val myFixture by lightGroovyFixture(projectFixture)

  @Test fun testOuterArrayInitializer() = testType("def a = new String[][]{<caret> {}, {\"foo\"}}", "java.lang.String[][]")

  @Test fun testNestedArrayInitializer() = testType("def a = new String[][]{{<caret>}, {\"foo\"}}", "java.lang.String[]")

  @Test fun testAsyncExpression() = testType("async { return 1 }", "groovy.concurrent.Awaitable<java.lang.Integer>")

  @Test fun testVoidAsyncExpression() = testType("async { def x = 1 }", "groovy.concurrent.Awaitable<java.lang.Void>")

  @Test
  fun testAsyncGenerator() {
    testType("async { for(int i = 0; i < 10; i++) { yield return i } }",
             "java.lang.Iterable<java.lang.Integer>")
  }

  @Test
  fun testNotAsyncGenerator() {
    testType("def outer = <caret>async { for (i in 0..<2) { def g = async { yield return i } } }",
             "groovy.concurrent.Awaitable<java.lang.Void>")
  }

  private fun testType(@Language("Groovy") code: String, @Language("Groovy") type: String) {
    myFixture.configureByText("A.groovy", code)
    runReadActionBlocking { assertType(type, (myFixture.file.findElementAt(myFixture.caretOffset)!!.parent as GrExpression).type) }
  }
}