// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.uiDesigner.make;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiFile;
import com.intellij.psi.search.ProjectScope;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.uiDesigner.compiler.FormErrorInfo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class FormSourceCodeGeneratorTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), true);

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(projectFixture, PluginPathManager.getPluginHomePath("ui-designer") + "/testData");

  private VirtualFile myTestProjectRoot;
  private String testDataRoot;
  private FormSourceCodeGenerator myGenerator;

  @BeforeEach
  void setUp() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    testDataRoot = PluginPathManager.getPluginHomePath("ui-designer") + "/testData/sourceCodeGenerator/" + fixture.getTestName(true);
    PsiTestUtil.removeAllRoots(fixture.getModule(), IdeaTestUtil.getMockJdk17());
    myTestProjectRoot = fixture.createTestProjectStructure(testDataRoot);
    myGenerator = new FormSourceCodeGenerator(fixture.getProject(), false);
  }

  @AfterEach
  void tearDown() {
    myGenerator = null;
    myTestProjectRoot = null;
  }

  @Test
  public void testSimple() { doTest(); }
  @Test
  public void testCustomCreateComponent() { doTest(); }
  @Test
  public void testCustomComponentReferencedInConstructor() { doTest(); }
  @Test
  public void testMethodCallInConstructor() { doTest(); }
  @Test
  public void testMultipleConstructors() { doTest(); }
  @Test
  public void testConstructorsCallingThis() { doTest(); }
  @Test
  public void testSuperCall() { doTest(); }
  @Test
  public void testDuplicateSetupCall() { doTest(); }
  @Test
  public void testSetupCallWithComments() { doTest(); }
  @Test
  public void testInitializerWithComments() { doTest(); }
  @Test
  public void testTitledBorder() { doTest(); }
  @Test
  public void testBorderNullTitle() { doTest(); }
  @Test
  public void testTitleFromBundle() { doTest(); }
  @Test
  public void testNoI18nTextProperty() { doTest(); }
  @Test
  public void testNoI18nBorderTitle() { doTest(); }
  @Test
  public void testNoI18nMixed() { doTest(); }
  @Test
  public void testButtonGroup() { doTest(); }
  @Test
  public void testButtonGroupNoMembers() { doTest(); }
  @Test
  public void testEnumProperty() { doTest(); }
  @Test
  public void testEnumPropertyInvalidConstant() { doTest(); }
  @Test
  public void testBorderLayout() { doTest(); }

  @Test
  public void testButtonGroupInvalidName() {
    doErrorTest("Field \"myButtonGroup = null; java.lang.System.exit(0); myButtonGroup\" does not exist in class \"BindingTest\"");
  }

  @Test
  public void testComponentInvalidClassName() {
    doErrorTest("\"java.lang.Object o = java.lang.System.getProperties(); //\" is not a valid class name");
  }

  @Test
  public void testBorderLayoutInvalidConstraint() {
    doErrorTest("\"North); EVIL.RUN(); //\" is not a valid BorderLayout constraint");
  }

  @Test
  public void testTitledBorderInternal() {
    PlatformTestUtil.withSystemProperty(ApplicationManagerEx.IS_INTERNAL_PROPERTY, "true", () -> doTest());
  }

  /**
   * Checks that the generator reports the error and does not change the bound class.
   */
  private void doErrorTest(String expectedError) {
    String textBefore = getBindingTestText();
    generate();
    assertEquals(textBefore, getBindingTestText());
    assertThat(myGenerator.getErrors()).extracting(FormErrorInfo::getErrorMessage).containsExactly(expectedError);
  }

  private String getBindingTestText() {
    return ReadAction.computeBlocking(() -> {
      HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
      return fixture.getJavaFacade().findClass("BindingTest", ProjectScope.getAllScope(fixture.getProject())).getContainingFile().getText();
    });
  }

  private void generate() {
    Project myProject = heavyFixture.get().getProject();
    VirtualFile form = myTestProjectRoot.findChild("Test.form");
    assertNotNull(form);
    EdtTestUtil.runInEdtAndWait(() -> {
      CommandProcessor.getInstance().executeCommand(myProject, () -> {
        try {
          ApplicationManager.getApplication().runWriteAction(() -> myGenerator.generate(form));
        }
        catch (Exception e) {
          fail(e.getMessage());
        }
      }, "", null);
    });
  }

  private void doTest() {
    Project myProject = heavyFixture.get().getProject();
    generate();

    if (!myGenerator.getErrors().isEmpty()) {
      fail(myGenerator.getErrors().stream().map(x -> x.getErrorMessage()).collect(Collectors.joining("\n")));
    }

    PsiClass bindingTestClass = ReadAction.computeBlocking(() -> heavyFixture.get().getJavaFacade().findClass("BindingTest", ProjectScope.getAllScope(myProject)));
    PsiFile psiFile = ReadAction.computeBlocking(() -> bindingTestClass.getContainingFile());

    ReadAction.runBlocking(() -> PsiTestUtil.checkFileStructure(psiFile));

    String text = StringUtil.convertLineSeparators(ReadAction.computeBlocking(() -> psiFile.getText()));

    Path expectedFile = Path.of(testDataRoot, "BindingTest.java.after");
    assertTrue(Files.isRegularFile(expectedFile), "Expected file is supposed to be on disk: " + expectedFile);

    PlatformTestUtil.assertSameLinesWithFile(expectedFile.toString(), text);
  }
}
