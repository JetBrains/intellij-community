/*
 * Copyright 2000-2015 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.xml.actions;

import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class GenerateXmlTagTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testGenerate() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("web-app_2_5.xsd");
    doTest("generate.xml", "security-constraint");
  }

  @Test
  public void testGenerateEmpty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("javaee_5.xsd");
    myFixture.configureByFile("web-app_2_5.xsd");
    doTest("generateEmpty.xml", "distributable");
  }

  @Test
  public void testGenerateDTD() {
    doTest("generateDTD.xml", "b");
  }

  @Test
  public void testGenerateDTDComplex() {
    doTest("generateDTDComplex.xml", "b");
  }

  @Test
  public void testSpring() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("spring-beans_3.0.xsd");
    doTest("spring.xml", "bean");
  }

  @Test
  public void testSpringAtCaret() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("spring-beans_3.0.xsd");
    doTest("springAtCaret.xml", "bean");
  }

  @Test
  public void testSpringAfterBean() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("spring-beans_3.0.xsd");
    doTest("springAfterBean.xml", "bean");
  }

  @Test
  public void testSpringAlias() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("spring-beans_3.0.xsd");
    doTest("springAlias.xml", "alias");
  }

  @Test
  public void testInitParam() {
    doTest("initParam.xml", "context-param");
  }

  @Test
  public void testInTagName() {
    doTest("try_to_generate_in_tag_name.xml", "context-param");
  }

  private void doTest(String file, String tagName) {

    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      GenerateXmlTagAction.TEST_THREAD_LOCAL.set(tagName);
      CodeInsightTestUtil.doActionTest(new GenerateXmlTagAction(), file, myFixture);

    });

  }

  @BeforeEach
  void setUp() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(getTestDataPath());
    ExternalResourceManagerExBase.registerResourceTemporarily("http://java.sun.com/j2ee/dtds/web-app_2_3.dtd",
                                                              getTestDataPath() + "/web-app_2_3.dtd", myFixture.getTestRootDisposable());
  }

  private String getBasePath() {
    return "/xml/tests/testData/generateTag";
  }

  private String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + getBasePath();
  }
}
