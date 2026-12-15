// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.inspections;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.application.PathManager;
import com.intellij.ide.presentation.Presentation;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiReference;
import com.intellij.psi.util.ProjectIconsAccessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.components.JBList;
import com.intellij.util.PathUtil;
import org.jetbrains.idea.devkit.inspections.PresentationAnnotationInspection;
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil;
import org.jetbrains.uast.UField;
import org.jetbrains.uast.UastContextKt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestDataPath("$CONTENT_ROOT/testData/inspections/presentation")
@TestApplication
public class KtPresentationAnnotationInspectionTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitKtTestsUtil.TESTDATA_PATH + "inspections/presentation", true, moduleBuilder -> {
      moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList.class));
      moduleBuilder.addLibrary("platform-analysis", PathUtil.getJarPathForClass(Presentation.class));
      moduleBuilder.addLibrary("platform-util-ui", PathUtil.getJarPathForClass(AllIcons.class));
    });

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().enableInspections(PresentationAnnotationInspection.class);
  }

  @Test
  public void testValidIcon() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.testHighlighting("ValidIcon.kt");

    EdtTestUtil.runInEdtAndWait(() -> {
      PsiReference reference = myFixture.getReferenceAtCaretPosition("ValidIcon.kt");
      assertNotNull(reference);
      PsiElement resolved = reference.resolve();
      assertNotNull(resolved);

      PsiField resolvedField = assertInstanceOf(PsiField.class, resolved);
      String qualifiedName = resolvedField.getContainingClass().getQualifiedName();
      assertEquals(AllIcons.Actions.class.getCanonicalName(), qualifiedName);
    });
  }

  @Test
  public void testProjectIconsAccessorResolveIconFileInKotlin() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.copyFileToProject("customIcon.svg");
      myFixture.configureByFile("CustomIcon.kt");
      PsiElement element = myFixture.getElementAtCaret();
      UField uElement = UastContextKt.toUElement(element, UField.class);

      VirtualFile iconFile = ProjectIconsAccessor.getInstance(myFixture.getProject()).resolveIconFile(uElement.getUastInitializer());
      assertNotNull(iconFile);
      assertEquals("customIcon.svg", iconFile.getName());
    });
  }
}
