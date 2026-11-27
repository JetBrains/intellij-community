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
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyMarkedTestFixture;
import com.jetbrains.python.psi.PyElsePart;
import com.jetbrains.python.psi.PyExceptPart;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFinallyPart;
import com.jetbrains.python.psi.PyForPart;
import com.jetbrains.python.psi.PyForStatement;
import com.jetbrains.python.psi.PyIfPart;
import com.jetbrains.python.psi.PyIfStatement;
import com.jetbrains.python.psi.PyStatementList;
import com.jetbrains.python.psi.PyTryExceptStatement;
import com.jetbrains.python.psi.PyTryPart;
import com.jetbrains.python.psi.PyWhilePart;
import com.jetbrains.python.psi.PyWhileStatement;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static com.jetbrains.python.fixtures.PyParameterInfoTestFixtures.pyMarkedFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests statement parts.
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData/psi/parts")
@Subsystems.CodeInsight
@Layers.Functional
public class PyStatementPartsTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyMarkedTestFixture> marked = pyMarkedFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/psi/parts/");

  @Test
  public void testIf() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(2, marks.size());
      PsiElement elt = marks.get("<the_if>").getParent().getParent(); // if_keyword -> if_part -> if_stmt
      assertTrue(elt instanceof PyIfStatement);
      PyIfStatement if_stmt = (PyIfStatement)elt;
      PyIfPart if_part = if_stmt.getIfPart();
      assertFalse(if_part.isElif());
      PyExpression if_cond = if_part.getCondition();
      assertEquals(marks.get("<the_cond>").getParent(), if_cond);
    });
  }

  @Test
  public void testIfElse() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(4, marks.size());
      PsiElement elt = marks.get("<the_if>").getParent().getParent(); // if_keyword -> if_part -> if_stmt
      assertTrue(elt instanceof PyIfStatement);
      PyIfStatement if_stmt = (PyIfStatement)elt;

      PyIfPart if_part = if_stmt.getIfPart();
      assertFalse(if_part.isElif());
      PyExpression if_cond = if_part.getCondition();
      assertEquals(marks.get("<the_cond>").getParent(), if_cond);

      PyStatementList stmt_list = if_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<then_stmt>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list

      PyElsePart else_part = if_stmt.getElsePart();
      assertNotNull(else_part);

      stmt_list = else_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<else_stmt>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list
    });

  }

  @Test
  public void testIfElifElse() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(6, marks.size());
      PsiElement elt = marks.get("<the_if>").getParent().getParent(); // if_keyword -> if_part -> if_stmt
      assertTrue(elt instanceof PyIfStatement);
      PyIfStatement if_stmt = (PyIfStatement)elt;

      PyIfPart if_part = if_stmt.getIfPart();
      assertFalse(if_part.isElif());
      PyExpression if_cond = if_part.getCondition();
      assertEquals(marks.get("<the_cond>").getParent(), if_cond);

      PyStatementList stmt_list = if_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<then_stmt>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list

      PyElsePart else_part = if_stmt.getElsePart();
      assertNotNull(else_part);

      stmt_list = else_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<else_stmt>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list

      PyIfPart elif_part = if_stmt.getElifParts()[0];
      assertTrue(elif_part.isElif());
      if_cond = elif_part.getCondition();
      assertEquals(marks.get("<elif_cond>").getParent(), if_cond);

      stmt_list = elif_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<elif_stmt>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list
    });

  }

  @Test
  public void testWhile() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(3, marks.size());

      PsiElement elt = marks.get("<stmt>").getParent().getParent(); // keyword -> part -> stmt
      assertTrue(elt instanceof PyWhileStatement);
      PyWhileStatement while_stmt = (PyWhileStatement)elt;

      PyWhilePart while_part = while_stmt.getWhilePart();

      PyExpression cond = while_part.getCondition();
      assertEquals(marks.get("<cond>").getParent(), cond);

      elt = marks.get("<else>").getParent(); // keyword -> part
      assertTrue(elt instanceof PyElsePart);
      assertEquals(while_stmt.getElsePart(), elt);
    });
  }

  @Test
  public void testFor() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(4, marks.size());

      PsiElement elt = marks.get("<stmt>").getParent().getParent(); // keyword -> part -> stmt
      assertTrue(elt instanceof PyForStatement);
      PyForStatement stmt = (PyForStatement)elt;

      PyForPart for_part = stmt.getForPart();

      PyExpression target = for_part.getTarget();
      assertEquals(marks.get("<target>").getParent(), target); // ident -> expr

      PyExpression source = for_part.getSource();
      assertEquals(marks.get("<source>").getParent(), source); // ident -> expr

      elt = marks.get("<else>").getParent(); // keyword -> part
      assertTrue(elt instanceof PyElsePart);
      assertEquals(stmt.getElsePart(), elt);
    });
  }

  @Test
  public void testTry() {
    Map<String, PsiElement> marks = marked.get().loadTest();
    ReadAction.runBlocking(() -> {
      assertEquals(9, marks.size());

      PsiElement elt = marks.get("<stmt>").getParent().getParent(); // keyword -> part -> stmt
      assertTrue(elt instanceof PyTryExceptStatement);
      PyTryExceptStatement stmt = (PyTryExceptStatement)elt;

      PyTryPart try_part = stmt.getTryPart();
      PyStatementList stmt_list = try_part.getStatementList();
      assertNotNull(stmt_list);
      assertEquals(marks.get("<body>").getParent().getParent(), stmt_list); // keyword -> stmt -> stmt_list

      PyExceptPart exc_part0 = stmt.getExceptParts()[0];
      assertEquals("ArithmeticError", exc_part0.getExceptClass().getText());
      assertNull(exc_part0.getTarget());
      assertEquals(marks.get("<ex0>").getParent(), exc_part0);

      PyExceptPart exc_part1 = stmt.getExceptParts()[1];
      assertEquals("ArithmeticError, ImportError", exc_part1.getExceptClass().getText());
      assertNull(exc_part1.getTarget());
      assertEquals(marks.get("<ex1>").getParent(), exc_part1);

      PyExceptPart exc_part2 = stmt.getExceptParts()[2];
      assertEquals("ArithmeticError", exc_part2.getExceptClass().getText());
      assertNotNull(exc_part2.getTarget());
      assertEquals("e2", exc_part2.getTarget().getText());
      assertEquals(marks.get("<ex2>").getParent(), exc_part2);

      PyExceptPart exc_part3 = stmt.getExceptParts()[3];
      assertEquals("(ArithmeticError, ImportError)", exc_part3.getExceptClass().getText());
      assertNotNull(exc_part3.getTarget());
      assertEquals("e3", exc_part3.getTarget().getText());
      assertEquals(marks.get("<ex3>").getParent(), exc_part3);

      PyExceptPart exc_part4 = stmt.getExceptParts()[4];
      assertNull(exc_part4.getExceptClass());
      assertNull(exc_part4.getTarget());
      assertEquals(marks.get("<ex4>").getParent(), exc_part4);
      assertNull(exc_part4.getExceptClass());

      elt = marks.get("<else>").getParent(); // keyword -> part
      assertTrue(elt instanceof PyElsePart);
      assertEquals(stmt.getElsePart(), elt);

      elt = marks.get("<finally>").getParent(); // keyword -> part
      assertTrue(elt instanceof PyFinallyPart);
      assertEquals(stmt.getFinallyPart(), elt);
    });
  }
}
