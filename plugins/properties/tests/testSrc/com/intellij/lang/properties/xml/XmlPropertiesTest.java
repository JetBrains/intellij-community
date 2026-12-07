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

package com.intellij.lang.properties.xml;

import com.intellij.lang.properties.IProperty;
import com.intellij.lang.properties.PropertiesImplUtil;
import com.intellij.lang.properties.PropertiesReferenceManager;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class XmlPropertiesTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(PluginPathManager.getPluginHomePath("properties") + "/tests/testData/xml/");
  }

  @Test
  public void testXmlProperties() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("foo.xml");
    ReadAction.run(() -> {
      List<PropertiesFile> files = PropertiesReferenceManager.getInstance(myFixture.getProject()).findPropertiesFiles(myFixture.getModule(), "foo");
      assertEquals(1, files.size());
      PropertiesFile file = files.get(0);
      assertEquals(1, file.findPropertiesByKey("foo").size());

      List<IProperty> properties = PropertiesImplUtil.findPropertiesByKey(myFixture.getProject(), "foo");
      assertEquals(1, properties.size());
    });
  }

  @Test
  public void testWrongFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile psiFile = myFixture.configureByFile("wrong.xml");
    PropertiesFile file = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    assertNull(file);
  }

  @Test
  public void testHighlighting() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("foo.xml");
  }

  @Test
  public void testAddProperty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile = myFixture.configureByFile("foo.xml");
    final PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    assertNotNull(propertiesFile);

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });

    ReadAction.run(() -> {
      final IProperty property = propertiesFile.findPropertyByKey("kkk");
      assertNotNull(property);
      assertEquals("vvv", property.getValue());
    });
  }

  @Test
  public void testAddProperty2() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile = myFixture.configureByFile("foo.xml");
    final PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    assertNotNull(propertiesFile);

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      propertiesFile.addProperty("kkk", "vvv");
    });

    ReadAction.run(() -> {
      final IProperty property = propertiesFile.findPropertyByKey("kkk");
      assertNotNull(property);
      assertEquals("vvv", property.getValue());
    });

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      propertiesFile.addProperty("kkk2", "vvv");
    });

    ReadAction.run(() -> {
      final IProperty property2 = propertiesFile.findPropertyByKey("kkk2");
      assertNotNull(property2);
      assertEquals("vvv", property2.getValue());
    });
  }

  @Test
  public void testAddPropertyInAlphaOrder() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    final PsiFile psiFile = myFixture.configureByFile("bar.xml");
    final PropertiesFile propertiesFile = ReadAction.computeBlocking(() -> PropertiesImplUtil.getPropertiesFile(psiFile));
    assertNotNull(propertiesFile);

    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
      propertiesFile.addProperty("d", "vvv");
      propertiesFile.addProperty("a", "vvv");
      propertiesFile.addProperty("l", "vvv");
      propertiesFile.addProperty("v", "vvv");
    });
    ReadAction.run(() -> {
      assertTrue(propertiesFile.isAlphaSorted());
      assertTrue(PropertiesImplUtil.getPropertiesFile(psiFile).isAlphaSorted());
    });
  }
}
