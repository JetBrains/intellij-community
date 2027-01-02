// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.kotlin.codeInspection

import com.intellij.execution.junit.kotlin.kotlinJUnitProjectFixture
import com.intellij.junit.testFramework.MavenTestLib.JUNIT3
import com.intellij.junit.testFramework.MavenTestLib.JUNIT4
import com.intellij.junit.testFramework.MavenTestLib.JUNIT5
import com.intellij.junit.testFramework.junitMixedFrameworkInspectionFixture
import com.intellij.jvm.analysis.testFramework.JvmLanguage
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class KotlinJUnitMixedFrameworkInspectionTest {
  companion object {
    private val projectFixture = kotlinJUnitProjectFixture(JUNIT3, JUNIT4, JUNIT5)
  }

  private val myFixture by junitMixedFrameworkInspectionFixture(projectFixture)

  @Test
  fun `test no highlighting`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class JUnit3Test : junit.framework.TestCase() {
        public fun testFoo() { }
      }      
    """.trimIndent(), fileName = "JUnit3Test")
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class JUnit4Test {
        @org.junit.Test
        public fun testFoo() { }
      }
    """.trimIndent(), fileName = "JUnit4Test")
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class JUnit5Test {
        @org.junit.jupiter.api.Test
        public fun testFoo() { }
      }      
    """.trimIndent(), fileName = "JUnit5Test")
    myFixture.addFileToProject("JUnit5TestCase.kt", """
      open class JUnit5TestCase {
        @org.junit.jupiter.api.BeforeAll
        public fun beforeAll() { }
      }      
    """.trimIndent())
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class JUnit5Test : JUnit5TestCase() {
        @org.junit.jupiter.api.Test
        public fun testFoo() { }
      }      
    """.trimIndent(), fileName = "JUnit5Test")
  }

  @Test
  fun `test highlighting junit 3 test case with junit 4 test`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest : junit.framework.TestCase() {
        @org.junit.Test
        public fun <warning descr="Method 'testFoo()' annotated with '@Test' inside class extending JUnit 3 TestCase">testFoo</warning>() { }
      }
    """.trimIndent(), fileName = "MyTest")
  }

  @Test
  fun `test highlighting junit 3 test case with junit 5 test`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest : junit.framework.TestCase() {
        @org.junit.jupiter.api.Test
        public fun <warning descr="Method 'testFoo()' annotated with '@Test' inside class extending JUnit 3 TestCase">testFoo</warning>() { }
      }
    """.trimIndent(), fileName = "MyTest")
  }

  @Test
  fun `test junit 3 test case with junit 4 test remove annotation quickfix`() {
    myFixture.testQuickFix(
      JvmLanguage.KOTLIN, """
      public class MyTest : junit.framework.TestCase() {
        @org.junit.Test
        public fun test<caret>Foo() { }
      }
    """.trimIndent(), """
      public class MyTest : junit.framework.TestCase() {
        public fun testFoo() { }
      }
    """.trimIndent(), fileName = "MyTest", hint = "Remove '@Test' annotation", testPreview = true)
  }

  @Test
  fun `test junit 3 test case with junit 4 test remove test annotation and rename quickfix`() {
    myFixture.testQuickFix(
      JvmLanguage.KOTLIN, """
      public class MyTest : junit.framework.TestCase() {
        @org.junit.Test
        public fun f<caret>oo() { }
      }
    """.trimIndent(), """
      public class MyTest : junit.framework.TestCase() {
        public fun testFoo() { }
      }
    """.trimIndent(), fileName = "MyTest", hint = "Remove '@Test' annotation", testPreview = true)
  }

  @Test
  fun `test junit 3 test case with junit 4 test remove ignore annotation and rename quickfix`() {
    myFixture.testQuickFix(
      JvmLanguage.KOTLIN, """
      public class MyTest : junit.framework.TestCase() {
        @org.junit.Ignore
        public fun testF<caret>oo() { }
      }
    """.trimIndent(), """
      public class MyTest : junit.framework.TestCase() {
        public fun _testFoo() { }
      }
    """.trimIndent(), fileName = "MyTest", hint = "Remove '@Ignore' annotation", testPreview = true)
  }

  @Test
  fun `test junit 4 runner takes precedence over junit 3 base class`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      @org.junit.runner.RunWith(org.junit.runners.JUnit4::class)
      class MyTest : junit.framework.TestCase() {
        @org.junit.jupiter.api.BeforeEach
        fun <warning descr="Method 'prepare()' annotated with '@BeforeEach' inside class extending JUnit 4 TestCase">prepare</warning>() {}

        @org.junit.Test
        fun testFoo() {}
      }
    """.trimIndent(), fileName = "MyTest")
  }

  @Test
  fun `test highlighting junit 4 test case with junit 5 test`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest {
        @org.junit.jupiter.api.Test
        public fun <warning descr="Method 'testFoo()' annotated with '@Test' inside class extending JUnit 4 TestCase">testFoo</warning>() { }
        
        @org.junit.Test
        public fun testBar() { }
        
        @org.junit.Test
        public fun testFooBar() { }
      }
    """.trimIndent(), fileName = "MyTest")
  }

  @Test
  fun `test highlighting junit 5 test case with junit 4 test`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest {
        @org.junit.Test
        public fun <warning descr="Method 'testFoo()' annotated with '@Test' inside class extending JUnit 5 TestCase">testFoo</warning>() { }
        
        @org.junit.jupiter.api.Test
        public fun testBar() { }
        
        @org.junit.jupiter.api.Test
        public fun testFooBar() { }
      }
    """.trimIndent(), fileName = "MyTest")
  }


  @Test
  fun `test junit 5 test case with junit 4 quickfix`() {
    myFixture.testQuickFix(
      JvmLanguage.KOTLIN, """
      class MyTest {
        @org.junit.Test
        fun test<caret>Foo() { }
        
        @org.junit.jupiter.api.Test
        fun testBar() { }
        
        @org.junit.jupiter.api.Test
        fun testFooBar() { }
      }
    """.trimIndent(), """
      import org.junit.jupiter.api.Test
      
      class MyTest {
        @Test
        fun testFoo() { }
        
        @org.junit.jupiter.api.Test
        fun testBar() { }
        
        @org.junit.jupiter.api.Test
        fun testFooBar() { }
      }
    """.trimIndent(), fileName = "MyTest", hint = "Migrate to JUnit 5")
  }

  @Test
  fun `test highlighting junit 5 test case with junit 4 super class`() {
    myFixture.addFileToProject("JUnit4TestCase.kt", """
      open class JUnit4TestCase {
        @org.junit.BeforeClass
        public fun beforeClass() { }
      }      
    """.trimIndent())
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest : JUnit4TestCase() {
        @org.junit.jupiter.api.Test
        public fun <warning descr="Method 'testFoo()' annotated with '@Test' inside class extending JUnit 4 TestCase">testFoo</warning>() { }
      }
    """.trimIndent(), fileName = "MyTest")
  }

  @Test
  fun `test highlighting junit 5 test case with misplaced junit 4 ignore on multiple methods`() {
    myFixture.testHighlighting(
      JvmLanguage.KOTLIN, """
      public class MyTest {
        @org.junit.jupiter.api.Disabled
        @org.junit.jupiter.api.Test
        public fun foo() { }

        @org.junit.Ignore
        @org.junit.jupiter.params.ParameterizedTest
        public fun <warning descr="Method 'bar()' annotated with '@Ignore' inside class extending JUnit 5 TestCase">bar</warning>(value: Int) { }

        @org.junit.Ignore
        @org.junit.jupiter.params.ParameterizedTest
        public fun <warning descr="Method 'bar2()' annotated with '@Ignore' inside class extending JUnit 5 TestCase">bar2</warning>(value: Int) { }
      }
    """.trimIndent(), fileName = "MyTest")
  }
}