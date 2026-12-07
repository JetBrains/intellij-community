/*
 * Copyright 2007 Sascha Weinreuter
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.intellij.plugins.relaxNG;

import com.intellij.javaee.ExternalResourceManagerEx;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.plugins.testUtil.CopyFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.intellij.plugins.relaxNG.RelaxNgTestFixtureKt.relaxNgFixture;

@TestApplication
public class RngXmlHighlightingTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private final TestFixture<RelaxNgTestFixture> relaxNg = relaxNgFixture(codeInsightFixture, "highlighting");

  @BeforeEach
  void setUp(@TestDisposable Disposable disposable) {
    WriteAction.runAndWait(() -> {
      ExternalResourceManagerExBase
        .registerResourceTemporarily("urn:test:simple.rng", RelaxNgTestFixture.toAbsolutePath("highlighting/simple.rng"), disposable);
      ExternalResourceManagerExBase.registerResourceTemporarily("urn:test:addressBook", RelaxNgTestFixture.toAbsolutePath("highlighting/rnc/addressbook.rnc"),
                                                    disposable);
      //m.addResource("http://www.w3.org/1999/XSL/Transform", RelaxNgTestFixture.toAbsolutePath("highlighting/relaxng.rng"));
      ExternalResourceManagerExBase.registerResourceTemporarily("http://www.w3.org/1999/XSL/Format", RelaxNgTestFixture.toAbsolutePath("highlighting/rnc/fo/main.rnc"),
                                                    disposable);
      ExternalResourceManagerExBase.registerResourceTemporarily("http://docbook.org/ns/docbook", RelaxNgTestFixture.toAbsolutePath("highlighting/docbook.rng"),
                                                    disposable);
      ExternalResourceManagerExBase.registerResourceTemporarily("urn:intelliForm:AttachmentFilter",
                                                    RelaxNgTestFixture.toAbsolutePath("highlighting/attachment-filter.rng"), disposable);
      ExternalResourceManagerExBase
        .registerResourceTemporarily("http://www.w3.org/1999/xhtml", RelaxNgTestFixture.toAbsolutePath("highlighting/html5/xhtml5.rnc"), disposable);

      List<String> list = new ArrayList<>();
      list.add("urn:intelliForm:Spaces");
      list.add("http://www.w3.org/1999/xlink");
      list.add("http://www.w3.org/2000/svg");
      list.add("http://www.ascc.net/xml/schematron");
      list.add("http://www.w3.org/2000/svg");
      list.add("http://www.w3.org/1998/Math/MathML");
      list.add("http://www.w3.org/1999/02/22-rdf-syntax-ns#");
      list.add("http://nwalsh.com/xmlns/schema-control/");
      list.add("http://xml.apache.org/fop/extensions");
      list.add("http://www.antennahouse.com/names/XSL/Extensions");
      list.add("http://www.renderx.com/XSL/Extensions");
      list.add("http://relaxng.org/ns/compatibility/annotations/1.0");
      ExternalResourceManagerEx.getInstanceEx().addIgnoredResources(list, disposable);

      ModuleRootModificationUtil.updateModel(relaxNg.get().getFixture().getModule(), model -> {
        model.addContentEntry(relaxNg.get().getFixture().getTempDirFixture().getFile(""));
      });
    });
  }

  @Test
  public void testSimpleElement() {
    relaxNg.get().doHighlightingTest("simple-element_1.xml");
  }

  @Test
  public void testOptionalElement() {
    relaxNg.get().doHighlightingTest("optional-element_1.xml");
  }

  @Test
  public void testSimpleAttribute() {
    relaxNg.get().doHighlightingTest("simple-attribute_1.xml");
  }

  @Test
  public void testSimpleAttributeMissing() {
    relaxNg.get().doHighlightingTest("simple-attribute_2.xml");
  }

  @Test
  public void testOptionalAttribute() {
    relaxNg.get().doHighlightingTest("optional-attribute_1.xml");
    relaxNg.get().doHighlightingTest("optional-attribute_2.xml");
  }

  @Test
  public void testFixedAttribute() {
    relaxNg.get().doHighlightingTest("fixed-attribute_1.xml");
  }

  @Test
  public void testFixedAttributeIllegal() {
    relaxNg.get().doHighlightingTest("fixed-attribute_2.xml");
  }

  @Test
  public void testValueChoice1() {
    relaxNg.get().doHighlightingTest("value-choice-1.xml");
  }

  @Test
  public void testValueChoice2() {
    relaxNg.get().doHighlightingTest("value-choice-2.xml");
  }

  @Test
  public void testTokenDatatype() {
    relaxNg.get().doHighlightingTest("token-datatype.xml");
  }

  @Test
  public void testAttributeChoice1() {
    relaxNg.get().doHighlightingTest("attribute-choice-1.xml");
  }

  @Test
  public void testAttributeChoice2() {
    relaxNg.get().doHighlightingTest("attribute-choice-2.xml");
  }

  @Test
  public void testAttributeChoice3() {
    relaxNg.get().doHighlightingTest("attribute-choice-3.xml");
  }

  @Test
  public void testNestedFragment() {
    relaxNg.get().doHighlightingTest("nested-fragment.xml");
  }

  @Test
  public void testNestedFragment2() {
    relaxNg.get().getFixture().copyFileToProject("jpdl-3.1.xsd");
    relaxNg.get().doHighlightingTest("nested-fragment-2.xml");
  }

  @Test
  public void testDocbookExample() {
    relaxNg.get().doHighlightingTest("mybook.xml");
  }

  @Test
  public void testMissingAttributeRnc() {
    relaxNg.get().doHighlightingTest("rnc/missing-attribute.xml");
  }

  @Test
  public void testValidRnc() {
    relaxNg.get().doHighlightingTest("rnc/valid-rnc.xml");
  }

  @CopyFile({"rnc/include.rnc", "rnc/included.rnc"})
  @Test
  public void testValidIncludeRnc() {
    relaxNg.get().doHighlightingTest("rnc/valid-rnc-include.xml");
  }

  @Test
  public void testBadElementRnc() {
    relaxNg.get().doHighlightingTest("rnc/bad-element.xml");
  }

  @Test
  public void testRngSchema() {
    relaxNg.get().doHighlightingTest("relaxng.rng");
  }

  @Test
  public void testNestedComposite() {
    relaxNg.get().doHighlightingTest("nested-composite.rng");
  }

  @Test
  public void testXsltSchema() {
    relaxNg.get().doHighlightingTest("xslt.rng");
  }

  @Test
  public void testXslFoRncSchema() {
    relaxNg.get().doHighlightingTest("rnc/fo/fo-test.xml");
  }

  @Test
  public void testFoFromDocbook() {
    relaxNg.get().doHighlightingTest("rnc/fo/mybook.fo");
  }

  @Test
  public void testDocBookSchema() {
    relaxNg.get().doHighlightingTest("docbook.rng");
  }

  @Test
  public void testHtml5() {
    relaxNg.get().doHighlightingTest("Html5.xml");
  }

  @Test
  public void testHtml5_2() {
    relaxNg.get().doHighlightingTest("Html5_2.xml");
  }
}
