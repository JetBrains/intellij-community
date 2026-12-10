// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template.emmet;

import com.intellij.codeInsight.XmlTestUtil;
import com.intellij.codeInsight.template.CustomTemplateCallback;
import com.intellij.codeInsight.template.emmet.generators.ZenCodingGenerator;
import com.intellij.codeInsight.template.emmet.nodes.FilterNode;
import com.intellij.codeInsight.template.emmet.nodes.MulOperationNode;
import com.intellij.codeInsight.template.emmet.nodes.UnaryMulOperationNode;
import com.intellij.codeInsight.template.emmet.nodes.ZenCodingNode;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import static com.intellij.codeInsight.template.emmet.ZenCodingTemplate.findApplicableDefaultGenerator;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class XmlEmmetParserTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testChild(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testClassAndId(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testClimbUp1(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testClimbUp2(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testCustomAttributes(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testDefaultAndBooleanAttributes(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testEmptyAttributes(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testGrouping(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testGroups(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testGroupsWithQuantifier(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testImplicitTag1(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testImplicitTag2(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testImplicitTag3(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testItemNumbering1(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testItemNumbering2(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testMoreAndClimbWithoutRightPart(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testMultiplication(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testMultiplicationInGroup(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testPlusAndAdd(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testSibling(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testSimpleGroup(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testText(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testAttributeWithPlus(TestInfo testInfo) {
    doTest(testInfo);
  }

  @Test
  public void testAttributeWithMinus(TestInfo testInfo) {
    doTest(testInfo);
  }

  public void doTest(@NotNull TestInfo testInfo) {
    doTest(testInfo, "html");
  }

  public void doTest(@NotNull TestInfo testInfo, @NotNull String extension) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
    myFixture.configureByFile(testName + "." + extension);
    String parseResultText = ReadAction.computeBlocking(() -> {
      CustomTemplateCallback callback = new CustomTemplateCallback(myFixture.getEditor(), myFixture.getFile());
      ZenCodingGenerator generator = findApplicableDefaultGenerator(callback, false);
      assertNotNull(generator);
      EmmetParser parser = new XmlEmmetParser(new EmmetLexer().lex(myFixture.getFile().getText()), callback, generator, false);

      final ZenCodingNode parseResult = parser.parse();
      assertNotNull(parseResult, "Cannot parse input data");
      return nodeToString(parseResult, 0);
    });
    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + testName + ".txt", parseResultText);
  }

  private static String nodeToString(@NotNull ZenCodingNode zenCodingNode, int level) {
    StringBuilder result = new StringBuilder();
    result.append(StringUtil.repeatSymbol(' ', level * 2));
    result.append(zenCodingNode.toString()).append("\n");
    for (ZenCodingNode node : zenCodingNode.getChildren()) {
      result.append(nodeToString(node, level + 1));
    }
    if (zenCodingNode instanceof FilterNode) {
      result.append(nodeToString(((FilterNode)zenCodingNode).getNode(), level + 1));
    }
    if (zenCodingNode instanceof MulOperationNode) {
      result.append(nodeToString(((MulOperationNode)zenCodingNode).getLeftOperand(), level + 1));
      result.append(StringUtil.repeatSymbol(' ', (level + 1) * 2));
      result.append(((MulOperationNode)zenCodingNode).getRightOperand()).append("\n");
    }
    if (zenCodingNode instanceof UnaryMulOperationNode) {
      result.append(nodeToString(((UnaryMulOperationNode)zenCodingNode).getOperand(), level + 1));
    }
    return result.toString();
  }

  private static @NotNull String getTestDataPath() {
    return XmlTestUtil.getXmlTestDataPath() + "/codeInsight/template/emmet/parser/";
  }
}

