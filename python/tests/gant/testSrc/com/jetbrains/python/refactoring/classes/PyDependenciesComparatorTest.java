package com.jetbrains.python.refactoring.classes;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.psi.PyStatement;
import org.hamcrest.MatcherAssert;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;

/**
 * @author Ilya.Kazakevich
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Refactoring
@Layers.Functional
public class PyDependenciesComparatorTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void test() {
    py.get().getFixture().configureByFile("/refactoring/dependenciesTest.py");
    final PyClass clazz = py.get().getClassByName("Foo");

    @SuppressWarnings("ConstantConditions") // Can't be null (class has docstring)
    PsiElement docStringExpression = ReadAction.computeBlocking(() -> clazz.getDocStringExpression().getParent());
    PyFunction method = ReadAction.computeBlocking(() -> clazz.getMethods()[0]);
    PsiElement classField = ReadAction.computeBlocking(() -> clazz.getClassAttributes().get(0).getParent());

    final List<PyStatement> elementList = ReadAction.computeBlocking(() -> new ArrayList<>(Arrays.asList(clazz.getStatementList().getStatements())));
    ReadAction.runBlocking(() -> Collections.sort(elementList, PyDependenciesComparator.INSTANCE));

    MatcherAssert.assertThat("Members returned in wrong order", elementList, Matchers.contains(
      docStringExpression, classField, method
    ));

  }
}
