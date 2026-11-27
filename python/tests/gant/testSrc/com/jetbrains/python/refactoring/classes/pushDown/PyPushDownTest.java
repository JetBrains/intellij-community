/*
 * Copyright 2000-2013 JetBrains s.r.o.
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
package com.jetbrains.python.refactoring.classes.pushDown;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyClassRefactoringTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyElement;
import com.jetbrains.python.refactoring.classes.membersManager.MembersManager;
import com.jetbrains.python.refactoring.classes.membersManager.PyMemberInfo;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyClassRefactoringTestFixtures.pyClassRefactoringFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dennis.Ushakov
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyPushDownTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyClassRefactoringTestFixture> refactoring = pyClassRefactoringFixture(moduleFixture, "pushdown");


  // Tests that pushing down methods moves imports as well (PY-10963)
  @Test
  public void testMultiFileImports() {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    final String[] modules = {"child_module", "parent_module"};
    refactoring.get().configureMultiFile(ArrayUtil.mergeArrays(modules, "shared_module"));
    EdtTestUtil.runInEdtAndWait(() -> {
      final PyClass parentClass = refactoring.get().findClass("Parent");
      final PyMemberInfo<PyElement> methodToMove = MembersManager.findMember(parentClass, refactoring.get().findMember("Parent", ".should_be_pushed"));

      refactoring.get().moveViaProcessor(myFixture.getProject(), new PyPushDownProcessor(myFixture.getProject(), Collections.singletonList(methodToMove), parentClass));
    });
    refactoring.get().checkMultiFile(modules);
  }

  @Test
  public void testSimple() {
    doProcessorTest("Foo", null, ".foo");
  }

  @Test
  public void testSuperclass() {
    doProcessorTest("Zope", null, "Foo");
  }

  @Test
  public void testFull() {
    doProcessorTest("Parent", null, "#CLASS_VAR_1", "#inst_var", ".method_1", "Dummny");
  }

  @Test
  public void testMultiple() {
    doProcessorTest("Foo", null, ".foo");
  }

  @Test
  public void testPy346() {
    doProcessorTest("A", null, ".meth_a1", ".meth_a2");
  }

  @Test
  public void testExistingmethod() {
    doProcessorTest("Foo",
                    "method <b><code>foo</code></b> is already overridden in class <b><code>Boo</code></b>. Method will not be pushed down to that class.",
                    ".foo");
  }

  private void doProcessorTest(final String className, final String expectedError, final String... memberNames) {
    CodeInsightTestFixture myFixture = refactoring.get().getFixture();
    try {
      String baseName = "/refactoring/pushdown/" + refactoring.get().getTestName(true);
      myFixture.configureByFile(baseName + ".before.py");
      EdtTestUtil.runInEdtAndWait(() -> {
        final PyClass clazz = refactoring.get().findClass(className);
        final List<PyMemberInfo<PyElement>> members = new ArrayList<>();
        for (String memberName : memberNames) {
          final PyElement member = refactoring.get().findMember(className, memberName);
          members.add(MembersManager.findMember(clazz, member));
        }

        final PyPushDownProcessor processor = new PyPushDownProcessor(myFixture.getProject(), members, clazz);
        refactoring.get().moveViaProcessor(myFixture.getProject(), processor);
        myFixture.checkResultByFile(baseName + ".after.py");
      });
    }
    catch (Exception e) {
      if (expectedError == null) throw e;
      assertTrue(e.getMessage().contains(expectedError), e.getMessage());
    }
  }
}
