/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.intellij.xml;

import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xml.util.CheckXmlFileWithXercesValidatorInspection;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

@TestApplication
public class XmlEntityManagerCachingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testXmlEntityManagerCaching() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    ExternalResourceManagerExBase.registerResourceTemporarily("http://dl.google.com/gwt/DTD/xhtml.ent",
                                                              getTestDataPath() + "xhtml.ent", myFixture.getTestRootDisposable());
    ExternalResourceManagerExBase.registerResourceTemporarily("urn:ui:com.google.gwt.uibinder",
                                                              getTestDataPath() + "UiBinder.xsd", myFixture.getTestRootDisposable());

    myFixture.enableInspections(CheckXmlFileWithXercesValidatorInspection.class);

    myFixture.configureByFile(PlatformTestUtil.getTestName(testMethodName, false) + ".ui.xml");
    myFixture.checkHighlighting();
    myFixture.type('\b'); // edit content, document has to be valid after that
    myFixture.checkHighlighting();
  }

  private String getBasePath() {
    return "/xml/tests/testData/xml/";
  }

  private String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + getBasePath();
  }
}
