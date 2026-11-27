// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyElementGenerator;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.PyPathEvaluator;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Layers.Functional
public class PyPathEvaluatorTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testDirName() {
    assertEquals("/foo/bar", doEvaluate("os.path.dirname(__file__)", "/foo/bar/baz.py"));
  }

  @Test
  public void testOsPathJoin() {
    assertEquals("/foo/bar/db.sqlite3", doEvaluate("os.path.join(__file__, 'db.sqlite3'", "/foo/bar"));
  }

  @Test
  public void testNormPath() {  // PY-10194
    assertEquals("/foo/bar/baz.py", doEvaluate("os.path.normpath(__file__)", "/foo/bar/baz.py"));
  }

  @Test
  public void testReplace() {
    assertEquals("/foo/Bar/Baz.py", doEvaluate("__file__.replace('b', 'B')", "/foo/bar/baz.py"));
  }

  @Test
  public void testConstants() {
    CodeInsightTestFixture myFixture = py.get().getFixture();
    myFixture.configureByText(PythonFileType.INSTANCE, "ROOT_PATH = '/foo'\nTEMPLATES_DIR = os.path.join(ROOT_PATH, 'templates')");
    PyFile file = (PyFile) myFixture.getFile();
    final PyTargetExpression expression = ReadAction.computeBlocking(() -> file.findTopLevelAttribute("TEMPLATES_DIR"));
    final PyExpression value = ReadAction.computeBlocking(() -> expression.findAssignedValue());
    final String result = ReadAction.computeBlocking(() -> ((String) new PyPathEvaluator("").evaluate(value)).replace('\\', '/'));
    assertEquals("/foo/templates", result);
  }

  @Test
  public void testList() {
    final PyElementGenerator generator = PyElementGenerator.getInstance(py.get().getFixture().getProject());
    final PyExpression expression = ReadAction.computeBlocking(() -> generator.createExpressionFromText(LanguageLevel.getLatest(), "['a' + 'b'] + ['c']"));
    List<?> result = ReadAction.computeBlocking(() -> (List<?>) new PyPathEvaluator("").evaluate(expression));
    assertEquals(List.of("ab", "c"), result);
  }

  @Test
  public void testParDir() {
    assertEquals("/foo/subfolder/../bar.py", doEvaluate("os.path.abspath(os.path.join(os.path.join('/foo/subfolder',  os.path.pardir, 'bar.py')))", "/foo/bar.py"));
  }

  // PY-13911
  @Test
  public void testPathlibRoot() {
    assertEquals("/foo/bar/baz.py", doEvaluate("Path(__file__)",  "/foo/bar/baz.py"));
  }

  // PY-13911
  @Test
  public void testPathlibParent() {
    assertEquals("/foo", doEvaluate("Path(__file__).resolve().parent.parent",  "/foo/bar/baz.py"));
  }

  // PY-13911
  @Test
  public void testPathlibAbsolutePath() {
    assertEquals("/foo/bar", doEvaluate("Path('/foo/bar')",  "/irrelevant"));
  }

  // PY-13911
  @Test
  public void testPathlibJoin() {
    assertEquals("/foo/bar/baz.py", doEvaluate("Path(__file__).resolve() / 'bar' / 'baz.py'",  "/foo"));
  }

  // PY-89877
  @Test
  public void testOsPathJoinAtRoot() {
    assertEquals("/foo", doEvaluate("os.path.join('/', 'foo')", "/irrelevant"));
  }

  // PY-89877
  @Test
  public void testPathlibSlashAtRoot() {
    assertEquals("/foo", doEvaluate("Path('/') / 'foo'", "/irrelevant"));
  }

  private String doEvaluate(final @NotNull String text, final @NotNull String file) {
    final PyElementGenerator generator = PyElementGenerator.getInstance(py.get().getFixture().getProject());
    final PyExpression expression = ReadAction.computeBlocking(() -> generator.createExpressionFromText(LanguageLevel.getLatest(), text));
    return ReadAction.computeBlocking(() -> ((String) new PyPathEvaluator(file).evaluate(expression)).replace('\\', '/'));
  }
}
