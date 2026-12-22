// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ipp.collections;

import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.siyeh.ipp.IPPFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.siyeh.ipp.IPPFixtureKt.ippFixture;

/**
 * @see ReplaceMapOfWithMapOfEntriesIntention
 */
@TestApplication
public class ReplaceMapOfWithMapOfEntriesIntentionTest {
  private static final TestFixture<LightJavaProject> projectFixture =
    lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST_WITH_LATEST_JDK);
  private final TestFixture<IPPFixture> ipp = ippFixture(projectFixture, "", "Replace with 'Map.ofEntries()'");

  @Test
  void testSimple() {
    ipp.get().doTest(
      """
        import java.util.*;
        class X {
          Map<String, Integer> f() {
            return Map.of/*_*/("a", 1, "b", 2);
          }
        }""",
      """
        import java.util.*;
        class X {
          Map<String, Integer> f() {
            return Map.ofEntries(Map.entry("a", 1), Map.entry("b", 2));
          }
        }""");
  }

  @Test
  void testMultiLineWithComments() {
    ipp.get().doTest(
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f() {
            return Map.of/*_*/(
              "a", 1, // first
              "b", /* two */ 2
            );
          }
        }""",
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f() {
            return Map.ofEntries(Map.entry("a", 1), // first
                    Map.entry("b", /* two */ 2));
          }
        }""");
  }

  @Test
  void testExplicitTypeArguments() {
    ipp.get().doTest(
      """
        import java.util.Map;
        class X {
          Object f() {
            return Map.<String, Number>of/*_*/("a", 1);
          }
        }""",
      """
        import java.util.Map;
        class X {
          Object f() {
            return Map.<String, Number>ofEntries(Map.entry("a", 1));
          }
        }""");
  }

  @Test
  void testFullyQualified() {
    ipp.get().doTest(
      """
        class X {
          Object f() {
            return java.util.Map.of/*_*/("a", 1);
          }
        }""",
      """
        import java.util.Map;

        class X {
          Object f() {
            return Map.ofEntries(Map.entry("a", 1));
          }
        }""");
  }

  @Test
  void testStaticImport() {
    ipp.get().doTest(
      """
        import java.util.Map;
        import static java.util.Map.of;
        class X {
          Map<String, Integer> f() {
            return of/*_*/("a", 1);
          }
        }""",
      """
        import java.util.Map;
        import static java.util.Map.of;
        class X {
          Map<String, Integer> f() {
            return Map.ofEntries(Map.entry("a", 1));
          }
        }""");
  }

  @Test
  void testNotAvailableWithTooManyArguments() {
    // ReplaceMapOfWithMapOfEntriesFix has the same text, so the check uses the class of the intention.
    ipp.get().doTestIntentionNotAvailable(
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f() {
            return Map.of/*_*/("a", 1, "b", 2, "c", 3, "d", 4, "e", 5, "f", 6, "g", 7, "h", 8, "i", 9, "j", 10, "k", 11);
          }
        }""",
      ReplaceMapOfWithMapOfEntriesIntention.class);
  }

  @Test
  void testWithoutArguments() {
    ipp.get().doTest(
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f() {
            return Map.of/*_*/();
          }
        }""",
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f() {
            return Map.ofEntries();
          }
        }""");
  }

  @Test
  void testNotAvailableWithInstanceQualifier() {
    ipp.get().doTestIntentionNotAvailable(
      """
        import java.util.Map;
        class X {
          Map<String, Integer> f(Map<String, Integer> map) {
            return map.of/*_*/("a", 1);
          }
        }""");
  }

  @Test
  void testNotAvailableOnOtherOf() {
    ipp.get().doTestIntentionNotAvailable(
      """
        import java.util.List;
        class X {
          List<String> f() {
            return List.of/*_*/("a", "b");
          }
        }""");
  }
}
