/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.intellij.codeInsight.daemon;

import com.intellij.codeInsight.daemon.impl.analysis.XmlDefaultAttributeValueInspection;
import com.intellij.codeInsight.daemon.impl.analysis.XmlDeprecatedElementInspection;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xml.analysis.XmlAnalysisBundle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class XmlInspectionsTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testDefaultAttributeValue() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDefaultAttributeValueInspection());
    myFixture.configureByText(XmlFileType.INSTANCE, "<schema xmlns=\"http://www.w3.org/2001/XMLSchema\" elementFormDefault=<warning descr=\"Redundant default attribute value assignment\">\"unqua<caret>lified\"</warning>>\n" +
                                                    "</schema>");
    myFixture.checkHighlighting();
    IntentionAction action = myFixture.findSingleIntention(XmlAnalysisBundle.message("xml.quickfix.remove.attribute.family") + " e");
    myFixture.launchAction(action);
    myFixture.checkResult("<schema xmlns=\"http://www.w3.org/2001/XMLSchema\">\n" +
                          "</schema>");
  }

  @Test
  public void testHtmlFromRncSchema() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDefaultAttributeValueInspection());
    myFixture.configureByText(HtmlFileType.INSTANCE, """
      <!DOCTYPE html>
      <html lang="en">
      <head>
          <meta charset="UTF-8">
          <title>Title</title>
      </head>
      <body>
      <form action="index.php">
          <input type="hidden" name="name_1" value="val_1">
          <input type="hidden" name="name_2" value="val_2">
          <button type="button">Proper js button</button>
          <button type="submit">Proper submit button</button>
          <button>Behave as submit when missing type="button"</button>
      </form>
      </body>
      </html>
      """);
    myFixture.checkHighlighting();
  }

  @Test
  public void testDefaultAttributeInHtml() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDefaultAttributeValueInspection());
    myFixture.configureByText(HtmlFileType.INSTANCE, "<input type=\"text\"/>");
    myFixture.checkHighlighting();
  }

  @Test
  public void testRequiredFixedAttribute() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDefaultAttributeValueInspection());
    myFixture.testHighlighting("def.xml", "def.xsd");
  }

  @Test
  public void testEmptyDefaultAttributeValue() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDefaultAttributeValueInspection());
    myFixture.addFileToProject("foo.xsd", """
      <schema xmlns="http://www.w3.org/2001/XMLSchema" targetNamespace="def/attr">
        <element name="foo">
          <complexType>
            <attribute name="bar" default=""/>
          </complexType>
        </element>
      </schema>""");
    myFixture.configureByText("foo.xml", "<foo xmlns=\"def/attr\" bar=/>");
    myFixture.doHighlighting();
  }

  @Test
  public void testDeprecations() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new XmlDeprecatedElementInspection());
    myFixture.testHighlighting("deprecated.xml", "deprecated.xsd");
  }

  @Test
  public void testCDataEndHighlightingXml() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("cdataEndHighlighting.xml");
  }

  @Test
  public void testCDataEndHighlightingHtml() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("cdataEndHighlighting.html");
  }

  private String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/xml";
  }
}
