// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.intellij.lang.regexp.intention;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.intellij.lang.regexp.RegExpFileType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Bas Leijdekkers
 */
@TestApplication
public final class FlipElementsIntentionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private CodeInsightTestFixture myFixture;

  @BeforeEach
  void setUp() {
    myFixture = codeInsightFixture.get();
  }

  @Test
  public void testSimple() {
    doTest("two<caret>|one|three", "one|two|three");
  }

  @Test
  public void testEmptyBranch() {
    doTest("refreshing|<caret>", "|refreshing");
  }
  
  @Test
  public void testCharacterClass() {
    //noinspection RegExpDuplicateCharacterInClass
    doTest("[<caret>abs]", "[bas]");
  }

  private void doTest(@Language("RegExp") String before, @Language("RegExp") String after) {
    myFixture.configureByText(RegExpFileType.INSTANCE, before);
    myFixture.launchAction(myFixture.findSingleIntention("Swap "));
    myFixture.checkResult(after);
  }
}
