// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring.classes.extractSuperclass;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.refactoring.classMembers.MemberInfoChange;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.refactoring.classes.PyMemberInfoStorage;
import com.jetbrains.python.refactoring.classes.PyPresenterTestMemberEntry;
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo;
import org.easymock.Capture;
import org.easymock.EasyMock;
import org.hamcrest.Matcher;
import org.hamcrest.Matchers;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixture.compareMembers;
import static com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixtures.pyRefactoringPresenterFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests presenter for "extract superclass" refactoring
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public final class PyExtractSuperclassPresenterTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyRefactoringPresenterTestFixture<PyExtractSuperclassInitializationInfo, PyExtractSuperclassView>> presenter =
    pyRefactoringPresenterFixture(moduleFixture, PyExtractSuperclassView.class, "extractsuperclass");

  /**
   * Tests that static methods could be moved, but "extends object" is not in list
   * Also checks that static method could NOT be made abstract in Py2K
   */
  @Test
  public void testStaticNoObjectPy2() {
    presenter.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> ensureStaticNoObject(false));
  }

  /**
   * Tests that static methods could be moved, but "extends object" is not in list
   * Also checks that static method COULD be made abstract in Py3K
   */
  @Test
  public void testStaticNoObjectPy3() {
    ensureStaticNoObject(true);
  }

  /**
   * Tests that static methods could be moved, but "extends object" is not in list.
   * Also checks that static method could be made abstract in Py3K, but not in Py2K
   *
   * @param py3k if py 3?
   */
  private void ensureStaticNoObject(final boolean py3k) {
    final Collection<PyPresenterTestMemberEntry> members = launchAndGetMembers("StaticOnly");

    final Matcher<Iterable<? extends PyPresenterTestMemberEntry>> matcher =
      Matchers.containsInAnyOrder(new PyPresenterTestMemberEntry("static_method()", true, true, py3k));
    compareMembers(members, matcher);
  }

  /**
   * Tests that if no members selected, presenter shows error
   */
  @Test
  public void testNoSelectedMembersLeadsToError() {
    EasyMock.expect(presenter.get().getView().getSelectedMemberInfos()).andReturn(Collections.emptyList()).anyTimes();

    final Capture<String> errorMessageCapture = configureViewToCaptureError();


    final PyExtractSuperclassPresenterImpl sut = configureByClass("Child");
    presenter.get().getMocksControl().replay();
    EdtTestUtil.runInEdtAndWait(sut::launch);

    EdtTestUtil.runInEdtAndWait(sut::okClicked);

    assertTrue(errorMessageCapture.hasCaptured(), "No error displayed empty list of selected members");
  }

  /**
   * Checks that presenter displays error if user enters invalid name for new class
   */
  @Test
  public void testInvalidSuperClassNameLeadsToError() {
    final String className = "Child";
    final PyClass aClass = presenter.get().getClassByName(className);
    final List<PyMemberInfo<PyElement>> classMemberInfos =
      ReadAction.computeBlocking(() -> new PyMemberInfoStorage(aClass).getClassMemberInfos(aClass));
    assert !classMemberInfos.isEmpty() : "No member infos for " + className;
    final PyMemberInfo<PyElement> pyMemberInfo = classMemberInfos.get(0);
    EasyMock.expect(presenter.get().getView().getSelectedMemberInfos()).andReturn(Collections.singletonList(pyMemberInfo)).anyTimes();
    EasyMock.expect(presenter.get().getView().getSuperClassName()).andReturn("INVALID CLASS NAME").anyTimes();
    final Capture<String> errorMessageCapture = configureViewToCaptureError();


    final PyExtractSuperclassPresenterImpl sut = configureByClass(className);
    presenter.get().getMocksControl().replay();
    EdtTestUtil.runInEdtAndWait(sut::launch);

    EdtTestUtil.runInEdtAndWait(sut::okClicked);

    assertTrue(errorMessageCapture.hasCaptured(), "No error displayed for invalid class name");
  }

  /**
   * Creates capture ready to capture error message and configures view to return it
   *
   */
  @NotNull
  private Capture<String> configureViewToCaptureError() {
    final Capture<String> errorMessageCapture = Capture.newInstance();
    presenter.get().getView().showError(EasyMock.capture(errorMessageCapture));
    return errorMessageCapture;
  }

  /**
   * Old classes could be refactored as well
   */
  @Test
  public void testOldClass() {
    final Collection<PyPresenterTestMemberEntry> members = launchAndGetMembers("OldClass");
    final Matcher<Iterable<? extends PyPresenterTestMemberEntry>> matcher = Matchers
      .containsInAnyOrder(new PyPresenterTestMemberEntry("foo(self)", true, false, true));
    compareMembers(members, matcher);
  }

  @Test
  public void testCantAbstractWhenDependentProperty() {
    var functionName = "__add__";
    launchAndGetMembers("ExtractMe");
    var function = getMemberEntryByName(functionName);
    assertTrue(function.mayBeAbstract(), "Property is not checked, method must be open to be abstract");
    selectMember("__radd__");
    function = getMemberEntryByName(functionName);
    assertFalse(function.mayBeAbstract(), "Property is checked, method can't be abstract");
  }

  /**
   * Checks that class fields could be moved while "extends object" is not in list
   */
  @Test
  public void testFieldsAndNoObject() {
    final Collection<PyPresenterTestMemberEntry> members = launchAndGetMembers("Child");

    final Matcher<Iterable<? extends PyPresenterTestMemberEntry>> matcher = Matchers
      .containsInAnyOrder(new PyPresenterTestMemberEntry("CLASS_VAR", true, true, false),
                          new PyPresenterTestMemberEntry("eggs(self)", true, false, true),
                          new PyPresenterTestMemberEntry("__init__(self)", true, false, false),
                          new PyPresenterTestMemberEntry("self.artur", true, false, false),
                          new PyPresenterTestMemberEntry("extends date", true, false, false));
    compareMembers(members, matcher);
  }

  /**
   * launches presenter and returns member it displayed to user
   *
   * @param className name of class to configure presenter by
   * @return displayed members
   */
  @NotNull
  private Collection<PyPresenterTestMemberEntry> launchAndGetMembers(@NotNull final String className) {
    final PyExtractSuperclassPresenterImpl sut = configureByClass(className);
    presenter.get().getMocksControl().replay();
    EdtTestUtil.runInEdtAndWait(sut::launch);
    return presenter.get().getMembers();
  }


  /**
   * Configures presenter by class
   *
   * @param name name of class
   * @return presenter
   */
  @NotNull
  private PyExtractSuperclassPresenterImpl configureByClass(@NotNull final String name) {
    final PyClass childClass = presenter.get().getClassByName(name);
    // The member infos and the presenter read the PSI of the class.
    return ReadAction.computeBlocking(() -> {
      final PyMemberInfoStorage storage = new PyMemberInfoStorage(childClass);
      return new PyExtractSuperclassPresenterImpl(presenter.get().getView(), childClass, storage);
    });
  }

  private void selectMember(@NotNull String name) {
    var info = presenter.get().getViewConfigCapture().getValue();
    var infos = info.getMemberInfos();
    for (var i : infos) {
      if (i.getDisplayName().startsWith(name)) {
        i.setChecked(true);
      }
    }
    info.getMemberInfoModel().memberInfoChanged(new MemberInfoChange<>(infos));
  }

  @NotNull
  private PyPresenterTestMemberEntry getMemberEntryByName(@NotNull String memberName) {
    return presenter.get().getMembers().stream().filter(o -> o.getName().startsWith(memberName)).findFirst().orElseThrow();
  }
}
