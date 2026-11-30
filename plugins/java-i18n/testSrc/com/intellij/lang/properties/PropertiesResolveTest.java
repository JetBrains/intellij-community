// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiPolyVariantReference;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class PropertiesResolveTest {
  private static final String BASE_PATH = "testData/resolve/";

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(PluginPathManager.getPluginHomePath("java-i18n") + "/");

  @Test
  public void testJavaStringLiteral() {
    configure("C.java");
    checkNavigation();
  }
  @Test
  public void testJavaStringLiteralEscaped() {
    configure("Escaped.java");
    checkNavigation();
  }
  @Test
  public void testAnnotation() {
    configure("Annotation.java");
    checkNavigation();
  }

  @Test
  public void testPropertiesUpdating() {
    configure("C.java");

    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Editor editor = fixture.getEditor();
    final PsiPolyVariantReference reference = ReadAction.computeBlocking(() -> {
      final int offset = editor.getCaretModel().getOffset();
      final PsiReference findReference = TargetElementUtil.findReference(editor, offset);
      return assertInstanceOf(PsiPolyVariantReference.class, findReference);
    });
    assertEquals(1, ReadAction.computeBlocking(() -> reference.multiResolve(false)).length);

    final PropertiesFile propertiesFile = findPropertiesFile();
    fixture.runInCommand(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      propertiesFile.addProperty("new", "property");
    }));

    assertEquals(1, ReadAction.computeBlocking(() -> reference.multiResolve(false)).length);
  }

  private void checkNavigation() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Editor editor = fixture.getEditor();
    PsiFile file = fixture.getFile();
    ReadAction.runBlocking(() -> {
      final int offset = editor.getCaretModel().getOffset();
      final PsiElement elementAtCaret = file.findElementAt(offset);
      assertNotNull(elementAtCaret);
      final PsiElement targetElement = GotoDeclarationAction.findTargetElement(fixture.getProject(), editor, offset);
      final PropertiesFile propertiesFile = findPropertiesFile();
      final IProperty property = assertInstanceOf(IProperty.class, targetElement);
      assertEquals(property.getPropertiesFile(), propertiesFile);

      final String elementText = elementAtCaret.getText();
      final String unescapedKey = property.getUnescapedKey();
      assertNotNull(unescapedKey);
      assertTrue(elementText.contains(unescapedKey));
    });
  }

  private void configure(@NonNls final String fileName) {
    heavyFixture.get().configureByFile(BASE_PATH + fileName, BASE_PATH);
  }

  private PropertiesFile findPropertiesFile() {
    PsiFile file = heavyFixture.get().getFile();
    return ReadAction.computeBlocking(() -> (PropertiesFile)file.getContainingDirectory().findFile("myprops.properties"));
  }
}
