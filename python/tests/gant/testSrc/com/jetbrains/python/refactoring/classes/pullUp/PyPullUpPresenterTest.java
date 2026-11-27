// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.refactoring.classes.pullUp;

import com.google.common.collect.Collections2;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.MultiMap;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.refactoring.classes.NameTransformer;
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

import static com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixture.compareMembers;
import static com.jetbrains.python.fixtures.PyRefactoringPresenterTestFixtures.pyRefactoringPresenterFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Test presenter for pull-up refactoring
 *
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyPullUpPresenterTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyRefactoringPresenterTestFixture<PyPullUpViewInitializationInfo, PyPullUpView>> presenter =
    pyRefactoringPresenterFixture(moduleFixture, PyPullUpView.class, "pullup");

  /**
   * Checks that parents are returned in MRO order and no parents outside of source root are included
   */
  @Test
  public void testParentsOrder() {
    final PyPullUpPresenter sut = configureByClass("Child");
    configureParent();
    presenter.get().getMocksControl().replay();

    EdtTestUtil.runInEdtAndWait(sut::launch);
    assertTrue(presenter.get().getViewConfigCapture().hasCaptured(), "Presenter did not show parents");
    final Collection<PyClass> parents = presenter.get().getViewConfigCapture().getValue().getParents();
    // The names of the classes read the PSI.
    ReadAction.run(() -> assertThat("Wrong list of parents or parents are listed in wrong order",
                                    Collections2.transform(parents, PyRefactoringPresenterTestFixture.CLASS_TO_NAME),
                                    Matchers.contains("SubParent1", "SubParent2", "MainParent")));
  }

  /**
   * Checks that refactoring does not work for classes with out of allowed parents
   */
  @Test
  public void testNoParents() {
    ensureNoMembers("NoParentsAllowed");
  }

  /**
   * Ensures that presenter displays conflicts if destination class already has that members
   */
  @Test
  public void testConflicts() {
    final PyPullUpPresenterImpl sut = configureByClass("ChildWithConflicts");
    configureParent();
    final Collection<PyMemberInfo<PyElement>> infos = presenter.get().getMemberInfos(sut);

    final Capture<MultiMap<PyClass, PyMemberInfo<?>>> conflictCapture = Capture.newInstance();
    EasyMock.expect(presenter.get().getView().showConflictsDialog(EasyMock.capture(conflictCapture), EasyMock.anyObject())).andReturn(false).anyTimes();
    EasyMock.expect(presenter.get().getView().getSelectedMemberInfos()).andReturn(infos).anyTimes();
    final PyClass parent = presenter.get().getClassByName("ParentWithConflicts");
    EasyMock.expect(presenter.get().getView().getSelectedParent()).andReturn(parent).anyTimes();
    presenter.get().getMocksControl().replay();
    EdtTestUtil.runInEdtAndWait(sut::okClicked);

    final MultiMap<PyClass, PyMemberInfo<?>> conflictMap = conflictCapture.getValue();
    assertTrue(conflictMap.containsKey(parent), "No conflicts found, while it should");
    final Collection<String> conflictedMemberNames = Collections2.transform(conflictMap.get(parent), NameTransformer.INSTANCE);
    assertThat("Failed to find right conflicts", conflictedMemberNames, Matchers.containsInAnyOrder(
      "extends Bar",
      "CLASS_FIELD",
      "self.instance_field",
      "my_func(self)",
      "__init__(self)"
    ));
  }

  /**
   * Checks that refactoring does not work for classes with out of members
   */
  @Test
  public void testNoMembers() {
    ensureNoMembers("NoMembers");
  }

  /**
   * Checks that refactoring does not work when C3 MRO can't be calculated
   */
  @Test
  public void testBadMro() {
    ensureNoMembers("BadMro");
  }

  /**
   * Checks that parent can't be moved to itself
   */
  @Test
  public void testNoMoveParentToItSelf() {
    final Collection<PyPresenterTestMemberEntry> memberNamesAndStatus = launchAndGetMembers("Foo", "Bar");

    compareMembers(memberNamesAndStatus, Matchers.containsInAnyOrder(new PyPresenterTestMemberEntry("__init__(self)", true, false, false),
                                                                     new PyPresenterTestMemberEntry("self.foo", true, false, false),
                                                                     new PyPresenterTestMemberEntry("extends Bar", false, false, false)));
  }

  /**
   * Checks that some members are not allowed (and may nto be abstract), while others are for Py2
   */
  @Test
  public void testMembersPy2() {
    presenter.get().runWithLanguageLevel(LanguageLevel.PYTHON27, () -> ensureCorrectMembersForHugeChild(false));
  }

  /**
   * Checks that some members are not allowed (and may nto be abstract), while others are for Py3
   */
  @Test
  public void testMembersPy3() {
    ensureCorrectMembersForHugeChild(true);
  }

  /**
   * Checks members for class HugeChild
   *
   * @param py3K if python 3
   */
  private void ensureCorrectMembersForHugeChild(final boolean py3K) {
    final Collection<PyPresenterTestMemberEntry> memberNamesAndStatus = launchAndGetMembers("HugeChild", "SubParent1");

    //Pair will return correct type
    final Matcher<Iterable<? extends PyPresenterTestMemberEntry>> matcher = Matchers
      .containsInAnyOrder(new PyPresenterTestMemberEntry("extends date", true, false, false),
                          new PyPresenterTestMemberEntry("CLASS_FIELD", true, true, false),
                          new PyPresenterTestMemberEntry("__init__(self)", true, false, false),
                          new PyPresenterTestMemberEntry("extends SubParent1", false, false, false),
                          new PyPresenterTestMemberEntry("foo(self)", true, false, true),
                          new PyPresenterTestMemberEntry("bar(self)", true, false, true),
                          new PyPresenterTestMemberEntry("static_1(cls)", true, true, py3K),
                          new PyPresenterTestMemberEntry("static_2()", true, true, py3K),
                          new PyPresenterTestMemberEntry("self.instance_field_1", true, false, false),
                          new PyPresenterTestMemberEntry("self.instance_field_2", true, false, false),
                          new PyPresenterTestMemberEntry("bad_method()", true, false, true),
                          new PyPresenterTestMemberEntry("name", true, false, false),
                          new PyPresenterTestMemberEntry("some_property", true, false, false));
    compareMembers(memberNamesAndStatus, matcher);
  }


  /**
   * Launches presenter and returns members it displayed to user
   *
   * @param classUnderRefactoring class to refactor
   * @param destinationClass      where to move it
   * @return members displayed to user
   */
  @NotNull
  private Collection<PyPresenterTestMemberEntry> launchAndGetMembers(@NotNull final String classUnderRefactoring,
                                                                     @NotNull final String destinationClass) {
    final PyPullUpPresenterImpl sut = configureByClass(classUnderRefactoring);

    EasyMock.expect(presenter.get().getView().getSelectedParent()).andReturn(presenter.get().getClassByName(destinationClass)).anyTimes();

    presenter.get().getMocksControl().replay();
    EdtTestUtil.runInEdtAndWait(sut::launch);

    return presenter.get().getMembers();
  }

  /**
   * Checks that refactoring does not work for classes with out of members
   */
  private void ensureNoMembers(@NotNull final String className) {
    try {
      final PyPullUpPresenter sut = configureByClass(className);

      presenter.get().getMocksControl().replay();
      EdtTestUtil.runInEdtAndWait(sut::launch);
    }
    catch (final IllegalArgumentException ignored) {
      return;
    }
    fail("Presenter should throw exception, but it returned list of parents instead: " + presenter.get().getViewConfigCapture().getValue().getParents());
  }

  /**
   * Creates presenter (sut) by class
   *
   * @param name name of class
   * @return presenter
   */
  private PyPullUpPresenterImpl configureByClass(@NotNull final String name) {
    final PyClass childClass = presenter.get().getClassByName(name);
    // The member infos and the presenter read the PSI of the class.
    return ReadAction.computeBlocking(() -> {
      final PyMemberInfoStorage storage = new PyMemberInfoStorage(childClass);
      return new PyPullUpPresenterImpl(presenter.get().getView(), storage, childClass);
    });
  }

  /**
   * Makes view to return class "Parent" as selected parent
   */
  private void configureParent() {
    EasyMock.expect(presenter.get().getView().getSelectedParent()).andReturn(presenter.get().getClassByName("Parent")).anyTimes();
  }
}
