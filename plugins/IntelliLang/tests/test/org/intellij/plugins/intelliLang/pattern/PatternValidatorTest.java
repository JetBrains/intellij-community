// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.plugins.intelliLang.pattern;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;

@TestApplication
public class PatternValidatorTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    var inspection = new PatternValidator();
    inspection.CHECK_NON_CONSTANT_VALUES = true;
    myFixture.enableInspections(inspection);
  }

  @Test
  public void testPatternValidator() {
    highlightTest("""
      import org.intellij.lang.annotations.Pattern;

      class X {
        @Pattern("[0-9]+") String str = <warning descr="Expression '123a' doesn't match pattern: [0-9]+">"123a"</warning>;
       
        @Anno(foo = <warning descr="Expression '123b' doesn't match pattern: [0-9]+">"123b"</warning>)
        int x;
       
        @interface Anno {
          @Pattern("[0-9]+") String foo();
        }
      }""");
  }

  @Test
  public void testAddLocalVariableFix() {
    quickFixTest("""
    import org.intellij.lang.annotations.Pattern;
    
    class X {
      @Pattern("[0-9]+")
      public static String createValue(int i) {
          return 123 + String.value<caret>Of(i);
      }
    }
    """, """
    import org.intellij.lang.annotations.Pattern;
  
    class X {
      @Pattern("[0-9]+")
      public static String createValue(int i) {
          String s = String.valueOf(i);
          return 123 + s;
      }
    }
    """, "Introduce variable");
  }

  @Test
  public void testIntroduceVariableForLocalInitializer() {
    quickFixTest("""
    import org.intellij.lang.annotations.Pattern;

    class X {
      String get() { return "1"; }
      void f() {
        @Pattern("[0-9]+") String v = ge<caret>t();
      }
    }
    """, """
    import org.intellij.lang.annotations.Pattern;

    class X {
      String get() { return "1"; }
      void f() {
          String s = get();
          @Pattern("[0-9]+") String v = s;
      }
    }
    """, "Introduce variable");
  }

  public void highlightTest(String text) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("X.java", text);
    myFixture.testHighlighting();
  }

  public void quickFixTest(String before, String after, String hint) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("X.java", before);
    IntentionAction action = myFixture.findSingleIntention(hint);
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.checkPreviewAndLaunchAction(action);
      myFixture.checkResult(after);
    });
  }
}
