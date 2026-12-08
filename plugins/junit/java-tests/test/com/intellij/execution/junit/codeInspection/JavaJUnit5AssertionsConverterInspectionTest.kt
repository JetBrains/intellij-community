// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.execution.junit.codeInspection

import com.intellij.junit.testFramework.MavenTestLib.HAMCREST
import com.intellij.junit.testFramework.MavenTestLib.JUNIT4
import com.intellij.junit.testFramework.MavenTestLib.JUNIT5
import com.intellij.junit.testFramework.junit5AssertionsConverterInspectionFixture
import com.intellij.junit.testFramework.junitProjectFixture
import com.intellij.jvm.analysis.testFramework.JvmLanguage
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Test

@TestApplication
class JavaJUnit5AssertionsConverterInspectionTest {
  companion object {
    private val projectFixture = junitProjectFixture(JUNIT4, JUNIT5, HAMCREST)
  }

  private val myFixture by junit5AssertionsConverterInspectionFixture(projectFixture)

  @Test
  fun `test AssertArrayEquals`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assert<caret>ArrayEquals(new Object[] {}, null);
        }
      }
    """.trimIndent(), """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Assertions;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          Assertions.assertArrayEquals(new Object[] {}, null);
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assertions' method call")
  }

  @Test
  fun `test AssertArrayEquals message`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assert<caret>ArrayEquals("message", new Object[] {}, null);
        }
      }
    """.trimIndent(), """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Assertions;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          Assertions.assertArrayEquals(new Object[] {}, null, "message");
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assertions' method call")
  }

  @Test
  fun `test AssertEquals`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assert<caret>Equals("message", "Expected", "actual");
        }
      }
    """.trimIndent(), """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Assertions;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          Assertions.assertEquals("Expected", "actual", "message");
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assertions' method call")
  }

  @Test
  fun `test AssertNotEqualsWithDelta`() {
    myFixture.testQuickFixUnavailable(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assert<caret>NotEquals(1, 1, 1);
        }
      }
    """.trimIndent())
  }

  @Test
  fun `test AssertThat`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.hamcrest.Matcher;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst(Matcher matcher) throws Exception {
          assert<caret>That("reason", "null", matcher);
        }
      }
    """.trimIndent(), """
      import static org.junit.Assert.*;

      import org.hamcrest.Matcher;
      import org.hamcrest.MatcherAssert;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst(Matcher matcher) throws Exception {
          MatcherAssert.assertThat("reason", "null", matcher);
        }
      }
    """.trimIndent(), "Replace with 'org.hamcrest.MatcherAssert' method call")
  }

  @Test
  fun `test AssertTrue`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assert<caret>True("message", false);
        }
      }
    """.trimIndent(), """
      import static org.junit.Assert.*;

      import org.junit.jupiter.api.Assertions;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          Assertions.assertTrue(false, "message");
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assertions' method call")
  }

  @Test
  fun `test AssertTrue method reference`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import org.junit.Assert;
      import org.junit.jupiter.api.Test;
      
      import java.util.ArrayList;
      import java.util.List;
      
      class Test1 {
        @Test
        public void testFirst() throws Exception {
          List<Boolean> booleanList = new ArrayList<>();
          booleanList.forEach(Assert::assert<caret>True);
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.jupiter.api.Assertions;
      import org.junit.jupiter.api.Test;

      import java.util.ArrayList;
      import java.util.List;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          List<Boolean> booleanList = new ArrayList<>();
          booleanList.forEach(Assertions::assertTrue);
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assertions' method call")
  }

  @Test
  fun `test AssumeTrue`() {
    myFixture.testQuickFix(JvmLanguage.JAVA, """
      import static org.junit.Assume.*;

      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          assume<caret>True("message", false);
        }
      }
    """.trimIndent(), """
      import static org.junit.Assume.*;

      import org.junit.jupiter.api.Assumptions;
      import org.junit.jupiter.api.Test;

      class Test1 {
        @Test
        public void testFirst() throws Exception {
          Assumptions.assumeTrue(false, "message");
        }
      }
    """.trimIndent(), "Replace with 'org.junit.jupiter.api.Assumptions' method call")
  }

  @Test
  fun `test no warning in a JUnit 4 class with a JUnit 5 extension`() {
    myFixture.testHighlighting(JvmLanguage.JAVA, """
      import org.junit.Assert;
      import org.junit.Test;
      import org.junit.jupiter.api.extension.ExtendWith;
      import org.junit.jupiter.api.extension.Extension;
      import org.junit.runner.RunWith;
      import org.junit.runners.JUnit4;

      @RunWith(JUnit4.class)
      @ExtendWith(Extension.class)
      class JUnit4Test {
        @Test
        public void testFirst() {
          Assert.assertEquals(1, 1);
        }
      }
    """.trimIndent())
  }
}