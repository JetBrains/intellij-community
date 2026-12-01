// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.processor;

import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import de.plushnikov.intellij.plugin.LombokParsingFixture;
import de.plushnikov.intellij.plugin.LombokParsingTest;
import de.plushnikov.intellij.plugin.LombokTestUtil;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokParsingFixture;

/**
 * Unit tests for @FieldNameConstants annotation from current version of lombok
 */
@TestApplication
public class FieldNameConstantsTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA21_DESCRIPTOR);
  //now incomplete mode is not supported for this processor, because it depends on the lombok version
  //after returning to normal mode, caches will be dropped
  private final TestFixture<LombokParsingFixture> parsing = lombokParsingFixture(projectFixture);

  @LombokParsingTest(incompleteMode = false)
  public void testFieldnameconstants$FieldNameConstantsBasic() {
    parsing.get().doTest(true);
  }

  @LombokParsingTest(incompleteMode = false)
  public void testFieldnameconstants$FieldNameConstantsEnum() {
    parsing.get().doTest(true);
  }

  @LombokParsingTest(incompleteMode = false)
  public void testFieldnameconstants$FieldNameConstantsHandrolled() {
    parsing.get().doTest(true);
  }

  @LombokParsingTest(incompleteMode = false)
  public void testFieldnameconstants$FieldNameConstantsOnRecord() {
    parsing.get().doTest(true);
  }

}
