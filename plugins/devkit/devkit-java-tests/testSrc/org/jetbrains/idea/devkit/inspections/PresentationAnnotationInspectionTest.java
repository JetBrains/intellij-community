// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections;

import com.intellij.icons.AllIcons;
import com.intellij.ide.presentation.Presentation;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$CONTENT_ROOT/testData/inspections/presentation")
@TestApplication
public class PresentationAnnotationInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "inspections/presentation", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(Presentation.class));
      moduleBuilder.addLibrary("platform-util-ui", PathUtil.getJarPathForClass(AllIcons.class));
    });

  @BeforeEach
  void setUp() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(PresentationAnnotationInspection.class);
  }

  @Test
  public void testValidIcon() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("ValidIcon.java");

    PsiReference reference = myFixture.getReferenceAtCaretPosition("ValidIcon.java");
    assertNotNull(reference);
    PsiElement resolved = ReadAction.computeBlocking(() -> reference.resolve());
    assertNotNull(resolved);

    PsiField resolvedField = assertInstanceOf(PsiField.class, resolved);
    String qualifiedName = resolvedField.getContainingClass().getQualifiedName();
    assertEquals(AllIcons.Actions.class.getCanonicalName(), qualifiedName);
  }

  @Test
  public void testInvalidIcon() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("InvalidIcon.java");
  }

  @Test
  public void testDeprecatedIcon() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("DeprecatedIcon.java");
  }

  @Test
  public void testForAbsentIconParam() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("AbsentIconParam.java");
  }
}
