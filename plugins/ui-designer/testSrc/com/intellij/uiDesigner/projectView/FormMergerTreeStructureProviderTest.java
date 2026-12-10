// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.uiDesigner.projectView;

import com.intellij.ide.projectView.impl.AbstractProjectViewPane;
import com.intellij.ide.projectView.impl.ClassesTreeStructureProvider;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.projectView.ProjectViewFixture;
import com.intellij.projectView.TestProjectTreeStructure;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiJavaFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.projectView.ProjectViewFixture.projectViewFixture;

@TestApplication
public class FormMergerTreeStructureProviderTest {
  private final TestFixture<ProjectViewFixture> projectViewFixture = projectViewFixture();

  @Test
  public void testStandardProviders() {
    ProjectViewFixture fixture = projectViewFixture.get();
    Project myProject = fixture.getProject();
    TestProjectTreeStructure myStructure = fixture.getStructure();
    final AbstractProjectViewPane pane = EdtTestUtil.runInEdtAndGet(() -> myStructure.createPane());
    myStructure.setProviders(new ClassesTreeStructureProvider(myProject),
                             new FormMergerTreeStructureProvider(myProject));

    fixture.assertStructureEqual(fixture.getPackageDirectory(), """
      PsiDirectory: package1
       PsiClass:Class1
       PsiJavaFile:Class2.java
        PsiClass:Class2
        PsiClass:Class3
       PsiJavaFile:Class4.java
       PsiFile(plain text):Form2.form
       Form:Form1
        PsiClass:Form1
        PsiFile(plain text):Form1.form
      """);

    PsiClass psiClass = ReadAction.computeBlocking(() -> ((PsiJavaFile)fixture.getPackageDirectory().findFile("Form1.java")).getClasses()[0]);
    VirtualFile virtualFile = ReadAction.computeBlocking(() -> psiClass.getContainingFile().getVirtualFile());
    EdtTestUtil.runInEdtAndWait(() -> myStructure.checkNavigateFromSourceBehaviour(psiClass, virtualFile, pane));
  }

  @Test
  public void testStandardProvidersForm1() {
    ProjectViewFixture fixture = projectViewFixture.get();
    Project myProject = fixture.getProject();
    TestProjectTreeStructure myStructure = fixture.getStructure();
    final AbstractProjectViewPane pane = EdtTestUtil.runInEdtAndGet(() -> myStructure.createPane());
    myStructure.setProviders(new ClassesTreeStructureProvider(myProject),
                             new FormMergerTreeStructureProvider(myProject));

    fixture.assertStructureEqual(fixture.getPackageDirectory(), """
      PsiDirectory: package1
       PsiClass:Class1
       PsiJavaFile:Class2.java
        PsiClass:Class2
        PsiClass:Class3
       PsiJavaFile:Class4.java
       PsiFile(plain text):Form2.form
       Form:Form1
        PsiClass:Form1
        PsiFile(plain text):Form1.form
      """);

    PsiFile psiFile = ReadAction.computeBlocking(() -> fixture.getPackageDirectory().findFile("Form1.form"));
    VirtualFile virtualFile = ReadAction.computeBlocking(() -> psiFile.getContainingFile().getVirtualFile());
    EdtTestUtil.runInEdtAndWait(() -> myStructure.checkNavigateFromSourceBehaviour(psiFile, virtualFile, pane));
  }

}
