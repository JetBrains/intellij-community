// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.uiDesigner.binding;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.properties.psi.PropertiesFile;
import com.intellij.lang.properties.psi.Property;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.Query;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import java.util.Collection;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class FormPropertyUsageTest {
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
  public void testClassUsage() {
    Project myProject = heavyFixture.get().getProject();
    PsiClass psiClass = ReadAction.computeBlocking(() -> heavyFixture.get().getJavaFacade().findClass(JButton.class.getName(), GlobalSearchScope.allScope(myProject)));
    final Query<PsiReference> query = ReferencesSearch.search(psiClass, GlobalSearchScope.projectScope(myProject));
    final Collection<PsiReference> result = ReadAction.computeBlocking(() -> query.findAll());
    assertEquals(1, result.size());
  }

  @Test
  public void testFormPropertyUsage() {
    doPropertyUsageTest("test.properties", 960);
  }

  @Test
  public void testFormPropertyUsageForBundleInPackage() {
    doPropertyUsageTest("messages/test.properties", 876);
  }

  @Test
  public void testLocalizedPropertyUsage() {
    doPropertyUsageTest("test_ru.properties", 960);
  }

  private void doPropertyUsageTest(final String propertyFileName, int offset) {
    PropertiesFile propFile = (PropertiesFile) ReadAction.computeBlocking(() -> heavyFixture.get().getPsiManager().findFile(myTestProjectRoot.findFileByRelativePath(propertyFileName)));
    assertNotNull(propFile);
    final Property prop = (Property)ReadAction.computeBlocking(() -> propFile.findPropertyByKey("key"));
    assertNotNull(prop);
    final Query<PsiReference> query = ReferencesSearch.search(prop);
    final Collection<PsiReference> result = ReadAction.computeBlocking(() -> query.findAll());
    assertEquals(1, result.size());
    PsiReference reference = ContainerUtil.getFirstItem(result);
    assertTrue(ReadAction.computeBlocking(() -> reference.isReferenceTo(prop)));
    PsiElement resolved = ReadAction.computeBlocking(() -> reference.resolve());
    assertNotNull(resolved);
    assertTrue(ReadAction.computeBlocking(() -> prop.isEquivalentTo(resolved)));
    verifyReference(reference, "form.form", offset);
  }

  @Test
  public void testPropertyFileUsage() {
    doPropertyFileUsageTest("test.properties");
  }

  @Test
  public void testLocalizedPropertyFileUsage() {
     doPropertyFileUsageTest("test_ru.properties");
  }

  private void doPropertyFileUsageTest(final String fileName) {
    PropertiesFile propFile = (PropertiesFile) ReadAction.computeBlocking(() -> heavyFixture.get().getPsiManager().findFile(myTestProjectRoot.findChild(fileName)));
    assertNotNull(propFile);
    final Query<PsiReference> query = ReferencesSearch.search(propFile.getContainingFile());
    final Collection<PsiReference> result = ReadAction.computeBlocking(() -> query.findAll());
    assertEquals(1, result.size());
    verifyReference(ContainerUtil.getFirstItem(result), "form.form", 949);
  }

  private static void verifyReference(final PsiReference ref, final String fileName, final int offset) {
    final PsiElement element = ref.getElement();
    assertEquals(fileName, ReadAction.computeBlocking(() -> element.getContainingFile().getName()));
    int startOffset = ReadAction.computeBlocking(() -> element.getTextOffset() + ref.getRangeInElement().getStartOffset());
    assertEquals(offset, startOffset);
  }

}
