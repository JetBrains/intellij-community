// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.kotlin.codeInsight;

import com.intellij.codeInsight.completion.CompletionContributorEP;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.openapi.application.PathManager;
import com.intellij.platform.bazel.runfiles.BazelLabel;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.common.BazelTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import com.intellij.util.xmlb.annotations.XCollection;
import org.jetbrains.idea.devkit.inspections.PluginXmlDomInspection;
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestDataPath("$CONTENT_ROOT/testData/codeInsight/pluginXml")
@TestApplication
public class KtPluginXmlFunctionalTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(getTestDataPath(), true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-util", PathUtil.getJarPathForClass(XCollection.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(CompletionContributorEP.class));
    });

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(PluginXmlDomInspection.class);
  }

  private static String getTestDataPath() {
    if (BazelTestUtil.isUnderBazelTest()) {
      var label = BazelLabel.Companion.fromString("@community//plugins/devkit/devkit-kotlin-tests:testData");
      return BazelTestUtil.getFileFromBazelRuntime(label).resolve("codeInsight/pluginXml").toString();
    }
    return PathManager.getHomePath().replace(File.separatorChar, '/') + DevkitKtTestsUtil.TESTDATA_PATH + "codeInsight/pluginXml";
  }

  @Test
  public void testLanguageAttributeHighlighting() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> configureLanguageAttributeTest(myFixture));
    myFixture.testHighlighting(true, false, false, "languageAttribute.xml", "MyLanguageAttributeEPBean.kt");
  }

  @Test
  public void testLanguageAttributeCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      configureLanguageAttributeTest(myFixture);
      myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguageAttributeEPBean.kt"));
      myFixture.configureByFile("languageAttribute.xml");

      List<LookupElement> lookupElements = Arrays.stream(myFixture.complete(CompletionType.BASIC))
        .sorted(Comparator.comparing(item -> item.getLookupString()))
        .toList();
      assertEquals(2, lookupElements.size());
      assertLookupElement(lookupElements.get(0), "MyAnonymousLanguageID", "MyLanguage.MySubLanguage");
      assertLookupElement(lookupElements.get(1), "MyLanguageID", "MyLanguage");
    });
  }

  private static void assertLookupElement(LookupElement element, String lookupString, String typeText) {
    LookupElementPresentation presentation = new LookupElementPresentation();
    element.renderElement(presentation);
    assertEquals(lookupString, presentation.getItemText());
    assertEquals(typeText, presentation.getTypeText());
  }

  private static void configureLanguageAttributeTest(JavaCodeInsightTestFixture myFixture) {
    myFixture.addClass("package com.intellij.lang; " + "public class Language { " + "  protected Language(String id) {}" + "}");
    myFixture.allowTreeAccessForFile(myFixture.copyFileToProject("MyLanguage.kt"));
  }
}
