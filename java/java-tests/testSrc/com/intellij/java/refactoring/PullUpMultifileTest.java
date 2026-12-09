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

package com.intellij.java.refactoring;

import com.intellij.JavaTestUtil;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.psi.JavaDirectoryService;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiPackage;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.LightMultiFileFixture;
import com.intellij.refactoring.memberPullUp.PullUpConflictsUtil;
import com.intellij.refactoring.memberPullUp.PullUpProcessor;
import com.intellij.refactoring.util.DocCommentPolicy;
import com.intellij.refactoring.util.classMembers.MemberInfo;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.MultiMap;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.function.Supplier;

import static com.intellij.refactoring.LightMultiFileFixtureKt.lightMultiFileFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

//pull first method from class a.A to class b.B
@TestApplication
public class PullUpMultifileTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightMultiFileFixture> multiFile =
    lightMultiFileFixture(projectFixture, JavaTestUtil.getJavaTestDataPath() + "/refactoring/pullUp/");

  private void doTest(final String... conflicts) {
    LightJavaCodeInsightTestFixture myFixture = multiFile.get().getFixture();
    final MultiMap<PsiElement, String> conflictsMap = new MultiMap<>();
    multiFile.get().doTest(() -> {
      final PsiClass srcClass = myFixture.findClass("a.A");
      assertNotNull(srcClass, "Source class not found");

      final PsiClass targetClass = myFixture.findClass("b.B");
      assertNotNull(targetClass, "Target class not found");

      final PsiMethod[] methods = srcClass.getMethods();
      assertTrue(methods.length > 0, "No methods found");
      final MemberInfo[] membersToMove = new MemberInfo[1];
      final MemberInfo memberInfo = new MemberInfo(methods[0]);
      memberInfo.setChecked(true);
      membersToMove[0] = memberInfo;

      final PsiDirectory targetDirectory = targetClass.getContainingFile().getContainingDirectory();
      final PsiPackage targetPackage = targetDirectory != null ? JavaDirectoryService.getInstance().getPackage(targetDirectory) : null;
      conflictsMap.putAllValues(
        PullUpConflictsUtil.checkConflicts(membersToMove, srcClass, targetClass, targetPackage, targetDirectory,
                                           psiMethod -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(membersToMove), psiMethod)));

      pullUp(srcClass, targetClass, membersToMove);
    });

    if (conflicts.length != 0 && conflictsMap.isEmpty()) {
      fail("Conflict was not detected");
    }
    final HashSet<String> values = new HashSet<>(conflictsMap.values());
    final HashSet<String> expected = new HashSet<>(Arrays.asList(conflicts));

    assertEquals(expected.size(), values.size());
    for (String value : values) {
      if (!expected.contains(value)) {
        fail("Conflict: " + value + " is unexpectedly reported");
      }
    }
  }

  @Test
  public void testInaccessible() {
    doTest("Method <b><code>A.foo()</code></b> is package-private and will not be accessible from method <b><code>method2Move()</code></b>.",
           "Method <b><code>method2Move()</code></b> uses method <b><code>A.foo()</code></b>, which is not moved to the superclass");
  }

  @Test
  public void testAccessibleViaInheritanceInsideAnonymousClass() {
    doTest("Method <b><code>method2Move()</code></b> uses method <b><code>A.bar()</code></b>, which is not accessible from the superclass",
           "Method <b><code>A.bar()</code></b> is protected and will not be accessible from method <b><code>method2Move()</code></b>.");
  }

  @Test
  public void testReuseSuperMethod() {
    doTest();
  }

   @Test
   public void testReuseSuperSuperMethod() {
    doTest();
  }

  @Test
  public void testClassPackageConflict() {
    LightJavaCodeInsightTestFixture myFixture = multiFile.get().getFixture();
    multiFile.get().doTest(() -> {
      final PsiClass srcClass = myFixture.findClass("a.a");
      assertNotNull(srcClass, "Source class not found");

      final PsiClass targetClass = myFixture.findClass("a.B");
      assertNotNull(targetClass, "Target class not found");

      final PsiMethod[] methods = srcClass.getMethods();
      assertTrue(methods.length > 0, "No methods found");
      final MemberInfo[] membersToMove = new MemberInfo[1];
      final MemberInfo memberInfo = new MemberInfo(methods[0]);
      memberInfo.setChecked(true);
      membersToMove[0] = memberInfo;
      pullUp(srcClass, targetClass, membersToMove);
    });
  }

  // The target is in another file than the source. The tests below pin what the legacy write does for the cases that no other test covers.

  @Test
  public void testStaticMemberToInterfaceUsedInThirdFile() {
    doTestMembers(() -> multiFile.get().getFixture().findClass("a.A"), "b.B",
                  new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testFieldAssignedByConstructor() {
    doTestMembers(() -> multiFile.get().getFixture().findClass("a.A"), "b.B",
                  new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  // The constructor assignments of the moved fields.

  @Test
  public void testMoveTwoFieldsWithDependency() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f2", PsiField.class), new RefactoringTestUtil.MemberDescriptor("f1", PsiField.class));
  }

  @Test
  public void testKeepFieldThatUsesMovedFieldWithInlineInitializer() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("g", PsiField.class), new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testAddConstructorWithVisibilityOfPackageLocalTarget() {
    doTestMembers("a.A", "a.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testAddAssignmentToExistingTargetConstructor() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testMoveAssignmentIntoEachTargetConstructor() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testKeepAssignmentsThatDifferBetweenConstructors() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testKeepAssignmentsThatUseParametersOfTwoConstructors() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testMoveInitializerWithClassOfOtherPackage() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testMoveParameterOfClassOfOtherPackage() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testMoveInitializerThatCallsMovedMethod() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class), new RefactoringTestUtil.MemberDescriptor("make", PsiMethod.class));
  }

  @Test
  public void testKeepInitializerThatCallsMethodMadeAbstract() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class), new RefactoringTestUtil.MemberDescriptor("make", PsiMethod.class, true));
  }

  /**
   * The body of a method that moves as abstract stays in the source class, so its use of the field counts: the field becomes protected.
   * The conflict check does not know this, and it reports that {@code foo()} cannot reach {@code A.f}.
   */
  @Test
  public void testFieldUsedByMethodMadeAbstract() {
    doTestMembersIgnoringConflicts("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class), new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class, true));
  }

  @Test
  public void testMoveThisQualifiedAssignmentAndSkipThisCall() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testPutVarArgsParameterLast() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class), new RefactoringTestUtil.MemberDescriptor("g", PsiField.class));
  }

  @Test
  public void testMoveThreeFieldsInChain() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f3", PsiField.class), new RefactoringTestUtil.MemberDescriptor("f1", PsiField.class), new RefactoringTestUtil.MemberDescriptor("f2", PsiField.class));
  }

  @Test
  public void testMoveParameterUsedByTwoFields() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class), new RefactoringTestUtil.MemberDescriptor("g", PsiField.class));
  }

  @Test
  public void testMoveStaticFieldAssignedByConstructor() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testMoveStaticFieldAssignedByConstructorToInterface() {
    doTestMembersIgnoringConflicts("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testSuperInterfaceToTarget() {
    doTestMembers(() -> multiFile.get().getFixture().findClass("a.A"), "b.B",
                  new RefactoringTestUtil.MemberDescriptor("I", PsiClass.class));
  }

  @Test
  public void testGenericTarget() {
    doTestMembers(() -> multiFile.get().getFixture().findClass("a.A"), "b.B",
                  new RefactoringTestUtil.MemberDescriptor("f", PsiField.class));
  }

  @Test
  public void testNestedClassOfSource() {
    doTestMembers(() -> multiFile.get().getFixture().findClass("a.A"), "b.B",
                  new RefactoringTestUtil.MemberDescriptor("create", PsiMethod.class));
  }

  @Test
  public void testPackagePrivateMethodUsedInSource() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testReplaceDuplicatesInOtherFile() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testReplaceDuplicatesInOtherPackage() {
    doTestMembers("a.A", "b.B", new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class));
  }

  @Test
  public void testLocalSourceClass() {
    doTestMembers(() -> {
      PsiClass outerClass = multiFile.get().getFixture().findClass("a.A");
      assertNotNull(outerClass, "Outer class not found");
      return ContainerUtil.find(PsiTreeUtil.findChildrenOfType(outerClass, PsiClass.class), aClass -> "Local".equals(aClass.getName()));
    }, "b.B", new RefactoringTestUtil.MemberDescriptor("foo", PsiMethod.class));
  }

  private void doTestMembers(String sourceClassName, String targetClassName, RefactoringTestUtil.MemberDescriptor... membersToFind) {
    doTestMembers(() -> multiFile.get().getFixture().findClass(sourceClassName), targetClassName, membersToFind);
  }

  private void doTestMembersIgnoringConflicts(String sourceClassName,
                                              String targetClassName,
                                              RefactoringTestUtil.MemberDescriptor... membersToFind) {
    doTestMembers(() -> multiFile.get().getFixture().findClass(sourceClassName), targetClassName, true, membersToFind);
  }

  private void doTestMembers(Supplier<PsiClass> findSourceClass,
                             String targetClassName,
                             RefactoringTestUtil.MemberDescriptor... membersToFind) {
    doTestMembers(findSourceClass, targetClassName, false, membersToFind);
  }

  /** @param ignoreConflicts the user goes on in the dialog of the conflicts */
  private void doTestMembers(Supplier<PsiClass> findSourceClass,
                             String targetClassName,
                             boolean ignoreConflicts,
                             RefactoringTestUtil.MemberDescriptor... membersToFind) {
    LightJavaCodeInsightTestFixture myFixture = multiFile.get().getFixture();
    multiFile.get().doTest(() -> {
      PsiClass sourceClass = findSourceClass.get();
      assertNotNull(sourceClass, "Source class not found");
      PsiClass targetClass = myFixture.findClass(targetClassName);
      assertNotNull(targetClass, "Target class not found");

      MemberInfo[] membersToMove = RefactoringTestUtil.findMembers(sourceClass, membersToFind);
      PsiDirectory targetDirectory = targetClass.getContainingFile().getContainingDirectory();
      PsiPackage targetPackage = targetDirectory != null ? JavaDirectoryService.getInstance().getPackage(targetDirectory) : null;
      MultiMap<PsiElement, String> conflicts =
        PullUpConflictsUtil.checkConflicts(membersToMove, sourceClass, targetClass, targetPackage, targetDirectory,
                                           psiMethod -> PullUpProcessor.checkedInterfacesContain(Arrays.asList(membersToMove), psiMethod));
      if (!ignoreConflicts && !conflicts.isEmpty()) {
        fail("Unexpected conflicts: " + conflicts.values());
      }
      pullUp(sourceClass, targetClass, membersToMove);
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    });
  }

  /** Pulls the members up. A twin on another engine overrides it. */
  protected void pullUp(PsiClass srcClass, PsiClass targetClass, MemberInfo[] membersToMove) {
    new PullUpProcessor(srcClass, targetClass, membersToMove, new DocCommentPolicy(DocCommentPolicy.ASIS)).run();
  }
}
