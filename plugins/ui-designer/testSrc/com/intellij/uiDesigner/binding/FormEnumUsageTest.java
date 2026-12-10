// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.uiDesigner.binding;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiEnumConstant;
import com.intellij.psi.PsiField;
import com.intellij.psi.search.ProjectScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FormEnumUsageTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(projectFixture, PluginPathManager.getPluginHomePath("ui-designer") + "/testData");

  private VirtualFile myTestProjectRoot;

  @BeforeEach
  void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    String root = PluginPathManager.getPluginHomePath("ui-designer") + "/testData/binding/" + fixture.getTestName(true);
    PsiTestUtil.removeAllRoots(fixture.getModule(), IdeaTestUtil.getMockJdk17());
    myTestProjectRoot = fixture.createTestProjectStructure(root);
  }

  @AfterEach
  void tearDown() {
    myTestProjectRoot = null;
  }

  @Test
  public void testEnumUsage() throws IncorrectOperationException {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project myProject = fixture.getProject();
    IdeaTestUtil.setProjectLanguageLevel(fixture.getJavaFacade().getProject(), LanguageLevel.JDK_1_5);
    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(myProject, () -> {
        try {
          fixture.createFile(fixture.getModule(), myTestProjectRoot, "PropEnum.java", "public enum PropEnum { valueA, valueB }");
          fixture.createFile(fixture.getModule(), myTestProjectRoot, "CustomComponent.java",
                             "public class CustomComponent extends JLabel { private PropEnum e; public PropEnum getE() { return e; } public void setE(E newE) { e = newE; } }");
        }
        catch (Exception e) {
          fail(e.getMessage());
        }
      }, "", null);
    });

    PsiClass enumClass = ReadAction.computeBlocking(() -> fixture.getJavaFacade().findClass("PropEnum", ProjectScope.getAllScope(myProject)));
    PsiField valueBField = ReadAction.computeBlocking(() -> enumClass.findFieldByName("valueB", false));
    assertNotNull(valueBField);
    assertTrue(valueBField instanceof PsiEnumConstant);
    final PsiClass componentClass = ReadAction.computeBlocking(() -> fixture.getJavaFacade().findClass("CustomComponent", ProjectScope.getAllScope(myProject)));
    assertNotNull(componentClass);

    assertEquals(1, ReadAction.computeBlocking(() -> ReferencesSearch.search(componentClass).findAll()).size());

    assertEquals(1, ReadAction.computeBlocking(()->ReferencesSearch.search(valueBField).findAll()).size());
  }

}
