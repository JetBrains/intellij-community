// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.inspection;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.regexp.RegExpBundle;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.lang.regexp.inspection.RegExpInspectionFixtureKt.regExpInspectionFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
@SuppressWarnings({"RegExpDuplicateCharacterInClass", "RegExpRedundantNestedCharacterClass"})
public class RedundantNestedCharacterClassInspectionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<RegExpInspectionFixture> inspectionFixture = regExpInspectionFixture(projectFixture, RedundantNestedCharacterClassInspection::new);

  @Test
  public void testConjunction() {
    inspectionFixture.get().quickfixTest("[a<warning descr=\"Redundant nested character class\"><caret>[</warning>b]]", "[ab]",
                                         RegExpBundle.message("inspection.quick.fix.replace.redundant.character.class.with.contents"));
  }

  @Test
  public void testIntersection() {
    inspectionFixture.get().quickfixTest("[a-z&&<warning descr=\"Redundant nested character class\"><caret>[</warning>aeoiuy]]", "[a-z&&aeoiuy]",
                                         RegExpBundle.message("inspection.quick.fix.replace.redundant.character.class.with.contents"));
  }

  @Test
  public void testNegation() {
    inspectionFixture.get().highlightTest("[^abc[^cde]]");
    // JDK 8: conjunction of inverted [abc] and inverted [cde], which equals inverted [c]
    // JDK 9: the inverse of the conjunction of [abc] and inverted [cde], which equals the inverse of inverted [de], which is [de]
  }

  @Test
  public void testNoWarn() {
    inspectionFixture.get().highlightTest("[a-z&&[^aeouiy]]" ); // intersection of [a-z] with [aeouiy] inverted, which equals the  alphabet except vowels
  }

  @Test
  public void testNoWarn2() {
    inspectionFixture.get().highlightTest("[^a[abc]]");
    // JDK 8: conjunction of inverted [a] and [abc], which equals [bc]
    // JDK 9: inverted conjunction of [a] and [abc], which equals inverted [abc]
  }
  
  @Test
  public void testNoWarn3() {
    inspectionFixture.get().highlightTest("[[]<EOLError descr=\"Unclosed character class\"></EOLError>");
  }
  
  @Test
  public void testNoWarn4() {
    inspectionFixture.get().highlightTest("[[]]<EOLError descr=\"Unclosed character class\"></EOLError>");
  }

  @Test
  public void testNegatedIntersection() {
    inspectionFixture.get().highlightTest("[^a&&[^abc]]");
    // JDK 8: intersection of inverted [a] and inverted [abc], which equals inverted [abc]
    // JDK 9: inverted intersection of [a] and inverted [abc], which equals inverted empty class, which matches everything
  }
}
