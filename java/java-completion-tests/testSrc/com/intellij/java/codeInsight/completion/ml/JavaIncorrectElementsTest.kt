// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInsight.completion.ml

import com.intellij.codeInsight.completion.CompletionLocation
import com.intellij.codeInsight.completion.lightCompletionTestFixture
import com.intellij.codeInsight.completion.lightCompletionTestProjectFixture
import com.intellij.codeInsight.completion.ml.ContextFeatures
import com.intellij.codeInsight.completion.ml.ElementFeatureProvider
import com.intellij.codeInsight.completion.ml.JavaElementFeaturesProvider
import com.intellij.codeInsight.completion.ml.MLFeatureValue
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.lang.java.JavaLanguage
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiKeyword
import com.intellij.psi.PsiType
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class JavaIncorrectElementsTest {
  companion object {
    private val projectFixture = lightCompletionTestProjectFixture()
  }

  private val completion by lightCompletionTestFixture(projectFixture)

  @Test
  fun `test class extends position`() {
    doTest("""
        final class FinalClass {}
        class Test extends <caret> {}
      """.trimIndent(), mapOf(
      "java.lang.Runnable" to true,
      "java.lang.Thread" to false,
      "java.lang.Override" to true,
      "FinalClass" to true,
    ))
  }

  @Test
  fun `test interface extends position`() {
    doTest("""interface Test extends <caret> {}""".trimIndent(), mapOf(
      "java.lang.Runnable" to false,
      "java.lang.Thread" to true,
      "java.lang.Override" to false,
    ))
  }

  @Test
  fun `test class implements position`() {
    doTest("""class Test implements <caret> {}""".trimIndent(), mapOf(
      "java.lang.Runnable" to false,
      "java.lang.Thread" to true,
      "java.lang.Override" to false,
    ))
  }

  @Test
  fun `test catch clause position`() {
    doTest("""
      import java.io.IOException;

      class Test {
        void test() {
          try {
            
          } catch(<caret>)
        }
      }""".trimIndent(), mapOf(
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "java.lang.Exception" to false,
        "java.lang.Error" to false,
        "java.lang.Throwable" to false,
        "java.lang.RuntimeException" to false,
        "java.lang.IllegalArgumentException" to false,
        "java.lang.ClassNotFoundException" to true,
        "java.io.IOException" to true
      ))
  }

  @Test
  fun `test catch clause with checked exception position`() {
    doTest("""
      import java.io.IOException;

      class Test {
        void test() {
          try {
            throw new IOException();
          } catch(<caret>)
        }
      }""".trimIndent(), mapOf(
        "java.io.IOException" to false
      ))
  }

  @Test
  fun `test catch clause with unchecked exception position`() {
    doTest("""
      class Test {
        void test() {
          try {
            throw new Error();
          } catch(<caret>)
        }
      }""".trimIndent(), mapOf(
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "java.lang.Error" to false,
      ))
  }

  @Test
  fun `test multi catch type position`() {
    doTest("""
      class Test {
        void test() {
          try {
      
          } catch (IllegalArgumentException | <caret>)
        }
      }""".trimIndent(), mapOf(
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "java.lang.Exception" to false,
        "java.lang.Error" to false,
        "java.lang.Throwable" to false,
        "java.lang.RuntimeException" to false,
        "java.lang.IllegalArgumentException" to false,
        "java.lang.ClassNotFoundException" to true,
      ))
  }

  @Test
  fun `test throws method list position`() {
    doTest("""
      class Test {
        void test() throws <caret> {
        }
      }""".trimIndent(), mapOf(
        "java.lang.Object" to true,
        "java.lang.Thread" to true,
        "java.lang.Exception" to false,
        "java.lang.Error" to false,
        "java.lang.Throwable" to false,
        "java.lang.RuntimeException" to false,
        "java.lang.IllegalArgumentException" to false,
        "java.lang.ClassNotFoundException" to false,
      ))
  }

  @Test
  fun `test multi throws method list position`() {
    doTest("""
      import java.io.IOException;
      
      class Test {
        void test() throws IOException, <caret> {
        }
      }""".trimIndent(), mapOf(
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "java.lang.Exception" to false,
        "java.lang.Error" to false,
        "java.lang.Throwable" to false,
        "java.lang.RuntimeException" to false,
        "java.lang.IllegalArgumentException" to false,
        "java.lang.ClassNotFoundException" to false,
      ))
  }

  @Test
  fun `test javadoc @throws tag position`() {
    doTest("""
      /**
       * @throws <caret>
       */
      class Test {
        void test() {
        }
      }""".trimIndent(), mapOf(
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "java.lang.Exception" to false,
        "java.lang.Error" to false,
        "java.lang.Throwable" to false,
        "java.lang.RuntimeException" to false,
        "java.lang.IllegalArgumentException" to false,
        "java.lang.ClassNotFoundException" to false,
    ))
  }

  @Test
  fun `test try-in-resources position`() {
    doTest("""
      import java.io.FileInputStream;
      class Test {
        void test() {
          try(<caret>) {
            
          } catch(Exception e) {}
        }
      }""".trimIndent(), mapOf(
        "java.io.FileInputStream" to false,
        "java.lang.AutoCloseable" to false,
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
        "boolean" to true,
      ))
  }

  @Test
  fun `test multi try-with-resources position`() {
    doTest("""
      import java.util.zip.ZipFile;
      import java.io.IOException;

      class Test {
        void test() {
          try (ZipFile file = new ZipFile(""); <caret>) {
          
          } catch (IOException e) {
            e.printStackTrace();
          }
        }
      }""".trimIndent(), mapOf(
        "java.lang.AutoCloseable" to false,
        "java.util.zip.ZipFile" to false,
        "java.lang.Thread" to true,
        "java.lang.Object" to true,
      ))
  }

  @Test
  fun `test annotation position`() {
    doTest("""
      class Test {
        @<caret>
        void test() {
        }
      }""".trimIndent(), mapOf(
        "java.lang.Deprecated" to false,
        "java.lang.FunctionalInterface" to true,
      ))
  }

  @Test
  fun `test type parameter position`() {
    doTest("""
      import java.io.Serializable;
      class Test<T extends Serializable> {
        static void test() {
          new Test<<caret>>();
        }
      }""".trimIndent(), mapOf(
        "java.lang.Runtime" to true,
        "java.lang.String" to false,
        "boolean" to true,
      ))
  }

  private fun doTest(text: String, assertNames: Map<String, Boolean>) {
    val assertedNames = assertNames.toMutableMap()

    val overrideProvider = object: ElementFeatureProvider {
      private val original = JavaElementFeaturesProvider()

      override fun getName(): String = original.name
      override fun calculateFeatures(element: LookupElement,
                                     location: CompletionLocation,
                                     contextFeatures: ContextFeatures): Map<String, MLFeatureValue> {
        val elementFeatures = original.calculateFeatures(element, location, contextFeatures)
        val actual = (elementFeatures["incorrect_element"]?.value ?: false) as Boolean
        val obj = element.`object`
        val keyName = when {
          obj is PsiType -> obj.canonicalText
          obj is PsiKeyword -> obj.text!!
          obj is PsiClass && obj.qualifiedName != null -> obj.qualifiedName!!
          else -> return elementFeatures
        }

        val expected = assertedNames[keyName] ?: return elementFeatures
        assertEquals(expected, actual, keyName)
        assertedNames.remove(keyName)
        return elementFeatures
      }
    }

    try {
      ElementFeatureProvider.EP_NAME.addExplicitExtension(JavaLanguage.INSTANCE, overrideProvider)
      completion.configureFromFileText("test.java", text)
      completion.complete()
      assertTrue(assertedNames.isEmpty(), "Lookup doesn't contain next elements: ${assertedNames.keys.joinToString()}")
    }
    finally {
      ElementFeatureProvider.EP_NAME.removeExplicitExtension(JavaLanguage.INSTANCE, overrideProvider)
    }
  }
}