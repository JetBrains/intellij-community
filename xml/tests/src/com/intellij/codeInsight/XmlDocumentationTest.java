// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight;

import com.intellij.codeInsight.documentation.DocumentationManager;
import com.intellij.lang.documentation.DocumentationProvider;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.polySymbols.testFramework.PolySymbolsTestUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.xml.XmlFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Arrays;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.AssertionsForClassTypes.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class XmlDocumentationTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  private String testMethodName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().orElseThrow().getName();
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  @Test
  public void testXmlDoc() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doOneTest("1.xml", "display-name", "web-app_2_3.dtd");
      doOneTest("2.xml", null, "web-app_2_4.xsd");
      doOneTest("3.xml", null, "web-app_2_4.xsd", "j2ee_1_4.xsd");
      doOneTest("3_2.xml", null, "web-app_2_4.xsd", "j2ee_1_4.xsd");
      doOneTest("3_3.xml", null, "web-app_2_4.xsd", "j2ee_1_4.xsd");

      doOneTest("4.xml", "context-param", false, false, "web-app_2_4.xsd");
      doOneTest("5.xml", "aaa:context-param", false, false, "web-app_2_4.xsd");
      doOneTest("6.xsd", "xs:complexType", true, true);
      doOneTest("7.xml", "bbb");
      doOneTest("8.xml", "bbb");
      doOneTest("9.xml", "laquo");
    });
  }

  @Test
  public void testSchemaDependenciesAfterIncludedSchemaIsAdded() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      XmlFile webApp = (XmlFile)PsiManager.getInstance(myFixture.getProject()).findFile(myFixture.copyFileToProject("web-app_2_4.xsd"));
      assertNotNull(webApp);
      webApp.getDocument().getMetaData();
      PsiFile j2ee = PsiManager.getInstance(myFixture.getProject()).findFile(myFixture.copyFileToProject("j2ee_1_4.xsd"));
      assertTrue(Arrays.asList(webApp.getDocument().getMetaData().getDependencies()).contains(j2ee));
    });
  }

  @Test
  public void testXmlDocWithCData() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + ".xml", "spring-beans.xsd");
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + "2.xml", "spring-beans.xsd");
    });
  }

  @Test
  public void testXmlDoc2() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + ".xml", "web-app_2_4.xsd");
    });
  }

  @Test
  public void testXmlDoc3() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + ".xml", "hibernate-mapping-3.0.dtd");
    });
  }

  @Test
  public void testXmlDoc4() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final String testName = PlatformTestUtil.getTestName(testMethodName, false);
      doQuickDocGenerationTestWithCheckExpectedResult(testName + ".xml", testName + ".xsd");
    });
  }

  @Test
  public void testSchemaPrefix() {
    EdtTestUtil.runInEdtAndWait(() -> {
      DocumentationTestContext context = new DocumentationTestContext("SchemaPrefix.xml");
      assertEquals("XML Namespace Prefix \"xs\" (http://www.w3.org/2001/XMLSchema)", context.getQuickNavigateInfo());
    });
  }

  @Test
  public void testEntityValue() {
    EdtTestUtil.runInEdtAndWait(() -> {
      DocumentationTestContext context = new DocumentationTestContext("9.xml");
      assertEquals("\"&#171;\"", context.getQuickNavigateInfo());
    });
  }

  @Test
  public void testXmlDoc6() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final String testName = PlatformTestUtil.getTestName(testMethodName, false);
      doQuickDocGenerationTestWithCheckExpectedResult((Object)"car", testName + ".xml", testName + ".xsd");
    });
  }

  @Test
  public void testXmlDoc7() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final String testName = PlatformTestUtil.getTestName(testMethodName, false);
      doQuickDocGenerationTestWithCheckExpectedResult((Object)"$Paste", testName + ".xml", testName + ".xsd");
    });
  }

  @Test
  public void testSvgDoc() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final String testName = PlatformTestUtil.getTestName(testMethodName, false);
      doQuickDocGenerationTestWithCheckExpectedResult((Object)"rect", testName + ".svg");
    });
  }

  @Test
  public void testSvgDoc2() {
    EdtTestUtil.runInEdtAndWait(() -> {
      final String testName = PlatformTestUtil.getTestName(testMethodName, false);
      doQuickDocGenerationTestWithCheckExpectedResult((Object)"stroke-width", testName + ".svg");
    });
  }

  @Test
  public void testSvgDoc3() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + ".svg");
    });
  }

  @Test
  public void testScopeAttribute() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult(PlatformTestUtil.getTestName(testMethodName, false) + ".xml", "spring-beans.xsd");
    });
  }

  @Test
  public void testClassAttribute() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithNullExpectedResult("class.xml");
    });
  }

  @Test
  public void testXslCompletion() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithCheckExpectedResult((Object)"apply-imports", "xslCompletion.xsl");
    });
  }

  @Test
  public void testNoHtmlDocInXml() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doQuickDocGenerationTestWithNullExpectedResult("component.xml");
    });
  }

  private void doQuickDocGenerationTestWithCheckExpectedResult(final String... baseFileNames) {
    doQuickDocGenerationTestWithCheckExpectedResult(null, baseFileNames);
  }

  private void doQuickDocGenerationTestWithNullExpectedResult(final String... baseFileNames) {
    final DocumentationTestContext context = new DocumentationTestContext(baseFileNames);
    String text = context.generateDoc();
    assertThat(text).isNull();
  }

  private void doQuickDocGenerationTestWithCheckExpectedResult(Object completionVariant, final String... baseFileNames) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final DocumentationTestContext context = new DocumentationTestContext(baseFileNames);

    String text = context.generateDoc();
    assertThat(text).isNotNull();
    PolySymbolsTestUtil.checkTextByFile(myFixture, cleanupHtmlDoc(text), baseFileNames[0] + ".expected.html");

    if (completionVariant != null) {
      String completionText = context.generateDocForCompletion(completionVariant);
      assertThat(completionText).isNotNull();
      PolySymbolsTestUtil.checkTextByFile(myFixture, cleanupHtmlDoc(completionText),
                                  baseFileNames[0] + ".expected.completion.html");
    }
  }

  private static String cleanupHtmlDoc(String doc) {
    return StringUtil.convertLineSeparators(doc.replaceAll(" +\n", "\n"));
  }

  @Test
  public void testDtdDoc() {
    EdtTestUtil.runInEdtAndWait(() -> {
      doOneTest("dtd.dtd", "foo", false, true, "web-app_2_4.xsd");
      doOneTest("dtd.xml", "foo", false, true, "web-app_2_4.xsd");
    });
  }

  private void doOneTest(String fileName, String lookupObject, String... additional) {
    copyAdditionalFiles(additional);
    doOneTest(fileName, lookupObject, false, true, "web-app_2_4.xsd");
  }

  private void copyAdditionalFiles(String[] additional) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    for (String file : additional) {
      myFixture.copyFileToProject(file);
    }
  }

  private final class DocumentationTestContext {
    private final DocumentationProvider documentationProvider;
    private final PsiElement originalElement;
    private PsiElement element;
    private final PsiFile psiFile;

    private DocumentationTestContext(String... fileNames) {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      copyAdditionalFiles(fileNames);
      psiFile = myFixture.configureByFile(fileNames[0]);
      originalElement = psiFile.findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      element = DocumentationManager.getInstance(myFixture.getProject()).findTargetElement(myFixture.getEditor(), psiFile, originalElement);

      if (element == null) {
        element = originalElement;
      }

      documentationProvider = DocumentationManager.getProviderFromElement(element);
    }

    private @Nullable String generateDoc() {
      return documentationProvider.generateDoc(element, originalElement);
    }

    private @Nullable String getQuickNavigateInfo() {
      return documentationProvider.getQuickNavigateInfo(element, originalElement);
    }

    private @Nullable String generateDocForCompletion(Object completionVariant) {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      PsiElement lookupItem = documentationProvider.getDocumentationElementForLookupItem(PsiManager.getInstance(myFixture.getProject()), completionVariant,
                                                                                         originalElement);
      if (lookupItem == null && completionVariant instanceof String) {
        myFixture.completeBasic();
        lookupItem = (PsiElement)Arrays.stream(myFixture.getLookupElements())
          .filter(el -> el.getLookupString().equals(completionVariant))
          .map(el -> el.getObject())
          .filter(el -> el instanceof PsiElement)
          .findFirst()
          .orElse(null);
      }
      assert lookupItem != null;
      return documentationProvider.generateDoc(lookupItem, originalElement);
    }
  }

  private void doOneTest(String fileName,
                         String lookupObject,
                         boolean testExternal,
                         boolean testForElementUnderCaret,
                         String... additional) {
    copyAdditionalFiles(additional);
    final DocumentationTestContext context = new DocumentationTestContext(fileName);

    if (testForElementUnderCaret) {
      assertNotNull(context.generateDoc(), "inline help for " + fileName);
      if (testExternal) {
        assertNotNull(context.documentationProvider.getUrlFor(context.element, context.originalElement), "external help");
      }
    }

    if (lookupObject != null) {
      PsiElement docElement = context.documentationProvider.getDocumentationElementForLookupItem(
        context.psiFile.getManager(), lookupObject, context.originalElement);
      assertNotNull(docElement, "no element for " + fileName);
      assertNotNull(context.documentationProvider.generateDoc(docElement, context.originalElement), "inline help for lookup");
      if (testExternal) {
        assertNotNull(context.documentationProvider.getUrlFor(docElement, context.originalElement), "external help for lookup");
      }
    }
  }

  private static String getTestDataPath() {
    return PlatformTestUtil.getCommunityPath() + "/xml/tests/testData/documentation/";
  }
}