package com.intellij.codeInspection.tests.kotlin;

import com.intellij.jvm.analysis.KotlinJvmAnalysisTestUtil;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.PathUtil;
import kotlin.KotlinVersion;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.uast.ULiteralExpression;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.Set;

import static com.intellij.codeInspection.NonNlsUastUtil.isNonNlsStringLiteral;
import static com.intellij.jvm.analysis.internal.testFramework.JvmAnalysisTestsUastUtil.getUElementsOfTypeFromFile;
import static com.intellij.testFramework.JavaCodeInsightFixtureKt.javaModuleCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
@TestDataPath("$CONTENT_ROOT/testData/codeInspection/nonNls")
public class KotlinNonNlsUastUtilTest {
  private final TestFixture<JavaCodeInsightTestFixture> fixture = javaModuleCodeInsightFixture(
    PathManager.getCommunityHomePath().replace(File.separatorChar, '/') +
    KotlinJvmAnalysisTestUtil.TEST_DATA_PROJECT_RELATIVE_BASE_PATH + "/codeInspection/nonNls",
    true,
    moduleBuilder -> moduleBuilder.addLibrary("annotations", PathUtil.getJarPathForClass(NonNls.class))
  );

  @BeforeEach
  void setUp() {
    assumeTrue(KotlinVersion.CURRENT.isAtLeast(1, 2, 60));
  }

  @Test
  public void testNonNlsStringLiterals() {
    PsiFile file = fixture.get().configureByFile("NonNlsStringLiteral.kt");
    ReadAction.runBlocking(() -> {
      Set<ULiteralExpression> expressions = getUElementsOfTypeFromFile(file, ULiteralExpression.class);
      assertEquals(20, expressions.size(), expressions.toString()); // multiline string literal is processed as 4 string literals
      expressions.forEach(expression -> assertTrue(isNonNlsStringLiteral(expression),
                                                   "\"" + expression.getSourcePsi().getText() + "\" should be a NonNls StringLiteral"));
    });
  }

  @Test
  public void testPlainStringLiterals() {
    PsiFile file = fixture.get().configureByFile("PlainStringLiteral.kt");
    ReadAction.runBlocking(() -> {
      Set<ULiteralExpression> expressions = getUElementsOfTypeFromFile(file, ULiteralExpression.class);
      assertEquals(9, expressions.size(), expressions.toString());
      expressions.forEach(expression -> assertFalse(isNonNlsStringLiteral(expression)));
    });
  }

  @Test
  public void testLiteralsInNonNlsClass() {
    PsiFile file = fixture.get().configureByFile("LiteralsInNonNlsClass.kt");
    ReadAction.runBlocking(() -> {
      Set<ULiteralExpression> expressions = getUElementsOfTypeFromFile(file, ULiteralExpression.class);
      assertEquals(8, expressions.size(), expressions.toString());
      expressions.forEach(expression -> assertTrue(isNonNlsStringLiteral(expression)));
    });
  }
}
