// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring.classes.pullUp;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyClassRefactoringTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.refactoring.classes.membersManager.MembersManager;
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;

import static com.jetbrains.python.fixtures.PyClassRefactoringTestFixtures.pyClassRefactoringFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * @author Dennis.Ushakov
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyPullUpTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyClassRefactoringTestFixture> refactoring = pyClassRefactoringFixture(moduleFixture, "pullup");

  @Test
  public void testSimple() {
    doHelperTest("Boo", ".boo", "Foo");
  }

  @Test
  public void testSuperclass() {
    doHelperTest("Boo", "Foo", "Zope");
  }

  @Test
  public void testExistingsuperclass() {
    doHelperTest("Boo", "Foo", "Zope");
  }

  @Test
  public void testWithComments() {
    doHelperTest("Boo", ".boo", "Foo");
  }

  @Test
  public void testWithMultilineComments() {
    doHelperTest("Boo", ".boo", "Foo");
  }

  @Test
  public void testSeveralParents() {
    doHelperTest("Child", "Spam", "Parent_1");
  }

  @Test
  public void testMoveClassAttributesSimple() {
    doHelperTest("Child", "#CLASS_VAR", "Parent");
  }

  @Test
  public void testInstanceNotDeclaredInInit() {
    doHelperTest("Child", "#foo", "Parent");
  }

  @Test
  public void testMoveClassAttributesNoPass() {
    doHelperTest("Child2", "#CLASS_VAR", "Parent2");
  }

  @Test
  public void testMoveInstanceAttributesSimple() {
    doHelperTest("Child", "#instance_field", "Parent");
  }

  @Test
  public void testMoveInstanceAttributesNoInit() {
    doHelperTest("Child", "#instance_field", "Parent");
  }

  @Test
  public void testMoveInstanceAttributesLeaveEmptyInit() {
    doHelperTest("Child", "#foo", "Parent");
  }

  // Ensures than all fields are moved in correct order
  @Test
  public void testDependenciesOrder() {
    doHelperTestSeveralMembers("Child", "Parent", "#CLASS_FIELD", "#ANOTHER_CLASS_FIELD", "#FIELD", ".foo", "#SOME_VAR", "#b", "#d", "#A_FIELD");
  }

  @Test
  public void testMultiFile() {   // PY-2810
    doMultiFileTest();
  }

  @Test
  public void testDuplicateImport() {  // PY-2810
    doMultiFileTest();
  }

  @Test
  public void testProperties() {
    final String[] modules = {"Class", "SuperClass"};
    refactoring.get().configureMultiFile(modules);
    doPullUp("AnyClass", "SuperClass", ".new_property");
    refactoring.get().checkMultiFile(modules);
  }

  @Test
  public void testFieldMove() {
    final String[] modules = {"Class", "SuperClass"};
    refactoring.get().configureMultiFile(modules);
    doPullUp("AnyClass", "SuperClass", "#COPYRIGHT");
    doPullUp("AnyClass", "SuperClass", "#version");
    refactoring.get().checkMultiFile(modules);
  }

  // PY-16747
  @Test
  public void testAbstractMethodDocStringIndentationPreserved() {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      myFixture.configureByFile(refactoring.get().getMultiFileBaseName() + ".py");
      doPullUp("B", "A", true, ".m");
      myFixture.checkResultByFile(refactoring.get().getMultiFileBaseName() + ".after.py");
    });
  }

  // PY-16770
  @Test
  public void testAbstractMethodDocStringPrefixPreserved() {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> {
      myFixture.configureByFile(refactoring.get().getMultiFileBaseName() + ".py");
      doPullUp("B", "A", true, ".m");
      myFixture.checkResultByFile(refactoring.get().getMultiFileBaseName() + ".after.py");
    });
  }

  private void doMultiFileTest() {
    final String[] modules = {"Class", "SuperClass"};
    refactoring.get().configureMultiFile(modules);
    doPullUp("AnyClass", "SuperClass", ".this_should_be_in_super");
    refactoring.get().checkMultiFile(modules);
  }

  /**
   * Ensures that pulling abstract method up to class that already uses ABCMeta works correctly
   */
  @Test
  public void testAbstractMethodHasMeta() {
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> checkAbstract(".my_method"));
  }

  /**
   * Ensures that pulling abstract method up to class that has NO ABCMeta works correctly for py2 (__metaclass__ is added)
   */
  @Test
  public void testAbstractMethodPy2AddMeta() {
    refactoring.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> checkAbstract(".my_method", ".my_method_2"));
  }

  /**
   * Ensures that pulling abstract method up to class that has NO ABCMeta works correctly for py3k (metaclass is added)
   */
  @Test
  public void testAbstractMethodPy3AddMeta() {
    checkAbstract(".my_method", ".my_class_method");
  }

  /**
   * Ensures that pulling async method up as abstract preserves the async keyword
   */
  @Test
  public void testAbstractAsyncMethod() {
    checkAbstract(".async_method");
  }

  /**
   * Moves methods fromn Child to Parent and make them abstract
   * @param methodNames methods to check
   */
  private void checkAbstract(final String @NotNull ... methodNames) {
    final String[] modules = {"Class", "SuperClass"};
    refactoring.get().configureMultiFile(modules);
    doPullUp("Child", "Parent", true, methodNames);
    refactoring.get().checkMultiFile(modules);
  }

  private void doHelperTest(final String className, final String memberName, final String superClassName) {
    doHelperTestSeveralMembers(className, superClassName, memberName);
  }

  private void doHelperTestSeveralMembers(@NotNull final String className, @NotNull final String superClassName, final String @NotNull ... memberNames) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    myFixture.configureByFile(refactoring.get().getMultiFileBaseName() + ".py");
    doPullUp(className, superClassName, false, memberNames);
    myFixture.checkResultByFile(refactoring.get().getMultiFileBaseName() + ".after.py");
  }

  private void doPullUp(final String className, final String superClassName, final String memberName) {
    doPullUp(className, superClassName, false, memberName);
  }
  private void doPullUp(final String className, final String superClassName, final boolean toAbstract, final String... memberNames ) {
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyClass clazz = refactoring.get().findClass(className);
      final PyClass superClass = refactoring.get().findClass(superClassName);
      final Collection<PyMemberInfo<PyElement>> membersToMove = new ArrayList<>(memberNames.length);
      for (final String memberName : memberNames) {
        final PyElement member = refactoring.get().findMember(className, memberName);
        final PyMemberInfo<PyElement> memberInfo = MembersManager.findMember(clazz, member);
        memberInfo.setToAbstract(toAbstract);
        membersToMove.add(memberInfo);
      }
      refactoring.get().moveViaProcessor(clazz.getProject(), new PyPullUpProcessor(clazz, superClass, membersToMove));
    });
  }
}
