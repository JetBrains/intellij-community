package com.intellij.codeInspection.tests.java;

import com.intellij.jvm.analysis.JavaJvmAnalysisTestUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PsiTestUtil;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.uast.ULiteralExpression;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Set;

import static com.intellij.codeInspection.NonNlsUastUtil.isNonNlsStringLiteral;
import static com.intellij.jvm.analysis.internal.testFramework.JvmAnalysisTestsUastUtil.getUElementsOfTypeFromFile;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSharedModuleProjectFixture;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaSourceRootCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestDataPath("$PROJECT_ROOT/community/jvm/jvm-analysis-java-tests/testData/codeInspection/nonNls")
@TestApplication
public class JavaNonNlsUastUtilTest {
  private static final TestFixture<Project> projectFixture = javaSharedModuleProjectFixture(LanguageLevel.JDK_1_7, module -> {
    File annotationsJar = new File(PathUtil.getJarPathForClass(NonNls.class));
    PsiTestUtil.addLibrary(module, "annotations", annotationsJar.getParent(), annotationsJar.getName());
  });

  private final TestFixture<JavaCodeInsightTestFixture> codeInsightFixture =
    javaSourceRootCodeInsightFixture(projectFixture, JavaJvmAnalysisTestUtil.getTestDataPath() + "/codeInspection/nonNls");

  @Test
  public void testNonNlsStringLiterals() {
    PsiFile file = codeInsightFixture.get().configureByFile("NonNlsStringLiteral.java");
    Set<ULiteralExpression> expressions = ReadAction.computeBlocking(() -> getUElementsOfTypeFromFile(file, ULiteralExpression.class));
    assertEquals(12, expressions.size(), expressions.toString());
    expressions.forEach(expression -> assertTrue(ReadAction.computeBlocking(() -> isNonNlsStringLiteral(expression))));
  }

  @Test
  public void testPlainStringLiterals() {
    PsiFile file = codeInsightFixture.get().configureByFile("PlainStringLiteral.java");
    Set<ULiteralExpression> expressions = ReadAction.computeBlocking(() -> getUElementsOfTypeFromFile(file, ULiteralExpression.class));
    assertEquals(7, expressions.size(), expressions.toString());
    expressions.forEach(expression -> assertFalse(ReadAction.computeBlocking(() -> isNonNlsStringLiteral(expression))));
  }

  @Test
  public void testLiteralsInNonNlsClass() {
    PsiFile file = codeInsightFixture.get().configureByFile("LiteralsInNonNlsClass.java");
    Set<ULiteralExpression> expressions = ReadAction.computeBlocking(() -> getUElementsOfTypeFromFile(file, ULiteralExpression.class));
    assertEquals(7, expressions.size(), expressions.toString());
    expressions.forEach(expression -> assertTrue(ReadAction.computeBlocking(() -> isNonNlsStringLiteral(expression))));
  }
}
