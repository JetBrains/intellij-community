// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.ant;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.lang.ant.config.AntConfigurationBase;
import com.intellij.lang.ant.dom.AntDomMacrodefAttribute;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.PomTargetPsiElement;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.xml.DomElement;
import com.intellij.util.xml.DomTarget;
import com.intellij.util.xml.DomUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class AntResolveTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(projectFixture, getTestDataPath());

  @Test
  public void testDefaultTarget() throws Exception {
    doTargetTest();
  }

  @Test
  public void testSingleDependsTarget() throws Exception {
    doTargetTest();
  }

  @Test
  public void testMultipleDependsTarget() throws Exception {
    doTargetTest();
  }

  @Test
  public void testMultipleDependsTarget1() throws Exception {
    doTargetTest();
  }

  @Test
  public void testMultipleDependsTarget2() throws Exception {
    doTargetTest();
  }

  @Test
  public void testAntCall() throws Exception {
    doTargetTest();
  }

  @Test
  public void testPropValueInAttribute() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute1() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute2() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute3() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute4() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute5() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute6() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute7() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute8() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttribute9() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeA() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeB() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeC() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeD() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeE() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropValueInAttributeF() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testExecProperty() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testExecProperty1() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testFailProperty() throws Exception {
    PsiReference ref = configure();
    PsiElement elem = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(elem == null);
  }

  @Test
  public void testFailProperty1() throws Exception {
    PsiReference ref = configure();
    PsiElement elem = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(elem == null);
  }

  @Test
  public void testEnvPropertyW() throws Exception {
    if (SystemInfo.isWindows) doPropertyTestExpectReferenceUnresolved();
  }

  @Test
  public void testEnvPropertyU() throws Exception {
    if (SystemInfo.isUnix) doPropertyTestExpectReferenceUnresolved();
  }

  @Test
  public void testEnvProperty1W() throws Exception {
    if (SystemInfo.isWindows) doPropertyTest();
  }

  @Test
  public void testEnvProperty1U() throws Exception {
    if (SystemInfo.isUnix) doPropertyTest();
  }

  @Test
  public void testNonExistingEnvProperty() throws Exception {
    boolean isNull = false;
    final PsiReference ref = configure();
    if (ReadAction.computeBlocking(() -> ref.resolve()) == null) {
      isNull = true;
    }
    assertTrue(isNull);
  }

  @Test
  public void testNonExistingEnvProperty1() throws Exception {
    boolean isNull = false;
    final PsiReference ref = configure();
    if (ReadAction.computeBlocking(() -> ref.resolve()) == null) {
      isNull = true;
    }
    assertTrue(isNull);
  }

  @Test
  public void testRefid() throws Exception {
    PsiReference ref = configure();
    assertNotNull(ReadAction.computeBlocking(() -> ref.resolve()));
  }

  @Test
  public void testIndirectRefid() throws Exception {
    PsiReference ref = configure();
    assertNotNull(ReadAction.computeBlocking(() -> ref.resolve()));
  }

  @Test
  public void testPredefinedProperty() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testMacroDef() throws Exception {
    doTaskTest();
  }

  @Test
  public void testNestedMacroDef() throws Exception {
    doTaskTest();
  }

  @Test
  public void testPresetDef() throws Exception {
    PsiReference ref = configure();
    assertNotNull(ReadAction.computeBlocking(() -> ref.resolve()));
  }

  @Test
  public void testPropInDependieTarget() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropInDependieTarget1() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropDefinedInIfTargetAttribute() throws Exception {
    PsiReference ref = configure();
    PsiElement property = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(property == null);
  }

  @Test
  public void testPropDefinedInUnlessTargetAttribute() throws Exception {
    PsiReference ref = configure();
    PsiElement property = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(property == null);
  }

  @Test
  public void testBuildNumber() throws Exception {
    doPropertyTest();
  }

  @Test
  public void testPropertyInMacrodefParam() throws Exception {
    PsiReference ref = configure();
    final PsiElement result = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(result instanceof PomTargetPsiElement);
    ReadAction.runBlocking(() -> {
      final PsiElement naviElem = ((DomTarget)((PomTargetPsiElement)result).getTarget()).getNavigationElement();
      final DomElement domElement = DomUtil.getDomElement(naviElem);
      assertNotNull(domElement);
      assertNotNull(domElement.getParentOfType(AntDomMacrodefAttribute.class, false));
    });
  }

  @Test
  public void testMacrodefElement() throws Exception {
    PsiReference ref = configure();
    assertNotNull(ReadAction.computeBlocking(() -> ref.resolve()));
  }

  @Test
  public void testAntFilePropertyWithContexts() throws Exception {
    final PsiReference refImporting = heavyFixture.get().configureReferenceByFile("PropertyAntFileImporting.ant");

    final PsiFile importing = ReadAction.computeBlocking(() -> refImporting.getElement().getContainingFile());
    assertTrue(importing instanceof XmlFile);

    final VirtualFile vFile = importing.getVirtualFile();
    assertTrue(vFile != null);

    final PsiReference refImported = heavyFixture.get().configureReferenceByFile("PropertyAntFileImported.ant", vFile.getParent());

    final PsiFile imported = ReadAction.computeBlocking(() -> refImported.getElement().getContainingFile());
    assertTrue(imported instanceof XmlFile);

    final VirtualFile importedVFile = imported.getVirtualFile();
    assertTrue(importedVFile != null);

    AntConfigurationBase.getInstance(heavyFixture.get().getProject()).setContextFile((XmlFile)imported, (XmlFile)importing);

    assertTrue(ReadAction.computeBlocking(() -> refImported.resolve()) != null);
    assertTrue(ReadAction.computeBlocking(() -> refImporting.resolve()) != null);
  }

  private void doTargetTest() throws Exception {
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(ReadAction.computeBlocking(
      () -> target instanceof PomTargetPsiElement && ((PomTargetPsiElement)target).getTarget().canNavigateToSource()));
  }

  private void doPropertyTest() throws Exception {
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(ReadAction.computeBlocking(() ->
      (target instanceof PomTargetPsiElement && ((PomTargetPsiElement)target).getTarget().canNavigateToSource()) ||
      (target instanceof XmlTag && ("project".equalsIgnoreCase(((XmlTag)target).getName()) || "buildnumber".equalsIgnoreCase(((XmlTag)target).getName())))
    ));
  }

  private void doPropertyTestExpectReferenceUnresolved() throws Exception {
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target == null);
  }

  private void doTaskTest() throws Exception {
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(ReadAction.computeBlocking(
      () -> target instanceof PomTargetPsiElement && ((PomTargetPsiElement)target).getTarget().canNavigateToSource()));
  }

  private static @NotNull String getTestDataPath() {
    return PluginPathManager.getPluginHomePath("ant") + "/tests/data/psi/resolve/";
  }

  private PsiReference configure() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    return fixture.configureReferenceByFile(fixture.getTestName(false) + ".ant");
  }

}
