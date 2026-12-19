/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.java.codeInsight;

import com.intellij.codeInsight.generation.GenerateMembersUtil;
import com.intellij.codeInsight.generation.GenerationInfo;
import com.intellij.codeInsight.generation.GetterSetterPrototypeProvider;
import com.intellij.codeInsight.generation.GetterTemplatesManager;
import com.intellij.codeInsight.generation.PsiGenerationInfo;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElementFactory;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiModifier;
import com.intellij.psi.PsiTypes;
import com.intellij.psi.codeStyle.JavaCodeStyleSettings;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.java.generate.template.TemplateResource;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GenerateMembersUtilTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor());
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData");

  @NonNls private static final String BASE_PATH = "/codeInsight/generateMembersUtil/";

  @Test
  public void testBeforeInner() {
    doTest();
  }

  @Test
  public void testNoExtraEmptyLine() {
    doTest();
  }

  @Test
  public void testNoRemoveComment() { doTest(); }

  @Test
  public void testSCR5798() { doTest(); }

  @Test
  public void testSCR6491() { doTest(); }
  @Test
  public void testSCR6491_1() { doTest(); }
  @Test
  public void testSCR6491_2() { doTest(); }

  @Test
  public void testCaretAtDeclaration() { doTest(); }
  @Test
  public void testCaretAfterComment() { doTest(); }

  private void doTest() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(BASE_PATH + myFixture.getTestName(false) + ".java");
    myFixture.runInCommand(() -> {
      PsiElementFactory factory = JavaPsiFacade.getElementFactory(myFixture.getProject());
      PsiMethod method = factory.createMethod("foo", PsiTypes.voidType());
      int offset = myFixture.getEditor().getCaretModel().getOffset();
      List<GenerationInfo> list = Collections.singletonList(new PsiGenerationInfo<>(method));
      List<GenerationInfo> members =
        WriteAction.compute(() -> GenerateMembersUtil.insertMembersAtOffset(myFixture.getFile(), offset, list));
      members.get(0).positionCaret(myFixture.getEditor(), true);
      myFixture.checkResultByFile(BASE_PATH + myFixture.getTestName(false) + "_after.java", true);
    });
  }

  @Test
  public void testSetupGeneratedMethodNotOverridingInitialBody() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.runInCommand(() -> {
      String methodText = "public void tearDown() {\n //comment\n }";
      PsiElementFactory factory = JavaPsiFacade.getElementFactory(myFixture.getProject());
      PsiMethod method = factory.createMethodFromText(methodText, null);
      GenerateMembersUtil.setupGeneratedMethod(method);
      assertEquals(methodText, method.getText());
    
      //empty template
      PsiJavaFile file = (PsiJavaFile)PsiFileFactory.getInstance(myFixture.getProject())
        .createFileFromText(JavaLanguage.INSTANCE, "class A {void foo() {}}\n class B extends A {void foo() {}\n}");

      ApplicationManager.getApplication().runWriteAction(() -> {
        PsiMethod newMethod = file.getClasses()[1].getMethods()[0];
        GenerateMembersUtil.setupGeneratedMethod(newMethod);
        assertEquals("""
                       @Override void foo() {
                           super.foo();
                           }""", newMethod.getText());
      });
    });
  }

  @Test
  public void testSetupGeneratedMethodExcludingRedundantThrown() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.runInCommand(() -> {
      PsiJavaFile file = (PsiJavaFile)PsiFileFactory.getInstance(myFixture.getProject())
        .createFileFromText(JavaLanguage.INSTANCE, "class A {void foo() {}}\n class B extends A {void foo() throws Exception {}\n}");

      ApplicationManager.getApplication().runWriteAction(() -> {
        PsiMethod newMethod = file.getClasses()[1].getMethods()[0];
        GenerateMembersUtil.setupGeneratedMethod(newMethod);
        assertEquals("""
                       @Override void foo()  {
                           super.foo();
                           }""", newMethod.getText());
      });
    });
  }

  /**
   * A reader of the draft, such as a filter of completion items, sees the visibility of the generated method.
   * The draft still becomes the method that the one-step generation gives.
   */
  @Test
  public void testDraftOfGetterAndSetterHasTheVisibilityOfThePrototype() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass aClass = myFixture.addClass("class DraftSample { private int count; private static String name; }");
    JavaCodeStyleSettings settings = JavaCodeStyleSettings.getInstance(aClass.getContainingFile());
    String oldVisibility = settings.VISIBILITY;
    try {
      for (String visibility : List.of(PsiModifier.PUBLIC, PsiModifier.PACKAGE_LOCAL, PsiModifier.PRIVATE)) {
        settings.VISIBILITY = visibility;
        ReadAction.runBlocking(() -> {
          for (PsiField field : aClass.getFields()) {
            for (boolean getter : new boolean[]{true, false}) {
              GenerateMembersUtil.PrototypeDraft draft =
                Objects.requireNonNull(GetterSetterPrototypeProvider.generateGetterSetterDraft(field, getter, false));
              assertEquals(visibility, draft.getVisibility());
              assertTrue(draft.getDraft().hasModifierProperty(visibility), draft.getDraft().getText());
              PsiMethod expected =
                getter ? GenerateMembersUtil.generateGetterPrototype(field) : GenerateMembersUtil.generateSetterPrototype(field);
              assertEquals(expected.getText(), draft.finish().getText());
            }
          }
        });
      }
    }
    finally {
      settings.VISIBILITY = oldVisibility;
    }
  }

  /**
   * A template can write a modifier with a Unicode escape. The lexer reads {@code static\u0020public} as two modifiers.
   * The draft must not get a second visibility modifier.
   */
  @Test
  public void testDraftOfTemplateWithUnicodeEscapeHasOneVisibilityModifier() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass aClass = myFixture.addClass("class EscapeSample { private static int count; }");
    PsiField field = ReadAction.computeBlocking(() -> aClass.getFields()[0]);
    JavaCodeStyleSettings settings = JavaCodeStyleSettings.getInstance(aClass.getContainingFile());
    String oldVisibility = settings.VISIBILITY;
    GetterTemplatesManager manager = GetterTemplatesManager.getInstance();
    String oldDefaultTemplateName = manager.getState().defaultTemplateName;
    TemplateResource template =
      new TemplateResource("UnicodeEscape", "static\\u0020public int getCount() { return count; }", false);
    manager.addTemplate(template);
    manager.setDefaultTemplate(template);
    try {
      settings.VISIBILITY = PsiModifier.PUBLIC;
      ReadAction.runBlocking(() -> {
        GenerateMembersUtil.PrototypeDraft draft =
          Objects.requireNonNull(GetterSetterPrototypeProvider.generateGetterSetterDraft(field, true, false));
        String finished = draft.finish().getText();
        assertEquals(GenerateMembersUtil.generateGetterPrototype(field).getText(), finished);
        assertEquals(finished.indexOf("public"), finished.lastIndexOf("public"), finished);
      });
    }
    finally {
      settings.VISIBILITY = oldVisibility;
      manager.getState().defaultTemplateName = oldDefaultTemplateName;
      manager.getState().templates.remove(template);
    }
  }

  /**
   * The prototype of a field with array brackets after its name gets the type text of the field without these brackets.
   * A reader of the draft, such as a filter of completion items, sees the types of the prototype.
   */
  @Test
  public void testDraftOfFieldWithBracketsAfterNameHasTheTypesOfThePrototype() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiClass aClass = myFixture.addClass("class BracketsSample { private String values[]; }");
    PsiField field = ReadAction.computeBlocking(() -> aClass.getFields()[0]);
    ReadAction.runBlocking(() -> {
      GenerateMembersUtil.PrototypeDraft getter =
        Objects.requireNonNull(GetterSetterPrototypeProvider.generateGetterSetterDraft(field, true, false));
      String draftReturnType = Objects.requireNonNull(getter.getDraft().getReturnType()).getCanonicalText();
      assertEquals(draftReturnType, Objects.requireNonNull(getter.getReturnType()).getCanonicalText());
      PsiMethod finishedGetter = getter.finish();
      assertEquals(Objects.requireNonNull(finishedGetter.getReturnType()).getCanonicalText(), draftReturnType);
      assertEquals(GenerateMembersUtil.generateGetterPrototype(field).getText(), finishedGetter.getText());

      GenerateMembersUtil.PrototypeDraft setter =
        Objects.requireNonNull(GetterSetterPrototypeProvider.generateGetterSetterDraft(field, false, false));
      String draftParameterType = setter.getDraft().getParameterList().getParameters()[0].getType().getCanonicalText();
      assertTrue(setter.hasSignatureOfPrototype());
      PsiMethod finishedSetter = setter.finish();
      assertEquals(finishedSetter.getParameterList().getParameters()[0].getType().getCanonicalText(), draftParameterType);
      assertEquals(GenerateMembersUtil.generateSetterPrototype(field).getText(), finishedSetter.getText());
    });
  }
}
