// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.tasks.jira.jql;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.tasks.jira.jql.codeinsight.JqlFieldType;
import com.intellij.tasks.jira.jql.codeinsight.JqlStandardFunction;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtilRt;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static com.intellij.tasks.jira.jql.codeinsight.JqlStandardField.ALL_FIELD_NAMES;
import static com.intellij.tasks.jira.jql.codeinsight.JqlStandardFunction.ALL_FUNCTION_NAMES;

/**
 * @author Mikhail Golubev
 */
@TestApplication
public class CompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private String myTestName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    codeInsightFixture.get().setTestDataPath(
      PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/plugins/tasks/tests/base/testData/jira/jql/completion");
    myTestName = StringUtil.trimStart(testInfo.getTestMethod().orElseThrow().getName(), "test");
  }

  private String getTestFilePath() {
    return myTestName + ".jql";
  }

  private void checkCompletionVariants(List<String> initial, String... others) {
    codeInsightFixture.get().testCompletionVariants(getTestFilePath(),
                                     ArrayUtilRt.toStringArray(ContainerUtil.append(initial, others)));
  }

  private void checkCompletionVariants(String... variants) {
    checkCompletionVariants(ContainerUtil.emptyList(), variants);
  }

  @Test
  public void testBeginningOfLine() {
    checkCompletionVariants(ALL_FIELD_NAMES, "not");
  }

  @Test
  public void testAfterClause() {
    checkCompletionVariants("and", "or", "order by");
  }

  @Test
  public void testAfterFieldNameInClause() {
    checkCompletionVariants("was", "changed", "not", "is", "in");
  }

  @Test
  public void testAfterFieldNameInSortKey() {
    checkCompletionVariants("asc", "desc");
  }

  @Test
  public void testAfterIsKeyword() {
    checkCompletionVariants("empty", "null", "not");
  }

  @Test
  public void testAfterIsNotKeywords() {
    checkCompletionVariants("empty", "null");
  }

  @Test
  public void testAfterNotKeywordInTerminalClause() {
    checkCompletionVariants("in");
  }

  @Test
  public void testAfterChangedKeyword() {
    checkCompletionVariants("and", "or", "order by",
                            "on", "by", "during", "after", "before", "to", "from");
  }

  @Test
  public void testAfterWasClause() {
    checkCompletionVariants("and", "or", "order by",
                            "on", "by", "during", "after", "before", "to", "from");
  }

  @Test
  public void testFunctionType1() {
    checkCompletionVariants("membersOf");
  }

  @Test
  public void testFunctionType2() {
    checkCompletionVariants("currentUser");
  }

  @Test
  public void testFunctionType3() {
    checkCompletionVariants("currentUser");
  }

  @Test
  public void testFunctionType4() {
    checkCompletionVariants(JqlStandardFunction.allOfType(JqlFieldType.DATE, false));
  }

  @Test
  public void testFunctionType5() {
    checkCompletionVariants(JqlStandardFunction.allOfType(JqlFieldType.DATE, false));
  }

  @Test
  public void testAfterLeftParenthesisInSubClause() {
    checkCompletionVariants(ALL_FIELD_NAMES, "not");
  }

  @Test
  public void testAfterSubClause() {
    checkCompletionVariants("and", "or", "order by");
  }

  @Test
  public void testFunctionArguments() {
    // only literals accepted so we can't assume anything
    checkCompletionVariants(ContainerUtil.emptyList());
  }

  @Test
  public void testAfterNotKeywordInNotClause() {
    checkCompletionVariants(ALL_FIELD_NAMES, "not");
  }

  @Test
  public void testAfterOrderKeyword() {
    checkCompletionVariants("by");
  }

  @Test
  public void testAfterWasKeyword() {
    checkCompletionVariants(ALL_FUNCTION_NAMES, "not", "in");
  }

  @Test
  public void testInList() {
    checkCompletionVariants(ALL_FUNCTION_NAMES);
  }
}
