// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.template.emmet;

import com.intellij.codeInsight.template.CustomTemplateCallback;
import com.intellij.codeInsight.template.emmet.generators.ZenCodingGenerator;
import com.intellij.codeInsight.template.emmet.nodes.ZenCodingNode;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.template.emmet.ZenCodingTemplate.findApplicableDefaultGenerator;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class EmmetPredictTemplateSizeTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();

  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testMulOperation() {
    doTest("div*5", 55);
  }

  @Test
  public void testLorem() {
    doTest("lorem30", 210);
  }
  
  @Test
  public void testAddOperation() {
    doTest("div>div+div", 33);
  }
  @Test
  public void testMoreOperation() {
    doTest("ul>li>span", 31);
  }
  
  @Test
  public void testMoreAfterMultiplyOperation() {
    doTest("div*2>li", 40);
  }
  
  @Test
  public void testFilter() {
    doTest("div*2>li|s", 40);
  }

  @Test
  public void testClimbUpOperation() {
    doTest("div>ul^ul", 29);
  }

  @Test
  public void testTemplateWithAttributes() {
    doTest("div[attr=val].class", 36);
  }

  private void doTest(@NotNull String content, int expectedLength) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(HtmlFileType.INSTANCE, content + "<caret>");
    ReadAction.runBlocking(() -> {
      CustomTemplateCallback callback = new CustomTemplateCallback(myFixture.getEditor(), myFixture.getFile());
      ZenCodingGenerator generator = findApplicableDefaultGenerator(callback, false);
      assertNotNull(generator);
    
      EmmetParser parser = new XmlEmmetParser(new EmmetLexer().lex(content), callback, generator, false);
      ZenCodingNode zenCodingNode = parser.parse();
      assertNotNull(zenCodingNode);
      assertEquals(expectedLength, zenCodingNode.getApproximateOutputLength(callback));
    });
  }
}
