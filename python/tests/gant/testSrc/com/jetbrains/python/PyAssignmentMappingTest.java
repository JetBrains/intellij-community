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
package com.jetbrains.python;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Pair;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.psi.PyAssignmentStatement;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PySubscriptionExpression;
import com.jetbrains.python.psi.PyTargetExpression;
import com.jetbrains.python.psi.impl.PyPsiUtils;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests assignment mapping.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/psi/assignment")
@Subsystems.CodeInsight
@Layers.Functional
public class PyAssignmentMappingTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMarkedTestFixture> marked =
    pyMarkedFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/psi/assignment/");

  @Test
  public void testSimple() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(2, marks.size());
      PsiElement src = marks.get("<src>").getParent(); // const -> expr;
      PsiElement dst = marks.get("<dst>").getParent(); // ident -> target expr
      assertTrue(dst instanceof PyTargetExpression);
      PyAssignmentStatement stmt = (PyAssignmentStatement)dst.getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();
      assertEquals(1, mapping.size());
      Pair<PyExpression, PyExpression> pair = mapping.get(0);
      assertEquals(dst, pair.getFirst());
      assertEquals(src, pair.getSecond());
    });
  }

  @Test
  public void testSubscribedSource() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(2, marks.size());
      PsiElement src = marks.get("<src>").getParent().getParent(); // const -> ref foo -> subscr expr;
      PsiElement dst = marks.get("<dst>").getParent(); // ident -> target expr
      assertTrue(dst instanceof PyTargetExpression);
      PyAssignmentStatement stmt = (PyAssignmentStatement)dst.getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();
      assertEquals(1, mapping.size());
      Pair<PyExpression, PyExpression> pair = mapping.get(0);
      assertEquals(dst, pair.getFirst());
      assertEquals(src, pair.getSecond());
    });
  }

  @Test
  public void testSubscribedTarget() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(2, marks.size());
      PsiElement src = marks.get("<src>").getParent(); // const -> expr;
      PsiElement dst = marks.get("<dst>").getParent().getParent(); // ident -> target expr
      assertTrue(dst instanceof PySubscriptionExpression);
      PyAssignmentStatement stmt = (PyAssignmentStatement)src.getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();
      assertEquals(1, mapping.size());
      Pair<PyExpression, PyExpression> pair = mapping.get(0);
      assertEquals(dst, pair.getFirst());
      assertEquals(src, pair.getSecond());
    });
  }

  @Test
  public void testMultiple() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      final int TARGET_NUM = 3;
      assertEquals(TARGET_NUM + 1, marks.size());
      PsiElement src = marks.get("<src>").getParent(); // const -> expr;
      PsiElement[] dsts = new PsiElement[TARGET_NUM];
      for (int i=0; i<TARGET_NUM; i+=1) {
        PsiElement dst = marks.get("<dst" + (i + 1) + ">").getParent(); // ident -> target expr
        assertTrue(dst instanceof PyTargetExpression);
        dsts[i] = dst;
      }
      PyAssignmentStatement stmt = (PyAssignmentStatement)src.getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();
      assertEquals(TARGET_NUM, mapping.size());
      for (int i=0; i<TARGET_NUM; i+=1) {
        Pair<PyExpression, PyExpression> pair = mapping.get(i);
        assertEquals(dsts[i], pair.getFirst());
        assertEquals(src, pair.getSecond());
      }
    });
  }

  @Test
  public void testTupleMapped() {
    List<Pair<PyExpression, PyExpression>> expectedMappings = loadMultiMappingTest(IntStream.of(1, 2));
    ReadAction.runBlocking(() -> {
      PyAssignmentStatement stmt =
        PsiTreeUtil.getParentOfType(expectedMappings.get(0).second, PyAssignmentStatement.class);
      assertThat(stmt.getTargetsToValuesMapping()).containsExactlyInAnyOrderElementsOf(expectedMappings);
    });
  }

  @Test
  public void testNestedTupleMapped() {
    List<Pair<PyExpression, PyExpression>> expectedMappings = loadMultiMappingTest(IntStream.rangeClosed(1, 3));
    ReadAction.runBlocking(() -> {
      PyAssignmentStatement stmt =
        PsiTreeUtil.getParentOfType(expectedMappings.get(0).second, PyAssignmentStatement.class);
      assertThat(stmt.getTargetsToValuesMapping()).containsExactlyInAnyOrderElementsOf(expectedMappings);
    });
  }

  @Test
  public void testParenthesizedTuple() { //PY-2648
    List<Pair<PyExpression, PyExpression>> expectedMappings = loadMultiMappingTest(IntStream.of(1, 2));
    ReadAction.runBlocking(() -> {
      PyAssignmentStatement stmt = PsiTreeUtil.getParentOfType(expectedMappings.get(0).second, PyAssignmentStatement.class);
      assertThat(stmt.getTargetsToValuesMapping()).containsExactlyInAnyOrderElementsOf(expectedMappings);
    });
  }

  @Test
  public void testTuplePack() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      final int SRC_NUM = 2;
      assertEquals(SRC_NUM + 1, marks.size());
      PsiElement[] srcs = new PsiElement[SRC_NUM];
      for (int i=0; i<SRC_NUM; i+=1) {
        PsiElement src = marks.get("<src" + (i + 1) + ">").getParent(); // ident -> target expr
        assertTrue(src instanceof PyExpression);
        srcs[i] = src;
      }
      PsiElement dst = marks.get("<dst>").getParent(); // ident -> target expr
      PyAssignmentStatement stmt = (PyAssignmentStatement)dst.getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();
      assertEquals(1, mapping.size());
      Pair<PyExpression, PyExpression> pair = mapping.get(0);
      assertEquals(dst, pair.getFirst());
      for (PsiElement src : srcs) {
        assertEquals(src.getParent(), pair.getSecond()); // numeric expr -> tuple
      }
    });
  }

  @Test
  public void testTupleUnpack() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      List<Pair<PyExpression, PyExpression>> expectedMapping = getMapping(marks, IntStream.rangeClosed(1, 2));

      PsiElement src = marks.get("<src>").getParent();
      PyAssignmentStatement stmt = (PyAssignmentStatement)src.getParent().getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();

      assertThat(ContainerUtil.map(mapping, pair -> Pair.create(pair.first, pair.second.getText())))
        .containsExactlyInAnyOrderElementsOf(ContainerUtil.map(expectedMapping, pair -> Pair.create(pair.first, pair.second.getText())));
    });
  }

  @Test
  public void testNestedTupleUnpack() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      List<Pair<PyExpression, PyExpression>> expectedMapping = getMapping(marks, IntStream.rangeClosed(1, 4));

      PsiElement src = marks.get("<src>").getParent();
      PyAssignmentStatement stmt = PsiTreeUtil.getParentOfType(src, PyAssignmentStatement.class);
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();

      assertThat(ContainerUtil.map(mapping, pair -> Pair.create(pair.first, pair.second.getText())))
        .containsExactlyInAnyOrderElementsOf(ContainerUtil.map(expectedMapping, pair -> Pair.create(pair.first, pair.second.getText())));
    });
  }

  // List literal on the left-hand side is unpacked like a tuple: [a, b] = 1, 2
  @Test
  public void testListLiteralUnpack() {
    List<Pair<PyExpression, PyExpression>> expectedMappings = loadMultiMappingTest(IntStream.of(1, 2));
    ReadAction.runBlocking(() -> {
      PyAssignmentStatement stmt =
        PsiTreeUtil.getParentOfType(expectedMappings.get(0).second, PyAssignmentStatement.class);
      assertThat(stmt.getTargetsToValuesMapping()).containsExactlyInAnyOrderElementsOf(expectedMappings);
    });
  }

  // A starred target absorbs the middle and is not mapped to a single value: a, *b, c = 1, 2, 3, 4
  @Test
  public void testStarredTargetMapped() {
    List<Pair<PyExpression, PyExpression>> expectedMappings = loadMultiMappingTest(IntStream.of(1, 2));
    ReadAction.runBlocking(() -> {
      PyAssignmentStatement stmt =
        PsiTreeUtil.getParentOfType(expectedMappings.get(0).second, PyAssignmentStatement.class);
      assertThat(stmt.getTargetsToValuesMapping()).containsExactlyInAnyOrderElementsOf(expectedMappings);
    });
  }

  // A starred target unpacked from a single RHS addresses trailing targets with negative indices:
  // a, *b, c = returnTuple() maps a -> (returnTuple())[0] and c -> (returnTuple())[-1]
  @Test
  public void testStarredTargetUnpack() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      List<Pair<PyExpression, PyExpression>> expectedMapping = getMapping(marks, IntStream.rangeClosed(1, 2));

      PsiElement src = marks.get("<src>").getParent();
      PyAssignmentStatement stmt = (PyAssignmentStatement)src.getParent().getParent();
      List<Pair<PyExpression, PyExpression>> mapping = stmt.getTargetsToValuesMapping();

      assertThat(ContainerUtil.map(mapping, pair -> Pair.create(pair.first, pair.second.getText())))
        .containsExactlyInAnyOrderElementsOf(ContainerUtil.map(expectedMapping, pair -> Pair.create(pair.first, pair.second.getText())));
    });
  }

  private List<Pair<PyExpression, PyExpression>> loadMultiMappingTest(IntStream indices) {
    Map<String, PsiElement> marks = marked.get().loadTest();
    return getMapping(marks, indices);
  }

  private static List<Pair<PyExpression, PyExpression>> getMapping(Map<String, PsiElement> marks, IntStream indices) {
    return indices.mapToObj(i -> Pair.create(getMarkedExpression(marks, "<dst%d>".formatted(i)),
                                             getMarkedExpression(marks, "<src%d>".formatted(i)))).toList();
  }

  private static PyExpression getMarkedExpression(Map<String, PsiElement> marks, String marker) {
    PsiElement element = marks.get(marker);
    return ReadAction.computeBlocking(() -> PyPsiUtils.flattenParens((PyExpression)element.getParent()));
  }
}
