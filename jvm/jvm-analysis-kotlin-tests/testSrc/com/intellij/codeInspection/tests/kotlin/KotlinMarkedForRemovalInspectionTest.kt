package com.intellij.codeInspection.tests.kotlin

import com.intellij.codeInspection.deprecation.MarkedForRemovalInspection
import com.intellij.jvm.analysis.testFramework.JvmLanguage
import com.intellij.jvm.analysis.testFramework.jvmInspectionFixture
import com.intellij.jvm.analysis.testFramework.jvmProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class KotlinMarkedForRemovalInspectionTest {
  companion object {
    private val projectFixture = jvmProjectFixture()
  }

  protected val myFixture by jvmInspectionFixture(projectFixture) { MarkedForRemovalInspection() }

  @Test
  fun `test highlighted as deprecated for removal`() {
    myFixture.addClass("""
      package test;
      @Deprecated(forRemoval = true)
      class MyTest { }
    """.trimIndent())
    myFixture.testHighlighting(JvmLanguage.KOTLIN, """
      package test
      fun main() {
        <error descr="'test.MyTest' is deprecated and marked for removal"><warning descr="[DEPRECATION]">MyTest</warning></error>()
      }
    """.trimIndent())
  }

  @Test
  fun `test call of override of non-deprecated interface method is not reported`() {
    myFixture.addClass("""
      package test;
      public interface A {
        void foo();
      }
    """.trimIndent())
    myFixture.addClass("""
      package test;
      @Deprecated(forRemoval = true)
      public class B implements A {
        @Override public void foo() { }
        public void bar() { }
      }
    """.trimIndent())
    myFixture.addClass("""
      package test;
      public class C extends B { }
    """.trimIndent())
    myFixture.testHighlighting(JvmLanguage.KOTLIN, """
      package test
      fun test(c: C) {
        c.foo()
        c.<error descr="'test.B' is deprecated and marked for removal">bar</error>()
      }
    """.trimIndent())
  }
}