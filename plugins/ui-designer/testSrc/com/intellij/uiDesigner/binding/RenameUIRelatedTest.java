// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.uiDesigner.binding;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.search.ProjectScope;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class RenameUIRelatedTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(projectFixture, PluginPathManager.getPluginHomePath("ui-designer") + "/testData");

  private void doTest(HeavyJavaCodeInsightFixture.MultiFileAction performAction) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.doMultiFileTest("/renameUIRelated/" + fixture.getTestName(true), rootDir -> {
      IdeaTestUtil.setProjectLanguageLevel(fixture.getJavaFacade().getProject(), LanguageLevel.JDK_1_5);
      PsiTestUtil.addSourceContentToRoots(fixture.getModule(), rootDir);
    }, true, performAction);
  }

  @Test
  public void testRenameClass() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiClass aClass = heavyFixture.get().getJavaFacade().findClass("UIClass", ProjectScope.getAllScope(heavyFixture.get().getProject()));
        assertNotNull(aClass);

        new RenameProcessor(heavyFixture.get().getProject(), aClass, "NewClass", true, true).run();
      }
    });
  }

  @Test
  public void testRenameBoundField() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiClass aClass = heavyFixture.get().getJavaFacade().findClass("UIClass", ProjectScope.getAllScope(heavyFixture.get().getProject()));
        assertNotNull(aClass);
        final PsiField field = aClass.findFieldByName("UIField", false);
        assertNotNull(field);

        new RenameProcessor(heavyFixture.get().getProject(), field, "OtherName", true, true).run();
      }
    });
  }

  @Test
  public void testRenamePackage() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiPackage aPackage = JavaPsiFacade.getInstance(heavyFixture.get().getProject()).findPackage("gov");
        assertNotNull(aPackage);


        new RenameProcessor(heavyFixture.get().getProject(), aPackage, "org", true, true).run();
      }
    });
  }

  @Test
  public void testRenamePackageNested() {                     // IDEADEV-28864
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiPackage aPackage = JavaPsiFacade.getInstance(heavyFixture.get().getProject()).findPackage("org.withoutForms");
        assertNotNull(aPackage);

        new RenameProcessor(heavyFixture.get().getProject(), aPackage, "withForms", true, true).run();
      }
    });
  }

  @Test
  public void testRenamePackageWithComponentClass() {         // IDEADEV-5615
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiPackage aPackage = JavaPsiFacade.getInstance(heavyFixture.get().getProject()).findPackage("org.withoutForms");
        assertNotNull(aPackage);

        new RenameProcessor(heavyFixture.get().getProject(), aPackage, "withForms", true, true).run();
      }
    });
  }

  @Test
  public void testRenameEnumConstant() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiClass aClass = heavyFixture.get().getJavaFacade().findClass("PropEnum", ProjectScope.getAllScope(heavyFixture.get().getProject()));
        assertNotNull(aClass);
        PsiField enumConstant = aClass.findFieldByName("valueB", false);
        assertNotNull(enumConstant);

        new RenameProcessor(heavyFixture.get().getProject(), enumConstant, "newValueB", true, true).run();
      }
    });
  }

  @Test
  public void testRenameResourceBundle() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiFile file = heavyFixture.get().getPsiManager().findFile(rootDir.findChild("F1.properties"));
        assertNotNull(file);


        new RenameProcessor(heavyFixture.get().getProject(), file, "F2.properties", true, true).run();
      }
    });
  }

  @Test
  public void testRenameNestedForm() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiFile file = heavyFixture.get().getPsiManager().findFile(rootDir.findChild("p1").findChild("Form1.form"));
        assertNotNull(file);


        new RenameProcessor(heavyFixture.get().getProject(), file, "Form2.form", true, true).run();
      }
    });
  }

  @Test
  public void testRenameImage() {
    doTest(new HeavyJavaCodeInsightFixture.MultiFileAction() {
      @Override
      public void performAction(VirtualFile rootDir, VirtualFile rootAfter) {
        PsiFile file = heavyFixture.get().getPsiManager().findFile(rootDir.findFileByRelativePath("org/withoutForms/child/abstractClass.png"));
        assertNotNull(file);

        new RenameProcessor(heavyFixture.get().getProject(), file, "specificClass.png", true, true).run();
      }
    });
  }
}
