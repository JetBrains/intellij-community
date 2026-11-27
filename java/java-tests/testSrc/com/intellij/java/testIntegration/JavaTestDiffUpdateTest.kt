// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.testIntegration

import com.intellij.openapi.editor.Document
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Test

@Suppress("AssertBetweenInconvertibleTypes", "NewClassNamingConvention", "SameParameterValue")
@TestApplication
class JavaTestDiffUpdateTest {
  private val diff by jvmTestDiffUpdateFixture()

  @Suppress("SameParameterValue")
  private fun checkHasNoDiff(
    @Language("Java") before: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String
  ) = diff.checkHasNoDiff(before, testClass, testName, expected, actual, stackTrace, fileExt)

  @Suppress("SameParameterValue")
  private fun checkAcceptFullDiff(
    @Language("Java") before: String,
    @Language("Java") after: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String
  ) = diff.checkAcceptFullDiff(before, after, testClass, testName, expected, actual, stackTrace, fileExt)

  private fun checkPhysicalDiff(
    @Language("Java") before: String,
    @Language("Java") after: String,
    diffAfter: String,
    testClass: String,
    testName: String,
    expected: String,
    actual: String,
    stackTrace: String,
    change: (Document) -> Unit
  ) = diff.checkPhysicalDiff(before, after, diffAfter, testClass, testName, expected, actual, stackTrace, fileExt, change)

  @Test
  fun `test failure when stacktrace is corrupted`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual");
        }
      }
      """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
        at org.junit.Assert.assertEquals(Assert.java:117)
        at org.junit.Assert.assertEquals(Assert.java:146)
        unexpected input
      """.trimIndent())
  }

  @Test
  fun `test accept string literal diff`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("actual", "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept string literal diff with actual call`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
              Assert.assertEquals("expected", getActual(getActual(getActual("actual"))));
          }
      
          private static String getActual(String str) {
              return str;
          }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
              Assert.assertEquals("actual", getActual(getActual(getActual("actual"))));
          }
      
          private static String getActual(String str) {
              return str;
          }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept string literal diff with newlines in expected`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("1\n2\n3", "1\n2\n3\n4");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("1\n2\n3\n4", "1\n2\n3\n4");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "1\n2\n3", "1\n2\n3\n4", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept string literal diff with carriage return and line feed in expected`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected\r\n", "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("actual", "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept diff is not available when expected is not a string literal`() {
    checkHasNoDiff("""
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
          @Test
          public void testFoo() {
              Assert.assertEquals(true, "actual");
          }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.fail(Assert.java:89)
      at org.junit.Assert.failNotEquals(Assert.java:835)
      at org.junit.Assert.assertEquals(Assert.java:120)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept diff is not available when actual is not a string literal`() {
    checkHasNoDiff("""
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
          @Test
          public void testFoo() {
              Assert.assertEquals("actual", actual);
          }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.fail(Assert.java:89)
      at org.junit.Assert.failNotEquals(Assert.java:835)
      at org.junit.Assert.assertEquals(Assert.java:120)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  expected""${'"'}, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  actual""${'"'}, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff with multiline actual`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  expected""${'"'}, "line1\nline2");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  line1
                  line2""${'"'}, "line1\nline2");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "line1\nline2", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff with trailing newline`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  expected
                  ""${'"'}, "line1\nline2\n");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  line1
                  line2
                  ""${'"'}, "line1\nline2\n");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected\n", "line1\nline2\n", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test physical string literal change sync`() {
    checkPhysicalDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected<caret>", "actual");
        }
      }
    """.trimIndent(), after = """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expectedFoo", "actual");
        }
      }
    """.trimIndent(), diffAfter = "expectedFoo", "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent()) { document -> document.insertString(diff.fixture.editor.caretModel.offset, "Foo") }
  }

  @Test
  fun `test physical string literal with newlines change sync`() {
    checkPhysicalDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("1\n2\n3<caret>", "1\n2\n3\n4");
        }
      }
    """.trimIndent(), after = """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("1\n2\n3\n4", "1\n2\n3\n4");
        }
      }
    """.trimIndent(), diffAfter = "1\n2\n3\n4", "MyJUnitTest", "testFoo", "1\n2\n3", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent()) { document -> document.insertString(diff.fixture.editor.caretModel.offset, "\\n4") }
  }

  @Test
  fun `test physical non-string literal change sync`() {
    checkPhysicalDiff(before = """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest<caret> {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual");
        }
      }
    """.trimIndent(), after = """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTestFoo {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual");
        }
      }
      """.trimIndent(), diffAfter = "expected", "MyJUnitTest", "testFoo", "expected", "actual", """
        at org.junit.Assert.assertEquals(Assert.java:117)
        at org.junit.Assert.assertEquals(Assert.java:146)
        at MyJUnitTest.testFoo(MyJUnitTest.java:7)
      """.trimIndent()) { document -> document.insertString(diff.fixture.editor.caretModel.offset, "Foo") }
  }

  @Test
  fun `test accept string literal diff with escape`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("expected", "actual\"");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals("actual\"", "actual\"");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual\"", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept parameter reference diff`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("expected");
        }
            
        void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("actual");
        }
            
        void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.doTest(MyJUnitTest.java:11)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept parameter reference diff multiple calls on same line`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doAnotherTest(); doTest("expected"); 
        }
            
        void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
            
        void doAnotherTest() { }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doAnotherTest(); doTest("actual"); 
        }
            
        void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
            
        void doAnotherTest() { }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.doTest(MyJUnitTest.java:11)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept local variable reference diff`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          String exp = "expected";
          Assert.assertEquals(exp, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          String exp = "actual";
          Assert.assertEquals(exp, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:8)
    """.trimIndent())
  }

  @Test
  fun `test accept field reference diff`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        private String exp = "expected";
            
        @Test
        public void testFoo() {
          Assert.assertEquals(exp, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        private String exp = "actual";
            
        @Test
        public void testFoo() {
          Assert.assertEquals(exp, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:9)
    """.trimIndent())
  }

  @Test
  fun `test accept parameter reference diff found using value search`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
        static class TestData {
          private final String myExpected;
          
          TestData(String expected) {
            myExpected = expected;
          }
          
          public String getExpected() {
            return myExpected;
          }
        }
        
        @Test
        public void testFoo() {
          doTest("expected");
        }
      
        private static void doTest(String expected) {
          TestData testData = new TestData(expected);
          Assert.assertEquals(testData.expected, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
        static class TestData {
          private final String myExpected;
          
          TestData(String expected) {
            myExpected = expected;
          }
          
          public String getExpected() {
            return myExpected;
          }
        }
        
        @Test
        public void testFoo() {
          doTest("expected");
        }
      
        private static void doTest(String expected) {
          TestData testData = new TestData(expected);
          Assert.assertEquals(testData.expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.doTest(MyJUnitTest.java:24)
      at MyJUnitTest.testFoo(MyJUnitTest.java:19)
    """.trimIndent())
  }

  @Test
  fun `test no diff parameter reference search found on duplicate expected literal`() {
    checkHasNoDiff("""
      import org.junit.Assert;
      import org.junit.Test;
      
      public class MyJUnitTest {
        static class TestData {
          private final String myExpected;
          
          TestData(String expected) {
            myExpected = expected;
          }
           
          public String getExpected() {
            return myExpected;
          }
        }
        
        @Test
        public void testFoo() {
          testBar("expected");
        }
        
        private static void testBar(String expected) {
          doTest(expected, "expected");
        }
        
        private static void doTest(String expected, String out) {
          System.out.println(out);
          TestData testData = new TestData(expected);
          Assert.assertEquals(testData.getExpected(), "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.doTest(MyJUnitTest.java:29)
      at MyJUnitTest.testBar(MyJUnitTest.java:23)
      at MyJUnitTest.testFoo(MyJUnitTest.java:19)
    """.trimIndent())
  }

  @Test
  fun `test no diff parameter reference dif with modified parameter`() {
    checkHasNoDiff("""
      import org.junit.Assert;
      import org.junit.Test;
        
      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("expected");
        }
            
        void doTest(String expected) {
          expected += " suffix";
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected suffix", "actual", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.doTest(MyJUnitTest.java:12)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff with backslash actual`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
            \\
            ""${'"'}, "\\\n\\");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  \\
                  \\""${'"'}, "\\\n\\");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "\\\n", "\\\n\\", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff with double quote actual`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  ""${'"'}, "\"");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  \${"\""}""${'"'}, "\"");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "", "\"", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff with trailing spaces actual`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  ""${'"'}, "                      1                  \n");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                                        1                 \s
                  ""${'"'}, "                      1                  \n");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "", "                      1                  \n", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff update with existing trailing space marker`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  1""${'"'}, "                      1                  \n");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                                        1                 \s
                  ""${'"'}, "                      1                  \n");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "1", "                      1                  \n", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept text block diff update with existing ending space marker`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                  1""${'"'}, "                      1                  ");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          Assert.assertEquals(""${'"'}
                                        1                  \
                  ""${'"'}, "                      1                  ");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "1", "                      1                  ", """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent())
  }

  @Test
  fun `test accept parameter reference diff with frames below the test method`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("expected");
        }

        private static void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("actual");
        }

        private static void doTest(String expected) {
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", RUNNER_FRAMES_BELOW.format("""
      at MyJUnitTest.doTest(MyJUnitTest.java:11)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent()))
  }

  // The precise tracking ends at `data.trim()`, so the search compares the literal arguments of the frames above the runner.
  @Test
  fun `test accept string literal diff found using value search with frames below the test method`() {
    checkAcceptFullDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("expected");
        }

        private static void doTest(String data) {
          String expected = data.trim();
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), """
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("actual");
        }

        private static void doTest(String data) {
          String expected = data.trim();
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", RUNNER_FRAMES_BELOW.format("""
      at MyJUnitTest.doTest(MyJUnitTest.java:12)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent()))
  }

  @Test
  fun `test no diff on duplicate expected literal with frames below the test method`() {
    checkHasNoDiff("""
      import org.junit.Assert;
      import org.junit.Test;

      public class MyJUnitTest {
        @Test
        public void testFoo() {
          doTest("expected", "expected");
        }

        private static void doTest(String data, String other) {
          String expected = data.trim();
          Assert.assertEquals(expected, "actual");
        }
      }
    """.trimIndent(), "MyJUnitTest", "testFoo", "expected", "actual", RUNNER_FRAMES_BELOW.format("""
      at MyJUnitTest.doTest(MyJUnitTest.java:12)
      at MyJUnitTest.testFoo(MyJUnitTest.java:7)
    """.trimIndent()))
  }

  companion object {
    private const val fileExt = "java"

    /** Holds a stack trace with the frames of the test runner below the frames that `%s` holds. */
    private val RUNNER_FRAMES_BELOW = """
      at org.junit.Assert.assertEquals(Assert.java:117)
      at org.junit.Assert.assertEquals(Assert.java:146)
      %s
      at java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
      at java.base/java.lang.reflect.Method.invoke(Method.java:580)
      at org.junit.runners.model.FrameworkMethod${'$'}1.runReflectiveCall(FrameworkMethod.java:59)
    """.trimIndent()
  }
}