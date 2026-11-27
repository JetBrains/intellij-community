// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("PyRefactoringPresenterTestFixtures")

package com.jetbrains.python.fixtures

import com.google.common.base.Function
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.psi.PyClass
import com.jetbrains.python.psi.PyElement
import com.jetbrains.python.refactoring.classes.NameAndStatusTransformer
import com.jetbrains.python.refactoring.classes.PyPresenterTestMemberEntry
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo
import com.jetbrains.python.refactoring.classes.membersManager.vp.MembersBasedPresenter
import com.jetbrains.python.refactoring.classes.membersManager.vp.MembersBasedView
import com.jetbrains.python.refactoring.classes.membersManager.vp.MembersViewInitializationInfo
import org.easymock.Capture
import org.easymock.EasyMock
import org.easymock.MockType
import org.easymock.internal.LastControl
import org.easymock.internal.MocksControl
import org.hamcrest.Matcher
import org.hamcrest.MatcherAssert.assertThat
import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Creates a [PyRefactoringPresenterTestFixture] on the module of [moduleFixture], which comes from
 * [pyTestModuleFixture]. [viewClass] is the class of the view mock, and [refactoringName] names the test data directory
 * `refactoring/<refactoringName>/presenter/`. The test data is in [testDataPath].
 *
 * Declare it as an instance property, so that each test gets its own fixture.
 */
@JvmOverloads
@TestOnly
fun <C : MembersViewInitializationInfo, V : MembersBasedView<C>> pyRefactoringPresenterFixture(
  moduleFixture: TestFixture<Module>,
  viewClass: Class<V>,
  refactoringName: String,
  testDataPath: String = PythonTestUtil.getTestDataPath(),
): TestFixture<PyRefactoringPresenterTestFixture<C, V>> =
  pyTestFixture("pyRefactoringPresenterFixture", moduleFixture, testDataPath) { fixture, testMethodName ->
    PyRefactoringPresenterTestFixture(fixture, testMethodName, viewClass, refactoringName)
  }

/**
 * The presenter test helpers on a [PyTestFixture]: the setup copies
 * `refactoring/<refactoring name>/presenter/` to the project, configures `file.py`, and creates the [view] mock that
 * captures its configuration in [viewConfigCapture]. Create it with [pyRefactoringPresenterFixture].
 *
 * @param C the configuration class of the presenter view
 * @param V the class of the presenter view
 */
@TestOnly
class PyRefactoringPresenterTestFixture<C : MembersViewInitializationInfo, V : MembersBasedView<C>> internal constructor(
  fixture: CodeInsightTestFixture,
  testMethodName: String,
  private val viewClass: Class<V>,
  private val refactoringName: String,
) : PyTestFixture(fixture, testMethodName) {
  /** The control of the mocks. */
  lateinit var mocksControl: MocksControl
    private set

  /** The view mock. */
  lateinit var view: V
    private set

  /** The configuration that the presenter gave to the view. */
  lateinit var viewConfigCapture: Capture<C>
    private set

  override fun setUp() {
    fixture.copyDirectoryToProject("refactoring/$refactoringName/presenter/", "")
    fixture.configureFromTempProjectFile("file.py")
    mocksControl = MocksControl(MockType.NICE)
    view = mocksControl.createMock(viewClass)
    configureMockCapture()
  }

  /** Makes the view capture its configuration. */
  private fun configureMockCapture() {
    viewConfigCapture = Capture.newInstance()
    view.configure(EasyMock.capture(viewConfigCapture))
    EasyMock.expectLastCall<Any>().once()
    // EasyMock keeps the control of the last recorded call in a thread local. The setup runs on a pooled thread, so the
    // control, its mocks and their PSI results would outlive the project there.
    LastControl.reportLastControl(null)
  }

  /** The members that the presenter displays. */
  fun getMembers(): Collection<PyPresenterTestMemberEntry> {
    assertTrue(viewConfigCapture.hasCaptured(), "No members captured")
    val members = viewConfigCapture.value.memberInfos
    assertFalse(members.isEmpty(), "No members selected")
    val transformer = NameAndStatusTransformer(viewConfigCapture.value.memberInfoModel)
    // The names and the states read the PSI of the members.
    return ReadAction.computeBlocking<List<PyPresenterTestMemberEntry>, RuntimeException> { members.map { transformer.apply(it) } }
  }

  /** Launches [presenter], and returns the member infos that it gives to the view. */
  fun getMemberInfos(presenter: MembersBasedPresenter): Collection<PyMemberInfo<PyElement>> {
    mocksControl.replay()
    // The presenter is the model of a refactoring dialog: it runs on the EDT, as in the dialog.
    runInEdtAndWait { presenter.launch() }
    val result = viewConfigCapture.value.memberInfos
    mocksControl.reset()
    configureMockCapture()
    return result
  }

  companion object {
    /** Converts a class collection to a name collection. */
    @JvmField
    val CLASS_TO_NAME: Function<PyClass, String?> = Function { input -> input.name }

    /** Compares the names and the states of [members] with [matcher], see [PyPresenterTestMemberEntry]. */
    @JvmStatic
    fun compareMembers(members: Collection<PyPresenterTestMemberEntry>, matcher: Matcher<Iterable<@JvmWildcard PyPresenterTestMemberEntry>>) {
      assertThat("Wrong members or their states", members, matcher)
    }
  }
}
