// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.propertyBased;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaTokenType;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiImplicitClass;
import com.intellij.psi.PsiJavaFile;
import com.intellij.psi.PsiJavaToken;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiTypeElement;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.impl.source.tree.ChildRole;
import com.intellij.psi.impl.source.tree.java.FieldElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.propertyBased.MadTestingAction;
import com.intellij.testFramework.propertyBased.MadTestingUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.containers.ContainerUtil;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.jetCheck.Generator;
import org.jetbrains.jetCheck.ImperativeCommand;
import org.jetbrains.jetCheck.PropertyChecker;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class JavaOutOfClassDefinitionPropertyTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testMoveMethodOutOfClassAndBack() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> {
      IdeaTestUtil.setProjectLanguageLevel(myFixture.getProject(), LanguageLevel.JDK_17, myFixture.getTestRootDisposable());
      IdeaTestUtil.setModuleLanguageLevel(myFixture.getModule(), LanguageLevel.JDK_17, myFixture.getTestRootDisposable());
    });
    Supplier<MadTestingAction> fileAction =
      MadTestingUtil.performOnFileContents(myFixture, PathManager.getHomePath(), f -> f.getName().endsWith(".java"),
                                           (env, file) -> doTestMoveMethodOutOfClassAndBack(env, file));
    EdtTestUtil.runInEdtAndWait(() -> PropertyChecker.checkScenarios(fileAction), false);
  }

  private void doTestMoveMethodOutOfClassAndBack(@NotNull ImperativeCommand.Environment env, @NotNull VirtualFile file) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    record MovedMember(SmartPsiElementPointer<PsiClass> containingClass, int memberCount, int offset) {}
    MovedMember moved = EdtTestUtil.runInEdtAndGet(() -> {
      Project project = myFixture.getProject();
      if (!isCompilable(project, file)) return null;
      myFixture.openFileInEditor(file);
      PsiJavaFile psiJavaFile = ObjectUtils.tryCast(myFixture.getFile(), PsiJavaFile.class);
      if (psiJavaFile == null) return null;
      PsiClass psiClass = findClass(file, psiJavaFile);
      if (psiClass == null || psiClass.isEnum() || psiClass.isAnnotationType() || psiClass instanceof PsiImplicitClass) return null;
      List<PsiMember> members = findMembers(psiClass);
      if (members.isEmpty()) return null;
      PsiMember psiMember = env.generateValue(Generator.sampledFrom(members.toArray(PsiMember.EMPTY_ARRAY)), "Selected member %s");
      SmartPsiElementPointer<PsiClass> classPtr = SmartPointerManager.createPointer(psiClass);
      if (!moveMemberFromClass(project, psiClass, psiMember)) return null;
      PsiClass restoredClass = Objects.requireNonNull(classPtr.getElement());
      PsiMember memberInImplicitClass = Objects.requireNonNull(PsiTreeUtil.getPrevSiblingOfType(restoredClass, PsiMember.class));
      int offset = memberInImplicitClass.getTextOffset();
      assertTrue(offset != -1, "Failed to find member after moving it out of a class");
      return new MovedMember(classPtr, members.size(), offset);
    });
    if (moved == null) return;

    moveMemberToClass(moved.offset());
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiClass psiClass = moved.containingClass().getElement();
      if (psiClass != null) {
        assertThat(findMembers(psiClass)).hasSize(moved.memberCount());
      }
    });
  }

  private void moveMemberToClass(int offset) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    EdtTestUtil.runInEdtAndWait(() -> myFixture.getEditor().getCaretModel().moveToOffset(offset));
    IntentionAction intention = myFixture.findSingleIntention("Move member into class");
    myFixture.launchAction(intention);
    NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
  }

  private boolean moveMemberFromClass(@NotNull Project project, @NotNull PsiClass psiClass, @NotNull PsiMember psiMember) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    int startOffset = psiClass.getTextRange().getStartOffset();
    String memberText = psiMember.getText() + "\n";
    Document document = myFixture.getDocument(psiMember.getContainingFile());
    SmartPsiElementPointer<PsiMember> memberPtr = SmartPointerManager.createPointer(psiMember);
    WriteCommandAction.runWriteCommandAction(project, () -> {
      document.insertString(startOffset, memberText);
    });
    PsiDocumentManager.getInstance(project).commitAllDocuments();
    PsiMember movedMember = memberPtr.getElement();
    if (movedMember == null) return false;
    WriteCommandAction.runWriteCommandAction(project, () -> movedMember.delete());
    return true;
  }

  private static boolean isCompilable(@NotNull Project project, @NotNull VirtualFile file) {
    if (!ProjectFileIndex.getInstance(project).isInSource(file)) return false;
    String path = file.getCanonicalPath();
    // for plugins testdata ProjectFileIndex#isInSource returns true
    return path != null && !path.contains("testData");
  }

  private static boolean hasTypeParameters(@NotNull PsiMember psiMember) {
    PsiTypeElement typeElement;
    if (psiMember instanceof PsiMethod) {
      typeElement = ((PsiMethod)psiMember).getReturnTypeElement();
    }
    else {
      typeElement = ((PsiField)psiMember).getTypeElement();
    }
    return typeElement != null &&
           StreamEx.ofTree((PsiElement)typeElement, e -> StreamEx.of(e.getChildren()))
             .anyMatch(e -> e instanceof PsiJavaToken && ((PsiJavaToken)e).getTokenType() == JavaTokenType.LT);
  }

  private static boolean isMultipleFieldsDeclaration(@NotNull PsiField psiField) {
    FieldElement fieldElement = ObjectUtils.tryCast(psiField.getNode(), FieldElement.class);
    if (fieldElement == null) return false;
    return fieldElement.findChildByRole(ChildRole.TYPE) == null || fieldElement.findChildByRole(ChildRole.CLOSING_SEMICOLON) == null;
  }

  private static @Nullable PsiClass findClass(@NotNull VirtualFile file, @NotNull PsiJavaFile psiJavaFile) {
    PsiClass[] psiClasses = psiJavaFile.getClasses();
    if (psiClasses.length != 1) return null;
    PsiClass psiClass = psiClasses[0];
    String className = file.getNameWithoutExtension();
    return className.equals(psiClass.getName()) ? psiClass : null;
  }

  @Unmodifiable
  private static @NotNull List<PsiMember> findMembers(@NotNull PsiClass psiClass) {
    Collection<? extends PsiMember> children = PsiTreeUtil.getChildrenOfAnyType(psiClass, PsiMethod.class, PsiField.class);
    return ContainerUtil.filter(children, c -> (c instanceof PsiField field && !isMultipleFieldsDeclaration(field) ||
                                                c instanceof PsiMethod method && !method.isConstructor()) &&
                                               // parser works only with simple type params, without nested type params and qualified names
                                               !hasTypeParameters(c)
    );
  }
}
