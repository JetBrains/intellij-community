// Copyright 2000-2024 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.idea.devkit.codeInsight;

import com.intellij.codeInsight.completion.PrioritizedLookupElement;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.module.JavaModuleType;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.PathUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.idea.devkit.DevkitJavaTestsUtil;
import org.jetbrains.idea.devkit.inspections.PluginXmlDomInspection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.BeforeEach;

import java.util.List;

import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$CONTENT_ROOT/testData/codeInsight/contentDependencyDescriptor")
@TestApplication
public class PluginXmlContentDependencyDescriptorTest {
  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaModuleCodeInsightFixture(PathManager.getHomePath() + DevkitJavaTestsUtil.TESTDATA_PATH + "codeInsight/contentDependencyDescriptor");

  private String testMethodName;

  @BeforeEach
  void setUpTestName(TestInfo testInfo) {
    testMethodName = PlatformTestUtil.getTestName(testInfo.getTestMethod().orElseThrow().getName(), true);
  }

  @NonNls
  private static final String MAIN_MODULE_NAME = "mainModule";

  @Test
  public void testEmptyContentDependenciesHighlighting() {
    doHighlightingTest(ArrayUtil.EMPTY_STRING_ARRAY);
  }

  @Test
  public void testDependencyDescriptorHighlighting() {
    doHighlightingTest();
  }

  @Test
  public void testContentDescriptorModuleNameCompletion() {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    setupModules("anotherModule");

    myFixture.configureFromTempProjectFile(MAIN_MODULE_NAME + "/META-INF/plugin.xml");
    myFixture.completeBasic();
    List<String> lookupElements = myFixture.getLookupElementStrings();
    assertThat(lookupElements).containsExactlyInAnyOrder("mainModule/sub-descriptor", "anotherModule", "anotherModule/secondary-descriptor");

    LookupElementPresentation mainModuleSubDescriptor = getLookupElementPresentation("mainModule/sub-descriptor");
    assertTrue(mainModuleSubDescriptor.isItemTextBold());
    //noinspection SpellCheckingInspection
    assertEquals("mypackage", mainModuleSubDescriptor.getTypeText());
    assertPrioritizedLookupElement("mainModule/sub-descriptor", 200.0);

    final LookupElementPresentation anotherModule = getLookupElementPresentation("anotherModule");
    assertEquals(AllIcons.Nodes.Module, anotherModule.getIcon());
    assertFalse(anotherModule.isItemTextBold());
    //noinspection SpellCheckingInspection
    assertEquals("mypackage.subpackage", anotherModule.getTypeText());

    final LookupElementPresentation anotherModuleSecondary = getLookupElementPresentation("anotherModule/secondary-descriptor");
    assertTrue(anotherModuleSecondary.isItemTextBold());
  }

  @Test
  public void testContentDescriptorHighlighting() {
    doHighlightingTest();
  }

  @Test
  public void testContentDescriptorDuplicatedHighlighting() {
    doHighlightingTest();
  }
  
  @Test
  public void testContentDescriptorLoadingAttribute() {
    doHighlightingTest("requiredModule", "onDemandModule");
  }

  @Test
  public void testContentDescriptorNoModuleDescriptorFileHighlighting() {
    doHighlightingTest();
  }

  @Test
  public void testContentDescriptorPackageMismatchHighlighting() {
    doHighlightingTest();
  }

  @Test
  public void testContentDescriptorNoPackageInMainHighlighting() {
    doHighlightingTest();
  }

  private void doHighlightingTest() {
    doHighlightingTest("anotherModule");
  }

  private void doHighlightingTest(String... dependencyModuleNames) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    setupModules(dependencyModuleNames);

    myFixture.enableInspections(new PluginXmlDomInspection());
    myFixture.testHighlighting(true, false, false, "mainModule/META-INF/plugin.xml");
  }

  private void setupModules(String... dependencyModuleNames) {
    addModule(MAIN_MODULE_NAME);
    for (String moduleName : dependencyModuleNames) {
      addModule(moduleName);
    }
  }

  private void addModule(String moduleName) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    String testName = testMethodName;

    final VirtualFile dependencyModuleRoot =
      myFixture.copyDirectoryToProject("/" + testName + "/" + moduleName, "/" + moduleName);

    Module dependencyModule = PsiTestUtil.addModule(myFixture.getProject(), JavaModuleType.getModuleType(), moduleName, dependencyModuleRoot);
    PsiTestUtil.addLibrary(dependencyModule, "editor-ui-api", PathUtil.getJarPathForClass(AnAction.class));
  }

  private LookupElementPresentation getLookupElementPresentation(String lookupString) {
    final LookupElement lookupElement = findLookupElement(lookupString);
    return LookupElementPresentation.renderElement(lookupElement);
  }

  @NotNull
  private LookupElement findLookupElement(String lookupString) {
    JavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    final LookupElement lookupElement = ContainerUtil.find(myFixture.getLookupElements(),
                                                           element -> element.getLookupString().equals(lookupString));
    assertNotNull(lookupElement, lookupString);
    return lookupElement;
  }

  private void assertPrioritizedLookupElement(String lookupString, double expectedPriority) {
    LookupElement lookupElement = findLookupElement(lookupString);
    final PrioritizedLookupElement<?> prioritizedLookupElement = lookupElement.as(PrioritizedLookupElement.CLASS_CONDITION_KEY);
    assertNotNull(prioritizedLookupElement);
    assertEquals(expectedPriority, prioritizedLookupElement.getPriority());
  }
}
