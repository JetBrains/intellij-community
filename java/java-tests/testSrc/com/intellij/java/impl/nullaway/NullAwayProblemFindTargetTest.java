// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.impl.nullaway;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static com.intellij.java.impl.nullaway.NullAwayProblem.Kind.ASSIGNING_NULLABLE_TO_NONNULL_FIELD;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;


@TestApplication
public class NullAwayProblemFindTargetTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture();

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, PathManager.getHomePath());

  @Test
  public void testFindFieldTarget() {
    Path filePath = configureFile(
      """
        public class MyClass {
          private String targetField;
        }
        """);

    var nullAwayProblem = new NullAwayProblem(filePath, 1, ASSIGNING_NULLABLE_TO_NONNULL_FIELD);
    assertFieldTargetFound(nullAwayProblem, "targetField");
  }

  @Test
  public void testFindMethodTarget() {
    Path filePath = configureFile(
      """
        public class MyClass {
          public String someMethod(String s) {
            return s;
          }
        }
        """);

    var nullAwayProblem = new NullAwayProblem(filePath, 2, ASSIGNING_NULLABLE_TO_NONNULL_FIELD);
    assertMethodTargetFound(nullAwayProblem, "someMethod");
  }

  @Test
  public void testFindClassTargetForStaticInitializer() {
    Path filePath = configureFile(
      """
        public class MyClass {
          String nullable = null;
          @NonNull nonNull;
          static {
            nonNull = nullable;
          }
        }
        """);

    var nullAwayProblem = new NullAwayProblem(filePath, 4, ASSIGNING_NULLABLE_TO_NONNULL_FIELD);
    assertClassTargetFound(nullAwayProblem, "MyClass");
  }

  private @Nullable Path configureFile(@Language("JAVA") String text) {
    PsiFile file = codeInsightFixture.get().configureByText("MyClass.java", text);
    String canonicalPath = file.getVirtualFile().getCanonicalPath();
    return canonicalPath != null ? Path.of(canonicalPath) : null;
  }

  private void assertFieldTargetFound(NullAwayProblem nullAwayProblem, String fieldName) {
    var target = ReadAction.computeBlocking(() -> nullAwayProblem.findSuppressionTarget(codeInsightFixture.get().getProject()));
    if (target instanceof PsiField psiField) {
      assertEquals(fieldName, ReadAction.computeBlocking(psiField::getName));
    }
    else {
      Assertions.fail("Expected target to be of PsiField type but got " + (target == null ? "null" : target.getClass().getName()));
    }
  }

  private void assertMethodTargetFound(NullAwayProblem nullAwayProblem, String methodName) {
    var target = ReadAction.computeBlocking(() -> nullAwayProblem.findSuppressionTarget(codeInsightFixture.get().getProject()));
    if (target instanceof PsiMethod psiMethod) {
      assertEquals(methodName, ReadAction.computeBlocking(psiMethod::getName));
    }
    else {
      Assertions.fail("Expected target to be of PsiMethod type but got " + (target == null ? "null" : target.getClass().getName()));
    }
  }

  private void assertClassTargetFound(NullAwayProblem nullAwayProblem, String className) {
    var target = ReadAction.computeBlocking(() -> nullAwayProblem.findSuppressionTarget(codeInsightFixture.get().getProject()));
    if (target instanceof PsiClass psiClass) {
      assertEquals(className, ReadAction.computeBlocking(psiClass::getName));
    }
    else {
      Assertions.fail("Expected target to be of PsiClass type but got " + (target == null ? "null" : target.getClass().getName()));
    }
  }
}
