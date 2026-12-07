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
package com.intellij.codeInsight.completion;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Arrays;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class XmlSmartCompletionTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testCompletion() {
    doTest(new String[]{"testCompletion.xml", "test.xsd"}, "b");
  }

  @Test
  public void testCompletionNext() {
    doTest(new String[]{"testCompletionNext.xml", "test.xsd"}, "c");
  }

  @Test
  public void testCompletion3() {
    doTest(new String[]{"testCompletion3.xml", "test.xsd"}, "c", "d");
  }

  @Test
  public void testServlet() {
    doTest(new String[]{"Servlet.xml"}, "icon", "servlet-name");
  }

  @Test
  public void testServletName() {

    doForText("""
                <!DOCTYPE web-app
                        PUBLIC "-//Sun Microsystems, Inc.//DTD Web Application 2.3//EN"
                        "http://java.sun.com/j2ee/dtds/web-app_2_3.dtd">
                <web-app>

                    <servlet>
                        <s<caret>
                    </servlet>
                </web-app>""",

              """
                <!DOCTYPE web-app
                        PUBLIC "-//Sun Microsystems, Inc.//DTD Web Application 2.3//EN"
                        "http://java.sun.com/j2ee/dtds/web-app_2_3.dtd">
                <web-app>

                    <servlet>
                        <servlet-name
                    </servlet>
                </web-app>""");
  }

  @Test
  public void testPrefix() {
    doForText("""
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                    <ann<caret>
                </xs:schema>""",

              """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema">
                    <xs:annotation
                </xs:schema>""");
  }

  @Test
  public void testInvalidXmlException() {
    doForText("""
                <schema xmlns="http://www.w3.org/2001/XMLSchema">
                  <element name="foo"><<caret></element>>
                  </element>
                </schema>""",

              """
                <schema xmlns="http://www.w3.org/2001/XMLSchema">
                  <element name="foo"><</element>>
                  </element>
                </schema>""");
  }

  private void doForText(String before, String after) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.xml", before);
    myFixture.complete(CompletionType.SMART);
    myFixture.checkResult(after);
  }

  private void doTest(String[] files, String... items) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFiles(files);
    LookupElement[] elements;
    try {
      CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_SMART_TYPE_COMPLETION = false;
      elements = myFixture.complete(CompletionType.SMART);
    }
    finally {
      CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_SMART_TYPE_COMPLETION = true;
    }
    assert elements != null;
    List<String> strings = ContainerUtil.map(elements, LookupElement::getLookupString);
    assertEquals(Arrays.asList(items), strings);
  }


  @BeforeEach
  void setUp() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.setTestDataPath(getTestDataPath());
    ExternalResourceManagerExBase.registerResourceTemporarily("http://java.sun.com/j2ee/dtds/web-app_2_3.dtd",
                                                              getTestDataPath() + "/web-app_2_3.dtd", myFixture.getTestRootDisposable());
  }

  private String getBasePath() {
    return "/xml/tests/testData/smartCompletion";
  }

  private String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + getBasePath();
  }

}
